# Review summary — SVY-21860

**Risk: ELEVATED.** The path traversal fix looks sound and no bypass was found. The rating comes from a behaviour change on the `lts_2026` patch line: a symbolic link inside the default folder that points outside it now throws `SecurityException` to customer scripts.

**Reviewed:** servoy-extensions `8d372057` (file plugin: server paths stay inside the default folder, `..` and symbolic links). Also on `origin/release` and `origin/lts_2026`.

**Release-target check: MATCH.** `origin/release` (2026.12.0) and `origin/lts_2026` contain the commit, and tag `2026.3.3` contains it too. Open point: Jira shows 2026.3.3 LTS as unreleased, but the tag exists and `lts_2026` is already bumped to 2026.3.4.

## Manual test plan

**Verifying the fix**
1. In a web or NG client, call `plugins.file.streamFilesToServer` with the server file name `/../../escaped.pdf`. It must throw a SecurityException, and no file may appear outside the default folder.
2. Repeat with `a/../../x`. Also try `convertToRemoteJSFile('/../x')`, `JSFile.convertToRemote` and `streamFilesFromServer` with the same patterns. All must throw.
3. Create a symbolic link `<default folder>/out -> /tmp/outside` and use `/out/file` in each operation above. All must throw, and `/tmp/outside` stays unchanged.
4. Legitimate paths still work: `/a/b.txt`, a new nested folder, a new upload target.

**Regression checks**
1. With a default folder that is itself a symbolic link, all remote file operations still work.
2. With a link inside the default folder that points outside it, remote operations through that link throw a SecurityException, and folder listings leave the entry out.
3. With no default folder available, `convertToRemoteJSFile` throws a SecurityException; it no longer returns null.
4. When `streamFilesFromServer` gets a rejected remote file, the local target is left untouched and the callback receives the exception.
5. When `deleteFolder` or `copyFolder` runs on a remote folder that contains a link pointing outside, the operation stops and nothing on that folder level is deleted.
6. On a network share, list a folder with thousands of entries and read size and date of each. The time it takes must still be acceptable.

Automated: package `com.servoy.extensions.plugins.file` (project `com.servoy.extensions`, JUnit 6), with `-Dsvy.symlinks.required=true` where links can be created. Not run during the review. The manual test plan was posted to SVY-21860 (comment 235886).

## Possible improvements / follow-ups
- Links inside the default folder that point elsewhere (for example a NAS mount) now fail, with no opt-out or allow list. This needs a release note for the `lts_2026` patch, or an opt-in.
- `convertToRemoteJSFile` now throws instead of returning `null` when no default folder is available. Scripts that check `if (!f)` get an uncaught exception.
- A link pointing outside can no longer be deleted through the plugin, and `deleteFolder` refuses the whole level that contains one.
- Every `RemoteFile` property read now runs `toRealPath`. This may be slow on network shares; not measured.
- Open questions for the author: was `FileServerPlugin` checked for other unguarded `new File(mainFolder, ...)` calls, and is the destination folder of the top-level `copyFolder` covered by the entry-point conversion?
- Not verified: Windows and case-insensitive file systems, Spotbugs, references by JDT (grep only).
