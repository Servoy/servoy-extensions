# Spec: SVY-21873 — udp plugin: writeUTF/readUTF, getHost, sendPacket without port and buffer issues

## 1. Goal
Fix five confirmed defects in the udp plugin (`com.servoy.extensions.plugins.udp`) that were found while writing the unit tests of SVY-21825 and are currently pinned by "current behaviour (bug)" tests. After the change `writeUTF` returns the real number of bytes written, `readUTF` can read characters above U+07FF, `getHost` returns the real host address, `sendPacket(host, packet)` works without an explicit port, and reading/testing packets before the socket is started no longer throws a `NullPointerException`. The pinning tests are flipped to assert the correct behaviour.

## 2. Background
Approved approach: Approach 1 of `docs/SVY-21873-triage.md` (fix in place, minimal edits). The triage report holds the root-cause analysis and git history; in short the `JSPacket` and buffer defects are original plugin code (2010), not a regression; the `sendPacket(host, packet)` port defect comes from `c24fd42b` (SVY-20061, 2025-03-13) which created `UDPSocket`. The leftover debug `main` mentioned in the ticket was already removed by `5571b59c SVY-21827` and is out of scope.

Code (all under `com.servoy.extensions/src/com/servoy/extensions/plugins/udp/`):

### 2.1 JSPacket
- `writeUTF(String)` (~line 376): computes `utflen`, returns 0 if `utflen + index >= bytearr.length`, calls `writeInt(utflen)` (4 byte prefix), writes the bytes and returns `utflen + 2`. The `js_writeUTF` javadoc documents length + 4.
- `readUTF()` (~line 433): 2 byte branch uses `count - index > utflen`, the 3 byte branch (~line 490) uses `count > utflen` (absolute position), so any 3 byte char (euro sign, CJK, ...) throws `UTFDataFormatException`, is logged and `null` is returned.
- `getHost()` (~line 540): `enclosed.getAddress().toString().substring(1)`. `InetAddress.toString()` is `host/addr`; with a host name the first letter of the host name is dropped instead of the `/`. NPE when the packet has no address (new, unsent packet), currently pinned by a test.

### 2.2 UDPSocket
- `sendPacket(String, JSPacket)` (line 110) uses `socket.getPort()` (remote port of a connected socket, -1 when unconnected) so it always fails with `IllegalArgumentException`. Docs: "same port as the socket is bound to".
- `buffer` is assigned only in `start(...)` (line 84, together with `hasSeenEmpty = true`, line 83). `getReceivedPacket`/`packageReceived` (via `testPacket`) synchronize on it, so before `start()` they throw an NPE.

### 2.3 UDPProvider
- `buffer` and `hasSeenEmpty = true` are set only in `js_startSocket` (lines 202-203). `js_getReceivedPacket`/`js_testPacket` before it throw an NPE. `addPacket` already guards `functionDef == null`, so `testPacket` before start does not touch the plugin access. `js_sendPacket(host, packet)` already uses the local bound `port` field, consistent with the docs.

## 3. Design

### 3.1 JSPacket.writeUTF
- Return `utflen + 4` on success (the actual bytes written: 4 byte `writeInt` prefix + `utflen`).
- Keep the return value `0` for "does not fit".
- Fit check (decision, see open questions): include the prefix: return 0 when `index + 4 + utflen > bytearr.length`. This replaces `utflen + index >= bytearr.length`; it stops `writeInt` from overflowing near the end of the buffer. Nothing is written when 0 is returned (index unchanged).
- Do not change the wire format (4 byte prefix stays).

### 3.2 JSPacket.readUTF
- 3 byte branch: `if (count - index > utflen) throw new UTFDataFormatException("malformed input: partial character at end")`, identical to the 2 byte branch. No other change; the surrounding bounds check and error handling (log + return null) stay.

### 3.3 JSPacket.getHost
- Return `enclosed.getAddress().getHostAddress()` (plain literal IP, e.g. `127.0.0.1`, never a host name and never triggers a reverse lookup).
- Null address (decision, see open questions): return `null` instead of throwing an NPE, so scripts calling `getHost()` on a not yet sent packet get `null`. The existing NPE-pinning test is changed accordingly.

### 3.4 UDPSocket.sendPacket(host, packet)
- Use `socket.getLocalPort()` instead of `socket.getPort()`.

### 3.5 UDPSocket / UDPProvider buffer
- Create the buffer and set `hasSeenEmpty = true` at construction (field initializers or constructor), so before start the buffer is empty: `getReceivedPacket()` returns null; `testPacket()` queues the packet (and triggers the callback only if one is defined, as today).
- `start(...)` / `js_startSocket(...)` keep re-creating the buffer and resetting `hasSeenEmpty` ("clear if restart" behaviour is unchanged).
- Keep the buffer types as they are (`LinkedList` in `UDPSocket`, `Collections.synchronizedList(new LinkedList)` in `UDPProvider`). If the field is made `final`, `start` must then clear instead of reassign; prefer keeping it non-final and re-assigning to preserve the current monitor semantics exactly.

