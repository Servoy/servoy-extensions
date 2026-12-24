# Triage Report — SVY-21980

**Subject:** udp plugin: JSPacket.readUTF length check overflows int for a large length prefix

**Verdict:** PROCEED

## Reported problem
`JSPacket.readUTF` reads a 4 byte length prefix (`utflen`) from a received datagram, so any UDP sender controls it. The bounds check `(index + utflen) <= enclosed.getLength()` is done in `int` arithmetic. With a prefix of `0x7FFFFFFD` and `index = 4`, the sum wraps to a negative number, the check passes, and the code allocates `new char[utflen]` (about 4 GB). The resulting `OutOfMemoryError` is not caught by `catch (Exception e)`. The reporter derived this by reading the code only and did not run it. The ticket proposes: check `utflen <= enclosed.getLength() - index` before allocating.

## Root-cause assessment
Confirmed in `com.servoy.extensions/src/com/servoy/extensions/plugins/udp/JSPacket.java` on `lts_2026`:

- Line 438: `utflen = readInt()` (untrusted, any int), or line 442: `utflen = length.intValue()` (script supplied).
- Line 445: `if (utflen > 0 && (index + utflen) <= enclosed.getLength())`. `index + utflen` overflows when `utflen > Integer.MAX_VALUE - index`. A negative `utflen` is already rejected by `utflen > 0`, so only the positive wrap-around is open.
- Line 448: `new char[utflen]` runs before any data is touched. A size of `0x7FFFFFFD` is above the JVM's maximum array size, so it throws `OutOfMemoryError` ("Requested array size exceeds VM limit") at once. Smaller wrapping values (for example `0x7FFFFFF0`) throw a heap `OutOfMemoryError` or allocate a huge array, depending on heap size.
- Line 507: `catch (Exception e)` does not catch `Error`, so the `OutOfMemoryError` propagates to the caller.
- Lines 454, 461 (`count < utflen + index`) and 502 (`index += utflen`) use the same overflowing sum. They become safe once the check at 445 is fixed.
- The overflow needs `index >= 3` for the sum to wrap with `utflen` near `MAX_VALUE`. This is always true for the prefix path (the 4 byte read moves `index` to at least 4). For `readUTF(int)` it needs a prior read, so `readUTF(Integer.MAX_VALUE - 2)` at `index = 0` is rejected today and the test must advance `index` first (for example with `setIndex(4)`).
- It is a real bug in this project's code, not misuse or a library issue. Impact: a remote UDP sender can make the server or client script thread throw an `OutOfMemoryError`. Priority is Minor. The `OutOfMemoryError` leaves the thread and can end it. Allocating a very large array can also pressure the heap.

## Ticket premise check
The proposed fix direction holds up. Using `utflen <= enclosed.getLength() - index` is overflow safe, as long as `index <= enclosed.getLength()` (otherwise the right side is negative and the check correctly fails for `utflen > 0`). Two points for the spec:

- The ticket mentions only `utflen`. Check that `index` can never be negative or beyond the length; `setIndex` (line 524) should be reviewed to see whether it validates its argument.
- A secondary hardening is optional: catching `OutOfMemoryError` is not recommended. Fixing the bound makes it unnecessary, because the allocation is then at most the datagram size.

The `enclosed.getLength()` is the datagram length, so after the fix `chararr` is never larger than the received data.

## Approaches considered
1. Replace the check with `utflen <= enclosed.getLength() - index` (or `Math.addExact` in a try/catch, or long arithmetic) — pros: minimal, one line, matches the ticket, also protects lines 454, 461 and 502. Cons: none significant. Prefer subtraction, no exception needed.
2. Cap `utflen` to a fixed maximum (for example 64 KB) — pros: independent of the buffer. Cons: arbitrary limit and a behaviour change for large legitimate packets. Not needed, since the datagram length already bounds the size.
3. Catch `Throwable`/`OutOfMemoryError` in `readUTF` — pros: no crash. Cons: hides the cause, does not prevent the huge allocation, bad practice.
4. No code change — pros: nothing to do. Cons: the remote-triggered `OutOfMemoryError` stays. Not acceptable for a network-facing parser.

## Recommendation
PROCEED with approach 1. In `readUTF` change the condition to `utflen > 0 && utflen <= enclosed.getLength() - index` (also guard `index >= 0` if `setIndex` allows a bad value). Keep the existing behaviour of returning `null` for a rejected length, and the existing comments. Add plain JUnit 6 tests in `com.servoy.extensions/test/com/servoy/extensions/plugins/udp/JSPacketTest.java` (same package, no network):

- a packet with prefix `7F FF FF FD` followed by a few bytes: `readUTF()` returns `null`, throws no `Error`, and `index` is unchanged after the prefix read (4);
- `readUTF(Integer.MAX_VALUE - 2)` after advancing `index` to at least 4: returns `null`;
- other wrapping values (`0x7FFFFFFF`, `0x7FFFFFF0`) and the boundary cases `utflen == length - index` (accepted) and `length - index + 1` (rejected);
- regression: normal ASCII, 2 and 3 byte strings still read correctly.

Update the SVY-21873 test section in `AGENTS.md` only if the new tests are added to `JSPacketTest` and the docs list it. Fix versions on the ticket are `2026.3.3 LTS` and `2027.3`, so the fix also needs merging forward.

## Git history findings
- `readUTF` body, including the check at line 445, comes from `afbf3e7f` (Jan Blok, 2010) and `b74cfdec` (Andrei Costescu, 2012, added the `index + utflen <= length` condition); `f345d9c2` (Johan Compagner, 2011) added the `Integer length` overload. The overflow therefore predates SVY-21873.
- `eceae9e5` (SVY-21873, latest on this file) fixed `writeUTF`/`readUTF` 3 byte characters and did not change the check, consistent with the ticket's statement.
- No earlier `docs/SVY-21980*` spec exists. No dependency or JDK change is involved.
