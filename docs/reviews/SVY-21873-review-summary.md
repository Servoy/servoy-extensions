# Review summary: SVY-21873 udp plugin: writeUTF/readUTF, getHost, sendPacket without port and buffer issues

**Risk: LOW.** The briefing rated it MODERATE because the `writeUTF` return value changes from `utflen+2` to `utflen+4` on an LTS patch line. The reviewer confirmed that change and the prefix-aware exact-fit check are intended for this case, and the release note is drafted. Nothing at Medium or above remains.

**Scope reviewed:** servoy-extensions, commit `eceae9e5` (Johan Compagner, 2026-12-07), 10 files, +291/-36. Also on `origin/release` and `origin/lts_2026`.

## Manual test plan

**Verifying the fix**
1. `var p = plugins.udp.createNewPacket(); var n = p.writeUTF('abc');` gives `n == 7`. After `p.setIndex(0)`, `p.readUTF()` returns `'abc'`.
2. Write a string with a euro sign, then call `readUTF()` at a non-zero index. It returns the same string, not `null`. Repeat with a CJK character and with a mixed 1/2/3-byte string.
3. Receive a packet with a euro sign through a started socket (another machine or loopback). `getHost()` equals the sender's IP and `getPort()` is the sender's port.
4. `var s = plugins.udp.createSocket(4321); s.sendPacket('127.0.0.1', p)` without a port returns `true` and throws nothing. After `s.start(cb)` the callback fires with the packet.
5. `plugins.udp.createSocket(4321).getReceivedPacket()` before `start()` throws nothing. `testPacket(p)` before `start()` queues the packet without calling a callback, and the queue is empty after `start()`.

**Regression checks**
1. Interop: send ASCII text and text with accented letters (2-byte) from the new build to an older build and back. The bytes on the wire must be identical to before (packet capture if possible).
2. Fill a packet to within 4 bytes of the 64000 limit with `writeUTF`. A string that fits exactly is written. A string 1 to 4 bytes too long returns `0`, and `getLength()` and `getIndex()` stay unchanged.
3. Restart: `start()`, receive, `close()`, then a new socket on the same port. The queue starts empty and callbacks still fire once per packet burst.
4. Search in-house solutions and samples for use of the `writeUTF` return value and for two-argument `socket.sendPacket(`.

Automated: `runJUnitTests` for `JSPacketTest`, `UDPSocketTest` and `UDPProviderTest` (project `com.servoy.extensions`, `junitVersion: "6"`, one className per run). The regression phase reported 45 of 45 passing.

## Possible improvements and follow-ups
- **Follow-up case (draft prepared, not yet filed):** `JSPacket.readUTF` bounds check `index + utflen <= enclosed.getLength()` (`JSPacket.java:445`) overflows `int` for a length prefix near `0x7FFFFFFD`. The check then passes and `new char[utflen]` asks for about 4 GB. `OutOfMemoryError` is not caught by `catch (Exception e)`. It existed before this commit. The reviewer decided it belongs in a separate case. Fix direction: `utflen <= enclosed.getLength() - index`. The overflow was confirmed by reading the code and not executed.
- **Release notes:** list the `writeUTF` return value, the exact-fit and prefix-aware check, the `readUTF` 3-byte fix, the `getHost` literal IP (null without an address), `sendPacket(host, packet)` using the bound port, and the before-start access in both 2026.3.3 LTS and 2026.12.
- **Release status:** tag `2026.3.3` exists (dated 2026-12-10) while Jira still lists the Fix Version 2026.3.3 LTS as unreleased. Check which is correct.
- `UDPSocket.sendPacket(host, packet)` on `createSocket(0)` (ephemeral port) now "succeeds" by sending to a random port, silently. A script that caught the old exception and then called the 3-argument overload now sends twice. Both are unusual script patterns.
- Pre-existing and unchanged: the receive buffer in `UDPSocket`/`UDPProvider` is unbounded, and calling `UDPSocket.start()` twice creates a second handler on the same socket.

## Release-target check
Not listed: the verdict is `MATCH`. `origin/lts_2026` (2026.3.3 LTS) and `origin/release` (2026.12.0 rc) contain `eceae9e5`, and so do the tags `2026.3.3` and `2026.12_RC1`.

## Documentation drift fixed during the review
- `JSPacket.js_getHost` javadoc now says "IP address" instead of "name of the host" / "hostname or IP address".
- `docs/SVY-21873-triage.md` and `docs/SVY-21873-udp-plugin-utf-host-port-buffer.spec.md` now say the `sendPacket` port defect comes from `c24fd42b` (SVY-20061, 2025) and not from the 2010 code.
- `.opencode/sdd/project-context-java.md`: the branch line and the surefire include were updated.