## 4. Implementation plan
1. `JSPacket.writeUTF`: new fit check, `return utflen + 4;` (keep `return 0` path).
2. `JSPacket.readUTF`: 3 byte branch `count - index > utflen`.
3. `JSPacket.getHost`: `getHostAddress()` with null-address guard returning `null`.
4. `UDPSocket.sendPacket(String, JSPacket)`: `getLocalPort()`.
5. `UDPSocket`: initialise `buffer` and `hasSeenEmpty = true` at construction; keep the re-creation in `start`.
6. `UDPProvider`: same for `buffer` / `hasSeenEmpty`; keep the re-creation in `js_startSocket`.
7. Tests (`com.servoy.extensions/test/com/servoy/extensions/plugins/udp/`, JUnit 6, no Mockito, reuse `FakeDatagramSocket`; remove the "current behaviour (bug)" comments):
   - `JSPacketTest`:
     - the writeUTF return test (~line 134) asserts `utflen + 4` (e.g. `"abc"` returns 7, a multi byte string returns utf8 byte count + 4) and that `index`/written bytes match;
     - the 3 byte readUTF test (~line 146) asserts the string is read back;
     - add a euro sign round trip (`"€"`, and a mixed string such as `"a€é"`), plus a CJK character;
     - add a writeUTF "does not fit" test at the boundary: returns 0 and writes nothing when `index + 4 + utflen > length`, and succeeds with an exact fit;
     - the getHost test (~line 204) asserts the correct host; add a test with an address that has a host name (`InetAddress.getByAddress("myhost", new byte[]{127,0,0,1})`) expecting `127.0.0.1`; the null-address test expects `null`.
   - `UDPSocketTest`: `sendPacket(host, packet)` (~line 139) sends to the socket's own local port (assert on the fake socket's recorded datagram port equal to `getLocalPort()`, no exception); `getReceivedPacket()`/`testPacket()` before `start()` (~line 196) no longer throw: null returned / packet queued and retrievable.
   - `UDPProviderTest`: same before-start expectations (~line 236).
8. Verify with the Eclipse MCP: `getCompilationErrors` on `com.servoy.extensions`, then `runJUnitTests` (project `com.servoy.extensions`, `junitVersion: "6"`) on the three udp test classes. No local `mvn` (see AGENTS.md §3).
9. Commit message: `SVY-21873 Fix udp plugin writeUTF/readUTF, getHost, sendPacket port and early buffer access [ai]` with the `Co-Authored-By: opencode <noreply@opencode.ai>` trailer.

## 5. Acceptance criteria
- [ ] `JSPacket.writeUTF` returns the number of bytes written (`utflen + 4`) and still returns 0, writing nothing, when the string plus its 4 byte prefix does not fit.
- [ ] `JSPacket.readUTF` reads back strings containing characters above U+07FF (euro sign, CJK) written with `writeUTF`; 1 and 2 byte characters keep working.
- [ ] `JSPacket.getHost` returns the literal IP address for any address, including one created with a host name; returns `null` for a packet without an address.
- [ ] `UDPSocket.sendPacket(host, packet)` without port sends to the socket's local port and no longer throws `IllegalArgumentException`.
- [ ] `UDPSocket.getReceivedPacket()/testPacket()` before `start()` and `UDPProvider.js_getReceivedPacket()/js_testPacket()` before `js_startSocket()` do not throw; start/restart still clears the buffer.
- [ ] No "current behaviour (bug)" comments remain in the three udp test classes; the tests assert the fixed behaviour; euro sign round trip and named-address `getHost` tests exist.
- [ ] Zero compilation errors in `com.servoy.extensions`; all udp tests pass in the Eclipse JUnit 6 run.
- [ ] No change to the wire format or to public script API signatures.

## 6. Out of scope
- The leftover debug `main` (removed by SVY-21827).
- `UDPProvider.js_testPacket` always returning false despite the javadoc ("true if added"), and `UDPProvider()` having a null plugin / `addPacket` calling `plugin.getClientPluginAccess()`: pre-existing, not in the ticket.
- Changing the `writeUTF`/`readUTF` wire format or other charset handling.
- Edits to `servoy_base`/`servoy_shared`.

## 7. Open questions
| Question | Owner | Status |
|----------|-------|--------|
| Harden the `writeUTF` fit check to include the 4 byte prefix (`index + 4 + utflen > length`)? Default: yes. It also changes the exact-fit case (the old `>=` rejected a string ending exactly at the buffer end; the new check accepts it). | Developer / reviewer | open (default: yes) |
| `getHost` on a packet with no address: return `null` instead of NPE? Default: yes (script friendly). | Developer / reviewer | open (default: null) |
| `getHost` returns the literal IP only, never a host name (no reverse lookup); confirm that is the intended contract. | Reviewer | open (default: IP only) |
| Behaviour change of the `writeUTF` return value (`+2` to `+4`) for scripts that use it: documented value, treated as a bug fix. | Product | open (default: accept) |
