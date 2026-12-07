# Spec: SVY-21860 — File plugin: checkParentFile does not stop '../' path traversal

## 1. Goal
Make every place in the file plugin that maps a script-supplied server path onto the server (default) folder reject paths that escape that folder, both lexically (`..`, `a/../../x`, mixed separators on Windows, NUL) and through symbolic links (a link inside the folder that points outside). One shared containment rule is used everywhere, so web/NG clients can no longer create, overwrite, rename over, delete, list or read files outside the default folder.

Human decision at the spec gate: symlink escape protection is IN SCOPE for this case (no follow-up). This overrides the triage recommendation "normalize(), not canonical paths".

## 2. Background
Triage report: `docs/SVY-21860-triage.md` (authoritative for the entry-point analysis; its "normalize only, symlinks as follow-up" recommendation is superseded by the decision above). Approach: Approach 1 of the triage (shared helper, one rule for all entry points), extended with a symlink step (the disk-based part of Approach 2, with the base folder resolved too).

### 2.1 Root cause
`FilePluginUtils.checkParentFile(File, File)` walks `getParentFile()` and compares with `File.equals()`, which compares path strings and does not resolve `..`. `new File(root, "../x.txt")` has `root` as its parent chain ancestor, so the check passes although the file is outside `root`. `FilePluginUtils.filePathCheck` only requires a leading `/`. Nothing resolves symlinks either.

### 2.2 Affected entry points (all in `com.servoy.extensions/src/com/servoy/extensions/plugins/file`)
| Entry point | Today |
|---|---|
| `FilePluginUtils.checkParentFile` | string based, broken |
| `FileProvider.js_streamFilesToServer` (String target) | only `checkParentFile`; disabled test `FileProviderWebClientTest.uploadOutsideTheServerFolderIsRejected` |
| `FileProvider.js_streamFilesToServer` (remote JSFile target) | SVY-21865 workaround (`remoteTarget && normalize().startsWith`), plus stale SVY-21860 comments (~lines 2859, 2863) |
| `RemoteFile.renameTo(String)` | `new File(mainFolder, destPath)`, leading `/` only; `dest.delete()` first |
| `JSFile.js_convertToRemote(String)` | `new File(mainFolder, fileName)`, no check, writes content |
| `FileProvider.js_convertToRemoteJSFile(String)` | `new File(mainFolder, path)`, leading `/` only |
| `FileProvider.getRemoteFolderContents` | `new File(mainFolder, targetFolder.toString())` |
| `FileProvider.js_streamFilesFromServer` | `new File(mainFolder, serverObjects[i].toString())` |

The smart client `ToServerWorker` is gone (SVY-21330). Default name / non-remote JSFile uploads use `extractName` only and are not exploitable.

### 2.3 Git history
Triage findings: `checkParentFile` unchanged since the original web client streaming code; 18b627f8 (SVY-21865) added the remote-only normalized check and the disabled String-form test; 9e2a9361 (SVY-21330) removed the smart client path. Long-standing defect, not a regression. Related: SVY-21823, SVY-21865 (its `FileProviderWebClientTest` tests for `..` in remote targets must keep passing).

