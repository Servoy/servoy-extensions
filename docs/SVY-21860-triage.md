# Triage Report — SVY-21860

**Subject:** File plugin: checkParentFile does not stop '../' path traversal in streamFilesToServer

**Verdict:** PROCEED

## Reported problem
`FilePluginUtils.checkParentFile(File f, File defaultFolder)` walks `f.getParentFile()` and compares with `File.equals()`. `File.equals()` compares path strings and does not resolve `..`. So `new File(root, "../x.txt")` reaches `root` as its grand-parent and the check returns true, although the file resolves outside `root`. In `FileProvider.js_streamFilesToServer` (web/NG client) the destination name comes from the script's `serverFiles` argument. The only other check is `filePathCheck()`, which only requires a leading `/`. A name like `/../../x` therefore creates folders and overwrites files outside the default upload folder, with the rights of the server process.

A comment (Laurian Vostinar, 2026-11-24) lists more places that build `new File(mainFolder, <script path>)` without any containment check. Fixing `checkParentFile` alone is not enough.

The ticket also proposes a fix: compare normalized paths (`toAbsolutePath().normalize().startsWith(...)`), or canonical paths. It asks to decide between the two and to check the other callers.

## Root-cause assessment
Verified in the current checkout (branch lts_2026).

`FilePluginUtils.checkParentFile` (lines 41-52) is unchanged and still has the bug. Its recursion only uses `File.equals()` on the parent chain. Nothing is normalized. The history of this file (SVY-21330, SVY-21823, SVY-19658, older commits) never touched this logic.

Status per entry point:

| Entry point | Status |
|---|---|
| `FilePluginUtils.checkParentFile` | **Open.** Still string-based. The only unit tests are `FilePluginUtilsTest` lines 39-61, which cover no `..` case. |
| `FileProvider.js_streamFilesToServer` with a **String** server target (`FileProvider.java` ~2839-2865) | **Open.** `remoteTarget` is false, so only the broken `checkParentFile` runs. The disabled test `FileProviderWebClientTest.uploadOutsideTheServerFolderIsRejected` (line 514, `@Disabled("SVY-21860 ...")`) uses exactly `"/../escaped.pdf"`. The code comment at line 2863 still says "(SVY-21860: it does not)". |
| `FileProvider.js_streamFilesToServer` with a **remote JSFile** target | **Covered by SVY-21865** (commit 18b627f8). An extra `normalize().startsWith()` check applies only when `remoteTarget` is true. Tests exist: `uploadToARemoteJSFileWithDotDotIsRejectedAndWritesNothingOutside` and `...InTheMiddleIsRejected`. This is a local workaround. It is not a fix of the shared guard. |
| `FileProvider.js_streamFilesToServer`, default name / non-remote JSFile | Name only, via `extractName` (strips the folder). Not exploitable. |
| `RemoteFile.renameTo(String)` (`RemoteFile.java:115`) | **Open.** `new File(mainFolder, destPath)` with only a leading `/` check. It also does `dest.delete()` first, so it can delete files outside the folder. |
| `JSFile.js_convertToRemote(String)` (`JSFile.java:472`) | **Open.** `new File(mainFolder, fileName)` with no check. It writes the content there with `FileOutputStream`. |
| `FileProvider.js_convertToRemoteJSFile(String)` (`FileProvider.java:2440`) | **Open.** Only a leading `/` check. The returned JSFile can be read, written, renamed or deleted. |
| `FileProvider.getRemoteFolderContents` (`FileProvider.java:2641`) | **Open.** `new File(mainFolder, targetFolder.toString())`. Lists folders outside the upload folder. |
| `FileProvider.js_streamFilesFromServer` (`FileProvider.java:3051`) | **Open.** `new File(mainFolder, serverObjects[i].toString())`. Streams outside files to the client. |
| Smart client `ToServerWorker` | **Gone.** Removed by SVY-21330 (commit 9e2a9361). |

