# Spec: SVY-21980 — udp plugin: JSPacket.readUTF length check overflows int for a large length prefix

## 1. Goal
`JSPacket.readUTF` must reject a length prefix that does not fit in the remaining datagram data, without integer overflow. A remote UDP sender controls the 4 byte prefix. Today a prefix such as `7F FF FF FD` passes the bounds check through int wrap-around, `new char[utflen]` throws an `OutOfMemoryError`, and that `Error` escapes `catch (Exception e)` into the script thread. After the fix the call returns `null` (the existing result for a rejected length) and never allocates more than the datagram size.

## 2. Background
Source: `com.servoy.extensions/src/com/servoy/extensions/plugins/udp/JSPacket.java` (branch `lts_2026`). Triage: `docs/SVY-21980-triage.md` (approved approach 1). Related earlier spec/work: SVY-21873 (`writeUTF`/`readUTF` 3 byte characters, tests in `JSPacketTest`).

### 2.1 The bug
`readUTF(Integer length)` (lines 431-512):
- `utflen` comes from `readInt()` (untrusted) or from `length.intValue()` (script supplied).
- Line 445: `if (utflen > 0 && (index + utflen) <= enclosed.getLength())`. `index + utflen` wraps negative when `utflen > Integer.MAX_VALUE - index`, so the check passes.
- Line 448: `new char[utflen]` then throws `OutOfMemoryError` (for `0x7FFFFFFD`: "Requested array size exceeds VM limit"; for smaller values a heap error or a huge allocation).
- Line 507: `catch (Exception e)` does not catch `Error`.
- Lines 454, 461 (`count < utflen + index`) and 502 (`index += utflen`) use the same sum. They are safe once the line 445 check passes, because then `index + utflen <= length`.
- The prefix path always has `index >= 4` after `readInt()`. `readUTF(int)` needs a prior read or `setIndex(n)` with `n >= 3` to wrap.

### 2.2 Can `index` be negative or beyond the length? (checked on this branch)
`setIndex(int i)` (line 524):
- `if (i < writtenBytes) index = i;` has no lower bound, so a negative `i` is accepted (`js_setIndex(-5)`).
- Upper bound: `index` is clamped to `enclosed.getData().length` (the clamp at 532-535). Beyond-length is therefore impossible through `setIndex`. The read methods advance `index` only after a successful bounds check. Note `enclosed.getLength()` (used by `readUTF`) can be smaller than `getData().length`, so `index` can be greater than `enclosed.getLength()`. Then `enclosed.getLength() - index` is negative and the new check correctly rejects any `utflen > 0`.
- Negative `index` effects with the new check: `length - index` is larger than the length (for `index = Integer.MIN_VALUE` it overflows to a negative number and rejects, by accident). With a small negative index and `utflen = length - index`, the check passes and `bytearr[count]` throws `ArrayIndexOutOfBoundsException`, which is caught (returns `null`). No `Error`, but the check is wrong in principle. Therefore add an explicit `index >= 0` guard in `readUTF`. `readInt()` at a negative index already ends in a caught exception.

### 2.3 The 3 byte case check (re-verified, no change needed)
The triage asked to re-verify `if (count > utflen)` for the 3 byte case. On this branch line 490 reads `if (count - index > utflen) throw new UTFDataFormatException(...)`, identical to the 2 byte case at line 482 (`count` starts at `index`, so `count - index` is the consumed bytes). The bound error was already fixed (SVY-21873, `eceae9e5`). No code change for this check. A test for a truncated 3 byte character at the end locks it in (section 5).

### 2.4 Git history
`readUTF` and the check come from `afbf3e7f` (Jan Blok, 2010) and `b74cfdec` (Andrei Costescu, 2012, added `index + utflen <= length`); `f345d9c2` (2011) added the `Integer length` overload. `eceae9e5` (SVY-21873) did not touch the check. The overflow predates SVY-21873.

## 3. Design

### 3.1 Overflow safe bound
Replace the condition at line 445 by:

```java
if (utflen > 0 && index >= 0 && utflen <= enclosed.getLength() - index)
```

- `enclosed.getLength() - index` cannot overflow for `index >= 0` (`getLength() >= 0`).
- `index > getLength()` gives a negative right side, so any `utflen > 0` is rejected.
- Rejection returns `null` as before; `index` is not changed on rejection (except that the 4 byte prefix of the `readInt()` path has been consumed, as today).
- Keep all existing comments. Do not catch `OutOfMemoryError`, and do not add a fixed cap (rejected in triage).
- Lines 454, 461 and 502 stay unchanged: with the new bound `utflen + index <= getLength()`, so no overflow.

