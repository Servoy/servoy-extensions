# Spec: SVY-21865 — File plugin (web client): streamFilesToServer drops the target folder, readFile(JSFile, size) ignores size

## 1. Goal
Fix two independent defects in the file plugin for the browser clients (web, NG, headless), both in
`com.servoy.extensions/src/com/servoy/extensions/plugins/file/FileProvider.java`:

1. `plugins.file.streamFilesToServer(upload, remoteJSFile)` must keep the sub folder of a remote JSFile target
   (`convertToRemoteJSFile("/sub/target.pdf")` writes `<upload folder>/sub/target.pdf`), like the String form does.
2. `plugins.file.readFile(JSFile, size)` must honour `size` (today the whole file is read into memory).

Scope is bounded by the approved approach (triage report `docs/SVY-21865-triage.md`, approach 1).

## 2. Background

### 2.1 Origin
Both branches were introduced by commit `9e2a9361` (SVY-21330, "file plugin: remove smart client code", 2026-11-24), which
merged `WebFileProvider` into `FileProvider`. The ticket's names `WebFileProvider` / `WebFileProviderTest` are stale: the code is
in `FileProvider` and the tests are in `test/com/servoy/extensions/plugins/file/FileProviderWebClientTest.java`
(`uploadToARemoteJSFileOnlyUsesItsName`, `readFileOfAJSFileReturnsAllBytes`; these pin the current, wrong behaviour from SVY-21823).

### 2.2 streamFilesToServer (`js_streamFilesToServer(Object, Object, Function)`, ~lines 2807-2819)
- Remote JSFile target: `serverFileName = extractName(((RemoteFile)abstractFile).getAbsolutePath())`. `extractName` (~line 3055) keeps only the
  last segment, so the folder is lost.
- `RemoteFile.getAbsolutePath()` already returns the path relative to the default folder, with a leading `/`, the same shape as the
  String target. It can feed the shared code unchanged. `FilePluginUtils.filePathCheck` is therefore not needed for this branch.
- Non-remote JSFile target: `extractName(abstractFile.getName())`. It has no server folder, so name only stays.
- Shared code afterwards: "no '.' in the last segment means folder" heuristic, `dest = new File(serverFolder, serverFileName)`,
  `FilePluginUtils.checkParentFile(dest, serverFolder)` (SecurityException "Browsing on the server out of the defaultFolder is not allowed"),
  `mkdirs`, write. `checkParentFile` compares `File` parents and does not normalise `..` (code comment: SVY-21860), so a remote path
  with `..` segments is not necessarily rejected today. Using the full path makes that more reachable.

### 2.3 readFile (`readFile(Object, long)`, lines 2284-2296)
- Browser client + JSFile: returns `((JSFile)file).jsFunction_getBytes()` and ignores `size` (comment mentions SVY-21865).
- Other path: `getFileFromArg(file, true)` then `Utils.readFile(f, size)`. For an upload without a backing file `JSFile.getFile()` is null,
  which is why the browser branch exists.
- The no-size overloads call `js_readFile(file, -1)`, so they must keep returning everything.

### 2.4 Verified: `Utils.readFile(File, long)`
Source read in `servoy-client/servoy_shared/src/com/servoy/j2db/util/Utils.java:2713` (checkout `servoy_2026.03`):
- `f == null` or not existing: `null`.
- `size < 0` or `size > f.length()`: whole file (`bytesToRead = length`).
- `size == 0`: not special cased, `bytesToRead = 0`, result is an empty `byte[0]` (not null).
- `0 < size <= length`: first `size` bytes.
- IOException: logged, falls through to the end of the method (not verified what is returned after line 2759, assumed `null`).
The byte-truncation path for uploads must match these semantics exactly (size 0 gives an empty array).

### 2.5 Git history
All affected lines blame to `9e2a9361` (SVY-21330). The `Utils.readFile` / `getFileFromArg` path has honoured `size` since 2010/2012.
Related: SVY-21823 (unit tests that pinned the current behaviour), SVY-21860 (`checkParentFile` and `..`, open).

## 3. Design

### 3.1 Fix 1: remote JSFile target keeps its folder
In `js_streamFilesToServer`, for `abstractFile instanceof RemoteFile` set
`serverFileName = ((RemoteFile)abstractFile).getAbsolutePath();` (no `extractName`). Leave the non-remote JSFile branch
(`extractName(abstractFile.getName())`), the String branch and the default-name branch unchanged. The existing folder heuristic,
`checkParentFile` and `mkdirs` code then applies identically to the String form.

### 3.2 `..` segments (coordination with SVY-21860)
Keep the `checkParentFile` call. This spec does not change `FilePluginUtils.checkParentFile`. Fix 1 must not ship without a test for
a remote JSFile whose path contains `..` (e.g. `convertToRemoteJSFile("/../outside.pdf")`):
- the test asserts that nothing is written outside `serverFolder` (always required), and
- asserts a `SecurityException` (surfaced the way the existing traversal tests in `FileProviderWebClientTest` observe it) if the current
  `checkParentFile` rejects it.
If the test shows `..` is NOT rejected and the file lands outside the folder, the implementer must not widen scope silently: add a minimal guard in
`js_streamFilesToServer` for the remote branch (reject when the normalised `dest` is not under the normalised `serverFolder`, throwing the same
`SecurityException` message), note it in the commit, and mention SVY-21860 in the final report. First check how `RemoteFile` builds `getAbsolutePath()` for
such input, since it may already normalise.

