# Triage Report — SVY-21873

**Subject:** udp plugin: writeUTF/readUTF, getHost, sendPacket without port and buffer issues

**Verdict:** PROCEED

## Reported problem
Found while writing unit tests for the udp plugin (SVY-21825). Five defects, each already pinned by a "current behaviour (bug)" test that must be flipped with the fix:

1. `JSPacket.writeUTF` returns `utflen + 2`, but writes a 4 byte length prefix (`writeInt`) and the docs say length + 4.
2. `JSPacket.readUTF` returns null (after logging a `UTFDataFormatException`) for characters above U+07FF (3 byte UTF-8, e.g. the euro sign).
3. `JSPacket.getHost` uses `InetAddress.toString().substring(1)`; for an address with a host name (`localhost/127.0.0.1`) the first letter is lost.
4. `UDPSocket.sendPacket(host, packet)` (no port) uses `socket.getPort()` (remote port of a connected socket, -1 otherwise), so it always fails with an `IllegalArgumentException`. Docs say "same port as the socket is bound to".
5. `UDPSocket.getReceivedPacket()/testPacket()` before `start()` and `UDPProvider.js_getReceivedPacket()/js_testPacket()` before `js_startSocket()` throw a `NullPointerException` (buffer is created only on start).

The ticket also mentions a leftover debug `main` in JSPacket.

## Root-cause assessment
All five are confirmed in the current code (`com.servoy.extensions/src/com/servoy/extensions/plugins/udp/`):

1. `JSPacket.writeUTF` (line ~428) `return utflen + 2;` after `writeInt(utflen)`. The prefix is 4 bytes, so the true bytes written are `utflen + 4` (matches the `js_writeUTF` javadoc). Note it also returns 0 when the string does not fit (`utflen + index >= bytearr.length`); that check does not account for the 4 byte prefix, so writeInt can still overflow near the end of the buffer (adjacent edge case, see below).
2. `JSPacket.readUTF`, 3 byte branch (line ~490): `if (count > utflen)` compares the absolute position to the length. The 2 byte branch correctly uses `count - index > utflen`. With `index >= 4` after the length prefix, any 3 byte char at the start of the string trips the check and throws. Fix: `count - index > utflen`.
3. `JSPacket.getHost` (line ~540): `toString().substring(1)` assumes the "/addr" format. `getHostAddress()` is correct. Also NPEs when the packet has no address (a new, unsent packet); the existing test pins that NPE.
4. `UDPSocket.sendPacket(String, JSPacket)` (line 110) passes `socket.getPort()`; `getLocalPort()` matches the documentation. Compare `UDPProvider.js_sendPacket(host, packet)`, which uses the `port` field set in `js_startSocket` (the local bound port), consistent with the documented semantics.
5. `UDPSocket.buffer` is assigned only in `start(...)`; `getReceivedPacket`, `packageReceived` (via `testPacket`) and `internalClose` (`buffer.size()` only when `listner != null`, so safe) synchronize on it. Same in `UDPProvider.buffer`, assigned only in `js_startSocket`. Also `UDPProvider.addPacket` calls `plugin.getClientPluginAccess()` and `UDPProvider()` has a null plugin; not part of this ticket.

The "leftover debug main method" is already gone: commit `5571b59c SVY-21827 Remove the leftover main() test harnesses` removed it; no `void main` remains in the udp package. Nothing to do for that point.

## Ticket premise check
The ticket proposes concrete, correct fixes (relative position check, `getHostAddress()`, `getLocalPort()`) and I agree with them. Points needing a decision or care:

- Item 1: changing the return value to `utflen + 4` is a behaviour change for scripts that use the return value (unlikely, and documented as +4, so it is a bug fix). Keep the 0 return for "does not fit".
- Item 5: the ticket gives no expected behaviour. The natural fix is to initialise `buffer` at construction (field initializer / constructor) so that before start the buffer is empty: `getReceivedPacket()` returns null and `testPacket()` queues the packet. Without a callback (`functionDef == null`) the packet is just queued. For `UDPSocket` the `hasSeenEmpty` initial value (currently set to true only in start) must remain true at start. Initialising `hasSeenEmpty = true` at construction is harmless. For `UDPProvider.addPacket`, `functionDef == null` is already guarded, so testPacket before startSocket will not call the plugin access. Alternative (return null / ignore) is less useful, as the buffer is needed anyway.
- `UDPProvider.js_testPacket` always returns false even though the javadoc says "true if added"; pre-existing, not in the ticket. Could be mentioned to the reporter or left alone (the existing test may pin it).

## Approaches considered
1. Fix the five items in place (minimal edits in `JSPacket`, `UDPSocket`, `UDPProvider`) and update the five pinning tests to assert the correct behaviour — pros: small, matches ticket, low risk; cons: item 1 changes a return value (documented value though).
2. Fix 1-4 as above, and for item 5 return null / no-op before start instead of creating the buffer eagerly — pros: no state before start; cons: `testPacket` before start silently dropped, requires null checks on every use, less useful.
3. No code change — pros: none; cons: all five are real defects with a failing documented contract (readUTF cannot read common chars such as the euro sign, `sendPacket` without port can never work). Not acceptable.

## Recommendation
PROCEED with approach 1:
- `JSPacket.writeUTF`: return `utflen + 4`; optionally fix the fit check to include the 4 byte prefix (`index + 4 + utflen > length`), keeping the 0 return (small adjacent hardening, to confirm in spec).
- `JSPacket.readUTF`: `count - index > utflen` in the 3 byte branch.
- `JSPacket.getHost`: `enclosed.getAddress().getHostAddress()` (keep the null-address behaviour as the tests dictate, or make it return null: decide in spec).
- `UDPSocket.sendPacket(host, packet)`: `socket.getLocalPort()`.
- `UDPSocket` and `UDPProvider`: create the buffer (and `hasSeenEmpty = true`) at construction instead of only on start; `start`/`startSocket` keep re-creating it ("clear if restart").
- Update the pinning tests in `JSPacketTest`, `UDPSocketTest`, `UDPProviderTest` (they carry "current behaviour (bug)" comments) to assert the fixed behaviour, and add a euro sign round-trip and a `getHost` test with a named address.
- Drop the "leftover main" item: already removed by SVY-21827.

## Git history findings
- `5571b59c SVY-21827 Remove the leftover main() test harnesses [ai]` already removed the JSPacket `main`.
- `0a9e6ac9 SVY-21825 Unit tests for the udp plugin [ai]` added the pinning tests (JSPacketTest, UDPSocketTest, UDPProviderTest, FakeDatagramSocket).
- `d0866c7d` / `2b0d5e9a` (SVY-21330) only removed smart client code; `f2db3cc5` is an EOL normalisation. The `JSPacket` and buffer defects predate these (original plugin code, 2010 copyright header), so there is no regression from a dependency or JDK bump. The exception is `UDPSocket.sendPacket(String, JSPacket)` using `socket.getPort()`: it comes from `c24fd42b` (SVY-20061, 2025-03-13), which created `UDPSocket`.
- No prior spec in `docs/` for the udp plugin.