### 3.2 `setIndex` ignores negative values (added on user request)
In `setIndex(int i)` the condition becomes `i >= 0 && i < writtenBytes`. A negative `i` is ignored, like an `i` past the written bytes already is: `index` keeps its value. This closes the negative `index` case at its source; the `index >= 0` guard in `readUTF` stays as defense in depth.

## 4. Implementation plan
1. `JSPacket.java`: change the condition in `readUTF` as in 3.1. Use the `eclipse-coder` tools; then `getCompilationErrors` on `com.servoy.extensions`.
2. `JSPacketTest.java` (`com.servoy.extensions/test/com/servoy/extensions/plugins/udp/`): add tests below. Use the existing helper that builds a `JSPacket` from bytes (`new JSPacket(new DatagramPacket(data, ...))`, loopback address, no socket) and `setIndex`. No network, no sleeps.
   - `aHugeLengthPrefixReturnsNull`: data `7F FF FF FD` + a few bytes; `readUTF()` returns `null`, no `Error`; `getIndex()` is 4 afterwards.
   - `aHugeGivenLengthAfterTheIndexMovedReturnsNull`: `setIndex(4)` (data at least 8 bytes), `readUTF(Integer.MAX_VALUE - 2)` returns `null`, index unchanged.
   - `otherWrappingLengthsReturnNull` (`@ParameterizedTest` or loop): `0x7FFFFFFF`, `0x7FFFFFF0`, `Integer.MAX_VALUE - 3`, `Integer.MAX_VALUE - 4` with `index` of at least 4; all `null`. Also negative and 0 lengths still `null`.
   - `aLengthExactlyTheRemainingBytesIsRead`: `utflen == length - index` returns the string and moves `index` to the end; `length - index + 1` returns `null` with index unchanged.
   - `aLengthWithIndexBeyondTheLengthIsRejected`: an index above `enclosed.getLength()` (use a received packet with a datagram length smaller than the buffer, so `setIndex` allows it) returns `null`.
   - `aNegativeIndexIsIgnoredBySetIndex`: `setIndex(-1)` after a valid `setIndex(2)` leaves the index at 2; a fresh packet stays at 0; `js_setIndex(-5)` too; `readUTF` afterwards still works. `setIndex(0)` is accepted.
   - Regression: ASCII, 2 byte and 3 byte strings still read correctly with the length prefix and with the given length (existing round-trip tests stay green).
   - `aTruncatedThreeByteCharacterAtTheEndIsNull`: bytes `E2 82` (euro cut off) with a given length 2 at index 0 and at index > 0 return `null` (malformed, caught).
3. Run `eclipse-ide_runJUnitTests` (project `com.servoy.extensions`, class `JSPacketTest`, `junitVersion: "6"`).
4. `AGENTS.md` and `.opencode/sdd/project-context-java.md`: add a short SVY-21980 section (or extend SVY-21873) listing the new `JSPacketTest` cases, since `JSPacketTest` is already documented there.
5. Release note: none needed (no behaviour change for valid packets). Merge forward from `lts_2026` to the 2027.3 branch.

## 5. Acceptance criteria
- [ ] `readUTF()` on a packet with prefix `7F FF FF FD` returns `null` and throws no `Error`.
- [ ] `readUTF(Integer.MAX_VALUE - 2)` with `index >= 4` returns `null`.
- [ ] Other wrapping lengths (`0x7FFFFFFF`, `0x7FFFFFF0`) return `null`.
- [ ] `utflen == length - index` is read; `length - index + 1` returns `null`.
- [ ] An index beyond the datagram length returns `null`, without exception to the caller.
- [ ] `setIndex(-1)` (and `js_setIndex(-1)`) leaves the index unchanged; `setIndex(0)` and a valid positive index still work.
- [ ] ASCII, 2 byte and 3 byte strings are read as before (prefix and given length variants).
- [ ] A truncated 3 byte character at the end returns `null`.
- [ ] No allocation larger than the datagram length happens in `readUTF`.
- [ ] No compilation errors in `com.servoy.extensions`; all `JSPacketTest` tests pass.
- [ ] Fix versions 2026.3.3 LTS and 2027.3 are covered by merging forward.

## 6. Out of scope
- Catching `OutOfMemoryError`, or a fixed maximum string size.
- Other read methods (only `setIndex` rejecting negative values is in scope).
- Changing `writeUTF`.
- The 3 byte `count - index > utflen` check (already correct, only tested).

## 7. Open questions
| Question | Owner | Status |
|----------|-------|--------|
| Should `setIndex` ignore negative values? | User | decided: yes, in scope of this case |