### 3.3 Fix 2: honour `size` for a JSFile in the browser client
Replace the browser branch body in `readFile(Object, long)` by:
1. `JSFile jsFile = (JSFile)file; File f = jsFile.getFile();`
2. If `f != null && f.isFile()`: `return Utils.readFile(f, size);`.
3. Else `byte[] bytes = jsFile.jsFunction_getBytes();` and if `bytes != null && size >= 0 && size < bytes.length` return
   `Arrays.copyOf(bytes, (int)size)`; otherwise return `bytes` (size < 0 or size >= length gives the whole content; `size == 0` gives an empty array).
Update the comment to describe the new behaviour and drop the "size is not used" note. Check at implementation time that `JSFile.getFile()` is
safe to call for remote and upload-backed files (returns null, does not throw); if a remote file with a backing `File` is exposed differently,
use the bytes path for it (still correct, only less memory efficient).

### 3.4 Release note (behaviour change, required)
Add this entry to the release notes for the version that ships the fix:

> File plugin: `plugins.file.streamFilesToServer(uploadedFiles, serverFiles)` now keeps the folder of a remote JSFile target (for example
> `plugins.file.convertToRemoteJSFile('/sub/target.pdf')` is written to `<default folder>/sub/target.pdf`; before it was written to
> `<default folder>/target.pdf`, the same as already happened with the String form). Solutions that relied on the old flattening will now find
> the files in sub folders. Also, `plugins.file.readFile(file, size)` with a JSFile now returns at most `size` bytes in the web, NG and headless client.

Do not create a release note file in this repo; the text is handed to the release process (mention it in the final report/commit message body).

## 4. Implementation plan
1. `FileProvider.js_streamFilesToServer`: change the RemoteFile branch as in 3.1.
2. `FileProvider.readFile(Object, long)`: implement 3.3 (add `java.util.Arrays` import if missing).
3. Tests in `test/com/servoy/extensions/plugins/file/FileProviderWebClientTest.java` (JUnit 6, `@TempDir`, no mocks of java.io, no sleeps):
   - Replace `uploadToARemoteJSFileOnlyUsesItsName` with `uploadToARemoteJSFileKeepsItsFolder`: asserts `serverFolder/sub/target.pdf` exists with the
     uploaded content and `serverFolder/target.pdf` does not.
   - Add: remote target without extension (`/sub/folder`) is treated as a folder and the uploaded file name is appended; remote target with `..` segments
     per 3.2; non-remote JSFile target still uses the name only (guards the unchanged branch).
   - Replace `readFileOfAJSFileReturnsAllBytes` with tests for local JSFile (real file in `@TempDir`), remote JSFile and an upload without backing file
     (bytes only), each with `size` smaller than, equal to and larger than the content length, plus `size == 0` (empty array), `size < 0`, and the no-size
     overload returning everything. Reuse the existing helpers/fakes of the test class.
4. Run via Eclipse MCP: `getCompilationErrors` on `com.servoy.extensions`, then `runJUnitTests` (project `com.servoy.extensions`, class
   `FileProviderWebClientTest`, `junitVersion: "6"`), and the other `FileProvider*Test` classes for regressions.
5. Commit message: `SVY-21865 <description> [ai]` with the `Co-Authored-By: opencode <noreply@opencode.ai>` trailer, body containing the release note text of 3.4.
6. If AGENTS.md has a per-ticket test section for the file plugin, add a short SVY-21865 entry; otherwise skip (do not create other files).

## 5. Acceptance criteria
- [ ] `streamFilesToServer(upload, convertToRemoteJSFile("/sub/target.pdf"))` writes `<folder>/sub/target.pdf` and not `<folder>/target.pdf`.
- [ ] A remote target without extension is treated as a folder (file name appended), same as the String form.
- [ ] A non-remote JSFile target still uses the file name only.
- [ ] A remote target with `..` segments never writes outside the upload folder; the test is present and green (SecurityException when rejected).
- [ ] `readFile(JSFile, size)` returns exactly `min(size, length)` bytes for local JSFile, remote JSFile and upload-only JSFile; `size == 0` gives an empty array; `size < 0` and the no-size overload give the whole content.
- [ ] `readFile(String, size)` and the smart-client-free paths are unchanged.
- [ ] Old tests `uploadToARemoteJSFileOnlyUsesItsName` and `readFileOfAJSFileReturnsAllBytes` are replaced, all tests in the file plugin test package pass, zero compilation errors.
- [ ] The release note text of 3.4 is in the commit message body / final report.

## 6. Out of scope
- Changing `FilePluginUtils.checkParentFile` itself (SVY-21860), except the minimal guard in 3.2 if the new test proves a traversal.
- Streaming reads for uploads (approach 3), changes to non-remote JSFile target naming, changes in core (`Utils`, `JSFile`, `RemoteFile` are read-only here).
- Renaming/moving classes mentioned by the stale ticket text.

## 7. Open questions
| Question | Owner | Status |
|----------|-------|--------|
| Does the current `checkParentFile` reject `..` in a remote JSFile path (and does `RemoteFile.getAbsolutePath()` normalise it)? Decided by the new test (3.2). | implementer | open |
| What `Utils.readFile` returns after a caught IOException (code after line 2759 not read)? Assumed `null`; not pinned by tests. | implementer | open |
| Does `JSFile.getFile()` return null without throwing for remote and upload-only files? Check while implementing 3.3. | implementer | open |