### 2.4 Path forms considered
- Windows `\` is a separator: `Path.normalize()` handles it; on Linux `\` is a normal character (harmless).
- `new File(parent, "/abs")` concatenates, so absolute paths are not a bypass.
- `%2e%2e` is never decoded, so it is a literal name.
- Prefix pitfall: compare `Path` components (`Path.startsWith`), never strings (`/srv/folder2` must not match `/srv/folder`).
- Symlinks (now in scope): `normalize()` does not resolve them, so a link `folder/link -> /etc` makes `folder/link/passwd` pass the lexical check. A user can plant such a link through any other means that writes to the upload folder (admin, deployment, another application), so the check must resolve real paths.
- Cases to handle explicitly:
  - Symlink inside the folder pointing to a location still inside the folder: allowed.
  - Dangling symlink (target does not exist): judged on where it points, see 3.2 step 2; a dangling link pointing outside is rejected, so a write through it cannot create a file outside.
  - Symlinked sub-folder pointing outside: write, list, read, rename and delete through it are all rejected.
  - The base folder itself is a symlink, or is given as a relative path: keeps working, because the base is resolved with `toRealPath()` as well.
  - Final component is a symlink (rename/delete operate on the link itself): see 3.3, judged on its real target.

## 3. Design

### 3.1 `FilePluginUtils.checkParentFile`
Keep the signature. New behaviour, in two steps (lexical first, then symlink):

Step 1, lexical (no disk access):
- `f == null` returns `false` (kept).
- Both files converted with `toPath().toAbsolutePath().normalize()`; the candidate must satisfy `target.startsWith(base)` (component based). The folder itself is allowed. This rejects `..` escapes without touching the disk.
- `InvalidPathException` is caught and returns `false`.
- `defaultFolder == null` keeps current behaviour as far as it matters (not expected; do not add handling beyond not throwing a new exception type).

Step 2, symlink (only when step 1 passed):
- `realBase = base.toRealPath()`. The base folder is resolved too, so a base that is itself a symlink or was given relative keeps working. If the base cannot be resolved (does not exist, `IOException`) the check fails closed (returns `false`).
- Candidate real location: if the (normalized) candidate exists, `candidate.toRealPath()`. If it does not exist yet, walk up with `getParent()` to the deepest existing ancestor and use that ancestor's `toRealPath()`. The not-yet-existing remainder is plain names (`..` was removed by `normalize()`), so it cannot escape.
- For a dangling symlink `Files.exists` (which follows links) is false, so the walk would miss the link. Use `Files.exists(p, LinkOption.NOFOLLOW_LINKS)` in the walk; when the existing element is a symbolic link whose target does not exist, resolve the link target explicitly (`Files.readSymbolicLink`, resolved against the link's parent, normalized, then run the same existing-ancestor resolution on that target) and judge that. A dangling link whose target lies outside is rejected; one pointing inside is allowed.
- Require `realCandidate.startsWith(realBase)` (`Path` components, never strings).
- Any `IOException`, `InvalidPathException`, `SecurityException` (from the file system) or other failure while resolving is a rejection (return `false`, fail closed).
- The result keeps "the folder itself is allowed".
- Javadoc: "true if f is the defaultFolder or lies below it, both after normalization and after resolving symbolic links (real path of f, or of its deepest existing ancestor, below the real path of defaultFolder)". Documents the I/O and the TOCTOU residual (3.5).

### 3.2 Shared helper
```java
public static File resolveInside(File mainFolder, String path) throws SecurityException
```
- Builds `new File(mainFolder, path)` (same concatenation semantics as today, so legitimate callers see no change).
- If `!checkParentFile(result, mainFolder)` (covers lexical escape, symlink escape, `InvalidPathException`, null path, unresolvable base) throws `new SecurityException("Browsing on the server out of the defaultFolder is not allowed")`; otherwise returns the un-normalized `File` as before, so paths given back to the script stay as before.
- Does disk reads (real path resolution) but never writes or creates anything.
- The message is a constant; the offending path is never echoed, and neither is the resolved real path or the `IOException` message.
- A second overload `resolveInside(File mainFolder, File candidate)` (or an equivalent private check) may be added for `js_streamFilesToServer` where `serverFolder` is the base and the name is already composed; the rule is the same.

### 3.2.1 Deviation after code review: the checked path is the used path
A lexically normalized path is not what the OS uses: `link/../x` with `link` a symlink pointing outside resolves to `<outside>/../x`. Therefore:
- `checkParentFile` rejects (fail closed) any `File` that still contains a `..` component. Callers must hand in a normalized file.
- `resolveInside` returns the normalized file (`new File(mainFolder, <relative normalized path>)`, or `mainFolder` itself), so what is checked is exactly what is used and no `..` is left for the OS. It keeps the `mainFolder` prefix as given (relative or symlinked base keeps working).
- For a dangling symlink the link target is not normalized before resolution: a target containing a `..` component is rejected, other targets are resolved step by step.
- `RemoteFile` re-checks containment (`checkInside()`, outside any try block) in every method that touches the disk: createNewFile, mkdir, mkdirs, setLastModified, setReadOnly, getBytes, setBytes, getInputStream, listFiles, list, getFolderContent, exists, delete, renameTo.

### 3.3 Use in entry points
- `js_streamFilesToServer`: replace `dest = new File(serverFolder, serverFileName)` plus the `checkParentFile || (remoteTarget && ...)` block with `dest = FilePluginUtils.resolveInside(serverFolder, serverFileName)`. Remove the `remoteTarget` local if it is no longer used. Remove the stale SVY-21860 comments; keep the intent comment ("prevents case where serverFileName contains "../" in its path"), now true. Both the String form and the remote JSFile form go through it. Thrown `SecurityException` behaviour is as before (nothing created before the check). Folders created below `serverFolder` (`mkdirs`) happen only after the check, so a symlinked sub-folder pointing outside cannot be used to create folders outside.
- `RemoteFile.renameTo(String)`: keep the `IllegalArgumentException` for null / no leading `/`; compute `dest` with `resolveInside(mainFolder, destPath)` BEFORE any `exists()`/`delete()`. The `SecurityException` must propagate (it must not be wrapped by the existing `catch (Exception)` into a `RuntimeException`): do the resolve outside the try block. Also check the source file (this RemoteFile's own file) with the same rule before rename, because it may have been reached through a symlink created after it was handed out.
- `RemoteFile.delete` (and other RemoteFile operations on an existing file, if they take the file from `mainFolder`): decision for a final component that is a symlink: delete/rename operate on the link itself, but the check judges the link's REAL TARGET. The target must lie inside the base folder, otherwise the operation is rejected with the `SecurityException`. Rationale: a link to an outside location is exactly the escape being closed, and refusing is simpler and safer than special-casing "operate on the link only". A link pointing inside the folder is allowed and is deleted/renamed as a link, as today. Implementation: `checkParentFile` already resolves the final component (existing candidate `toRealPath()`, dangling link via 3.1 step 2), so no extra code is needed beyond calling `resolveInside`/`checkParentFile` at those sites. The implementer lists the RemoteFile methods that touch the disk (`delete`, `renameTo`, and any read/write methods that build their file from `mainFolder`) and applies the rule where the path originates from script input or a stored path under `mainFolder`.
- `JSFile.js_convertToRemote(String)`: `destFile = resolveInside(mainFolder, fileName)` before opening the `FileOutputStream`. Nothing written when rejected.
- `FileProvider.js_convertToRemoteJSFile(String)`: keep the leading `/` check, build the RemoteFile from `resolveInside(mainFolder, path)`.
- `FileProvider.getRemoteFolderContents`: `resolveInside(mainFolder, targetFolder.toString())`. Entries of a listing that are symlinks pointing outside are not followed by this change (the listing only returns names); reading or writing them later goes through the check again.
- `FileProvider.js_streamFilesFromServer`: `resolveInside(mainFolder, serverObjects[i].toString())`.
- Where an existing `catch` would swallow or wrap exceptions into a different type or return `null` / empty on any exception, the `SecurityException` must still reach the caller; check each call site while implementing and, where the current code catches `Exception`, rethrow `SecurityException` explicitly.
- Existing `@SuppressWarnings("nls")` and licence headers kept; new strings in the style of surrounding code.

### 3.4 Behaviour change
Paths that contain `..` and stay inside the folder (e.g. `/a/../b.txt`) remain allowed. Paths that resolve outside, lexically or through a symlink, now throw `SecurityException`. A symlink inside the folder pointing to a location inside the folder stays allowed. A deployment that deliberately links a sub-folder of the upload folder to a location outside it stops working; this is intended (operators must configure the real folder as the default folder instead).

### 3.5 Known residual: TOCTOU
The check and the later use (open, write, rename, delete) are separate steps. A symlink created or swapped between the check and the use can still escape. This cannot be closed with `java.io`/`java.nio.file` path checks alone; it would need `O_NOFOLLOW`/`openat`-style APIs that the JDK does not expose portably. Documented as a known limitation, not solved here. The attacker needs write access to the upload folder's file system at the right moment, which is a much higher bar than the script-supplied `..` that this case closes. Mention it in the Javadoc of `checkParentFile` and in the AGENTS.md notes.

## 4. Implementation plan
1. `FilePluginUtils`: rewrite `checkParentFile` (lexical step, then symlink step as in 3.1); add `resolveInside`; update Javadoc (including the TOCTOU note).
2. `FileProvider.js_streamFilesToServer`: use `resolveInside`; drop the SVY-21865 workaround and the stale SVY-21860 comments; keep intent comments.
3. `RemoteFile.renameTo` (and the RemoteFile operations listed in 3.3), `JSFile.js_convertToRemote`, `FileProvider.js_convertToRemoteJSFile`, `getRemoteFolderContents`, `js_streamFilesFromServer`: use `resolveInside` as in 3.3; make sure `SecurityException` is not swallowed.
4. Tests (see section 5), in `com.servoy.extensions/test/com/servoy/extensions/plugins/file/`:
   - `FilePluginUtilsTest`: extend with `checkParentFile` and `resolveInside` cases using `@TempDir`: `..`, `a/../../x`, `../../etc/passwd`, mixed separators (`/..\\x`, asserted only where the OS treats `\` as separator, via `Assumptions`), sibling prefix `server2`, folder itself, direct child, nested child, `a/../b` inside, null file, NUL character (`InvalidPathException` handled), relative base folder. Symlink cases (each skipped when symlinks cannot be created, see below):
     - symlinked sub-folder pointing outside: `link/x` (not existing), `link/existing.txt` (existing outside file) and `link` itself are rejected;
     - symlink inside the folder pointing to another location inside the folder: allowed (existing target and not-yet-existing file below it);
     - symlink to an outside file as the final component: rejected (the real target is judged);
     - dangling symlink pointing outside: rejected; dangling symlink pointing inside: allowed;
     - nested chain (link to a link) ending outside: rejected;
     - base folder itself is a symlink to a real folder: children allowed, outside still rejected; base given as a relative path: children allowed;
     - sibling-prefix via symlink (`link -> ../server2`): rejected (component comparison);
     - base folder that does not exist: fail closed (`false`);
     - `resolveInside` throws `SecurityException` with the constant message for the symlink escape and the message contains neither the path nor the link target.
   - `FileProviderWebClientTest`: remove `@Disabled` from `uploadOutsideTheServerFolderIsRejected`; keep the SVY-21865 `..` tests green; add cases for `js_convertToRemoteJSFile`, `getRemoteFolderContents`, `js_streamFilesFromServer`, `RemoteFile.renameTo` (outside file survives, not deleted, not renamed), `JSFile.js_convertToRemote` (nothing written outside). Temp folder as the server folder, a sibling temp folder with a marker file as the "outside" target, mocked `IFileService`/server access as the class already does. Where cheap, add one symlink variant per entry point: a symlinked sub-folder inside the server folder pointing at the outside temp folder, then upload to `/link/x.pdf`, convert to remote `/link/x`, list `/link`, stream from server `/link/marker.txt`, rename to `/link/x` and delete via a RemoteFile whose path goes through the link; nothing outside is created, listed, read, renamed or deleted (marker file intact).
   - Symlink test helper (shared, in the test class or a small test-local helper): wraps `Files.createSymbolicLink(link, target)`; on `UnsupportedOperationException`, `IOException` or `SecurityException` (no privilege on Windows, file system without symlink support) calls `Assumptions.abort(...)`/`assumeTrue(false, ...)` so the test is skipped, not failed. Real files in `@TempDir` only; no network, no sleeps.
   - Each rejection test asserts `SecurityException` and that nothing was created, deleted, listed, read or modified outside the folder.
5. `AGENTS.md`: add a "SVY-21860" testing notes section after SVY-21865 (table of test classes, what is covered, notes: two step containment, lexical `normalize()` + `startsWith` first, then `toRealPath()` of the candidate or its deepest existing ancestor against the `toRealPath()` of the base folder; symlink tests skip via `Assumptions` when symlinks cannot be created (Windows without privilege), so run them on a machine/CI that can create symlinks; the TOCTOU residual; rename/delete judge a final symlink component on its real target; no network, `@TempDir` only).
6. Build/verify through the Eclipse MCP: `buildWorkspace`, `getCompilationErrors` (project `com.servoy.extensions`), `runJUnitTests` for `FilePluginUtilsTest`, `FileProviderWebClientTest`, and the other file plugin tests (`junitVersion: "6"`). Report how many symlink tests ran versus were skipped.

## 5. Acceptance criteria
- [ ] `checkParentFile` returns false for `new File(root, "../x")`, `new File(root, "a/../../x")`, a sibling with the same name prefix (`root2/x`), null; true for the folder itself, a direct child and a nested child. `a/../b` is allowed through `resolveInside` (it returns the normalized `b`); `checkParentFile` itself rejects any `File` that still contains a `..` component (3.2.1).
- [ ] `resolveInside` throws `SecurityException("Browsing on the server out of the defaultFolder is not allowed")` for every escaping or invalid (NUL) path and returns the file otherwise; the message never contains the path.
- [ ] Symlink: a symlinked sub-folder pointing outside is rejected for not-yet-existing and existing children and for the link itself; a symlink pointing to a location inside the folder is allowed; a dangling symlink pointing outside is rejected; a link chain ending outside is rejected; a base folder that is a symlink or a relative path still works; unresolvable base or any resolution `IOException` fails closed.
- [ ] `js_streamFilesToServer` rejects `/../escaped.pdf` (String) and an escaping remote JSFile target, and an upload through a symlinked sub-folder pointing outside; nothing is created outside. `uploadOutsideTheServerFolderIsRejected` is enabled and green; the SVY-21865 tests stay green.
- [ ] `RemoteFile.renameTo("/../x")` and a rename through an outside symlink throw `SecurityException` and neither delete an existing outside file nor move the source. A final-component symlink is judged on its real target (outside: rejected, inside: allowed).
- [ ] `JSFile.js_convertToRemote("/../x")` and `"/link/x"` (link pointing outside) throw and write nothing outside.
- [ ] `js_convertToRemoteJSFile`, `getRemoteFolderContents` and `js_streamFilesFromServer` reject escaping paths (lexical and through a symlink) with `SecurityException`; nothing listed or read outside.
- [ ] Legitimate paths (direct child, nested folders, `/a/../b` inside, symlink to inside) behave as before.
- [ ] Symlink tests skip (not fail) when symlinks cannot be created.
- [ ] The stale SVY-21860 comments are removed and the intent comments are kept; the TOCTOU residual is documented in the Javadoc.
- [ ] `AGENTS.md` has the SVY-21860 testing notes including the symlink notes.
- [ ] Zero compilation errors; all file plugin tests green.

## 6. Out of scope
- Closing the TOCTOU window between check and use (needs `O_NOFOLLOW`-style APIs); documented as a known residual in 3.5.
- Changing `filePathCheck` semantics.
- Changes in the shared Servoy core bundles.

## 7. Open questions
| Question | Owner | Status |
|----------|-------|--------|
| Symlink protection (canonical paths) as a follow-up case? | Product / human | resolved: in scope for SVY-21860 (spec gate feedback "fix that in this case also") |
| Final component symlink for `RemoteFile.renameTo`/`delete`: judge the link or its target? | Spec | resolved: judged on the real target, outside is rejected (3.3) |
| Exact catch blocks around the new calls in `getRemoteFolderContents` and `js_streamFilesFromServer` may swallow exceptions; the implementer must confirm the `SecurityException` reaches the script. | Implementer | open |
| Which `RemoteFile` methods besides `renameTo`/`delete` touch the disk with a path under `mainFolder`; the implementer lists them and applies the rule (3.3). | Implementer | open |