Other path forms:
- Backslashes: on Windows `File` treats `\` as a separator, so `/..\..\x` also traverses. `filePathCheck` only checks the first char. `Path.normalize()` handles this on Windows. On Linux `\` is a normal character and is harmless.
- Absolute paths: `new File(parent, "/abs")` does not replace the parent, because `File` concatenates. Absolute paths are not a bypass.
- URL-encoded `%2e%2e`: never decoded by this code, so it is a literal name. Not an issue.
- Symlinks: `normalize()` does not resolve them. `getCanonicalPath()` does. Whether a symlink inside the upload folder can be created by a user is unclear. See the open decision below.
- Prefix pitfall: the fix must compare `Path` components (`Path.startsWith`). A string `startsWith` would accept `/srv/folder2` for `/srv/folder`.

## Ticket premise check
The diagnosis is correct and confirmed in code. The proposed fix (normalized-path `startsWith`) is sound. Two points from the comment and from the code need attention:
- The fix must go into the shared guard (one helper), not just into `checkParentFile`. Otherwise `RemoteFile.renameTo`, `convertToRemote`, `convertToRemoteJSFile`, `getRemoteFolderContents` and `streamFilesFromServer` stay open. A rename or convert can also delete or overwrite outside files.
- The SVY-21865 workaround in `js_streamFilesToServer` becomes redundant once the shared helper is correct. The stale comments at lines 2859 and 2863 should be cleaned up. The comment describing intent ("prevents case where serverFileName contains ../") must stay and become true.

The "Not verified end-to-end" caveat from the ticket does not matter: the String path reaches only the broken guard, and the disabled test documents it.

## Approaches considered
1. **Fix `checkParentFile` with normalized `Path.startsWith`, and add a shared helper (e.g. `FilePluginUtils.resolveInside(File mainFolder, String path)` that throws `SecurityException`) used by all entry points.**
   - Pros: closes every listed path with one rule. Pure path logic, no I/O. No checked exceptions. Unit-testable with `@TempDir`. Matches the ticket's AC and the comment.
   - Cons: touches several classes. Does not resolve symlinks. Behaviour change: callers that relied on `..` now get an exception.
2. **Same as 1 but use `getCanonicalFile()`.**
   - Pros: also stops symlink escapes.
   - Cons: needs disk I/O and throws `IOException`. It can change behaviour for legit setups where the upload folder itself is a symlink (the main folder must then be canonicalized too).
3. **Fix only `checkParentFile` (the literal ticket title).**
   - Pros: minimal. Enables the `@Disabled` test.
   - Cons: leaves five other entry points open, including delete and overwrite. Not acceptable given the comment's acceptance criteria.
4. **No code change.**
   - Pros: none.
   - Cons: a real path traversal (write, delete, list and read outside the upload folder) stays. The disabled test and the stale comments show the known gap. Not acceptable.

## Recommendation
PROCEED with approach 1.
- `checkParentFile`: replace the `equals()` walk with `defaultFolder.toPath().toAbsolutePath().normalize()` and `f.toPath().toAbsolutePath().normalize()` plus `target.startsWith(base)`. Keep the null handling (`f == null` returns false) and keep "the folder itself" as true.
- Add one shared helper to `FilePluginUtils` that resolves a script-supplied path against the main folder and throws `SecurityException("Browsing on the server out of the defaultFolder is not allowed")` when it escapes. Use it in `js_streamFilesToServer` (String and remote JSFile forms, replacing the SVY-21865 workaround), `RemoteFile.renameTo(String)`, `JSFile.js_convertToRemote`, `FileProvider.js_convertToRemoteJSFile`, `getRemoteFolderContents` and `js_streamFilesFromServer`.
- Handle `InvalidPathException` (for example NUL characters) as a rejection.
- Tests: extend `FilePluginUtilsTest` (`..`, `a/../../x`, `../../etc/passwd`, mixed separators, sibling prefix such as `server2`, the folder itself, direct child, nested; `@TempDir` only). Enable `FileProviderWebClientTest.uploadOutsideTheServerFolderIsRejected` and remove the `@Disabled`. Add cases for each other entry point, with a temp folder as the server folder and a mocked `IFileService`. Check that nothing was created, deleted or listed outside.
- Update `AGENTS.md` testing notes for SVY-21860.

Open decision for the human: `normalize()` (recommended, pure) versus canonical paths for symlink protection. Normalize is enough for the reported `../` problem. Symlink hardening can be a follow-up if the product allows symlinks in the upload folder.

## Git history findings
- `FilePluginUtils.java`: last commits 9e2a9361 (SVY-21330), 75518ff6 (SVY-21823). `checkParentFile` has been the same since the original code (ee28dfb0 era, with the web client streaming support). No earlier fix and no prior spec for SVY-21860 in `docs/`.
- `FileProvider.java`: 18b627f8 (SVY-21865) added the remote-target-only normalized check and the comment pointing to SVY-21860, plus the disabled test for the String form. 9e2a9361 (SVY-21330) removed the smart client path, which removes the `ToServerWorker` item from the comment.
- No dependency or JDK change is involved. This is a long-standing defect, not a regression.
- The fix version on the ticket is 2026.3.3 LTS. SVY-21860 is related to SVY-21823 and SVY-21865.
