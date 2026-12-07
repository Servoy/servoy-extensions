# Triage Report — SVY-21865

**Subject:** File plugin (web client): streamFilesToServer drops the target folder, readFile(JSFile, size) ignores size

**Verdict:** PROCEED

## Reported problem
Two independent defects in the file plugin on the web, NG and headless client:

1. `plugins.file.streamFilesToServer(upload, remoteJSFile)`: when the target is a remote JSFile (e.g. `convertToRemoteJSFile("/sub/target.pdf")`), the upload lands in `<upload folder>/target.pdf` instead of `<upload folder>/sub/target.pdf`. The String form (`"/sub/target.pdf"`) keeps the folder.
2. `plugins.file.readFile(JSFile, size)`: `size` is ignored and the whole file is read into memory. The String variant honours `size`.

The ticket proposes fixes for both. See the premise check.

## Root-cause assessment
Both are real and reproduced by reading the code. The ticket's class and test names are stale (see "Ticket premise check").

Code is in `com.servoy.extensions/src/com/servoy/extensions/plugins/file/FileProvider.java`.

1. streamFilesToServer, `js_streamFilesToServer(Object, Object, Function)`, lines ~2807-2819:
   - For a `JSFile` target backed by a `RemoteFile`, the code does `extractName(((RemoteFile)abstractFile).getAbsolutePath())`.
   - `extractName` (line 3055) returns only the last path segment, so the folder is dropped.
   - `RemoteFile.getAbsolutePath()` (RemoteFile.java:164) already returns the server path relative to the default folder (`mainFolder`), with a leading `/`. The same shape as a String target, so it can be fed into the existing flow unchanged.
   - For a non-remote JSFile target the code uses `extractName(abstractFile.getName())`, also name only. The ticket does not mention this branch. A non-remote target has no server folder, so keeping the name only is reasonable.
   - After the name is chosen, the shared code does the "no '.' means folder" heuristic, builds `new File(serverFolder, serverFileName)` and calls `FilePluginUtils.checkParentFile(dest, serverFolder)`.
2. readFile, `readFile(Object, long)`, lines 2284-2296:
   - In the browser client a `JSFile` returns `((JSFile)file).jsFunction_getBytes()` and never looks at `size`. The code comment even says "the size is not used for a JSFile there (SVY-21865)".
   - The other path (`getFileFromArg` + `Utils.readFile(f, size)`) honours `size`, but `getFileFromArg` uses `JSFile.getFile()`, which is null for an upload without a backing file. That is why the web branch exists.
   - A fix must therefore cover three cases: local or remote JSFile with a backing `File` (can use `Utils.readFile(f, size)`), and an upload with only bytes (truncate the byte array). The ticket says this. I could not read the `Utils.readFile` source (core bundle, read-only), so how it treats `size == 0`, negative and larger than file is as stated in the ticket and not verified here. The tests should pin it.

## Ticket premise check
- The problem is real and in this repo's code.
- The ticket says `WebFileProvider`, `WebFileProviderTest`, `uploadToARemoteJSFileOnlyUsesItsName`, `readFileOfAJSFileReturnsAllBytes`. `WebFileProvider` no longer exists. Commit `9e2a9361` (SVY-21330, "file plugin: remove smart client code") merged it into `FileProvider`. The tests are now in `test/com/servoy/extensions/plugins/file/FileProviderWebClientTest.java` (lines 268-275 and 343-352). The test method names are right, the class names are not.
- The code branches were added by that same commit (blame: all lines are `9e2a9361`, lvostinar, 2026-11-24). The old behaviour is therefore from the SVY-21330 merge of the web provider, not a recent regression elsewhere.
- Ticket's proposed fixes hold up. Two refinements:
  - Fix 1 must keep the SVY-21860 path check. Note `checkParentFile` compares `File` parents and does not normalise `..` segments (the code comment says so). A remote JSFile whose name contains `..` segments (`convertToRemoteJSFile("/../x")`) would flow through unchecked. Using the full path makes SVY-21860 more reachable on this branch, so the two cases should be coordinated (fix 1 should not ship without the check or with a test for `..`).
  - Also call `FilePluginUtils.filePathCheck` is not needed for the remote JSFile path, since `getAbsolutePath()` always starts with `/`.
- Behaviour change for fix 1: files from solutions that rely on the current flattening will land in subfolders. Ticket already asks for a release-note mention.

## Approaches considered
1. Fix both in `FileProvider` (recommended).
   - Fix 1: for a `RemoteFile` target use `getAbsolutePath()` as `serverFileName` (same as the String form). Keep the non-remote branch name-only.
   - Fix 2: in the web branch, if `getFile()` is a real file use `Utils.readFile(f, size)`, otherwise get the bytes and truncate to `size` when `0 <= size < length` (size < 0 or larger: whole content, as the ticket describes).
   - Pros: small, local, matches ticket and existing tests; no API change. Cons: behaviour change for fix 1; `..` handling depends on SVY-21860.
2. Fix only readFile and leave streamFilesToServer to be done together with SVY-21860.
   - Pros: avoids shipping a path change before the traversal check. Cons: leaves a documented inconsistency and splits one reviewed ticket.
3. Fix 2 by streaming (read only `size` bytes from `getInputStream()`) for all JSFile types.
   - Pros: no full file in memory for uploads either. Cons: larger change, `getInputStream` may be null for some uploads, diverges from `Utils.readFile` semantics.
4. No code change.
   - Pros: no behaviour change risk. Cons: the two inconsistencies stay, `readFile(JSFile, size)` keeps loading whole files into memory (can matter for big files), and the ticket's acceptance criteria are not met.

## Recommendation
PROCEED with approach 1.

Tests (same module, `FileProviderWebClientTest`, JUnit 6, no running client, `@TempDir` only):
- Replace `uploadToARemoteJSFileOnlyUsesItsName` with a test asserting `serverFolder/sub/target.pdf` exists and `serverFolder/target.pdf` does not. Add a test for a remote target without extension (folder heuristic) and one for a remote JSFile with `..` segments (coordinate with SVY-21860; assert the SecurityException or that nothing is written outside the folder).
- Replace `readFileOfAJSFileReturnsAllBytes` with tests for: local JSFile, remote JSFile and upload without backing file, each with `size` smaller than, equal to and larger than the content, plus `size < 0` and no-size overload returning everything.
- Add a release note entry about where remote JSFile targets are written.

Open point for the implementer: confirm `Utils.readFile(File, long)` behaviour for `0` and negative sizes in `servoy_shared` before pinning it in tests.

## Git history findings
- `git blame` of lines 2286-2290 and 2807-2819 of `FileProvider.java`: commit `9e2a9361` "SVY-21330 file plugin: remove smart client code [ai]" (2026-11-24). It merged `WebFileProvider` into `FileProvider` (`git log -S WebFileProvider` shows `1430277e SVY-21823 Unit tests for WebFileProvider` and `9e2a9361`).
- Surrounding lines of `readFile` (`Utils.readFile(f, size)`, `getFileFromArg`) date from 2010/2012 and have always honoured `size`.
- Related: SVY-21823 (unit tests, in review; pinned the current behaviour), SVY-21860 (`checkParentFile` and `../`, open). No prior triage or spec for SVY-21865 in `docs/`.
- No dependency or JDK bump involved.
