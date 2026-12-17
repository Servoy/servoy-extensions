# Review summary — SVY-21865

**Risk: MODERATE.** The folder-keeping change in `streamFilesToServer` is intentional and release-noted, but it changes where files land for existing solutions, including on the `lts_2026` patch line. No code defect was found in the diff.

**Reviewed:** servoy-extensions `f7d200b9` (file plugin: `streamFilesToServer` keeps the remote target folder, `readFile(JSFile, size)` honours size). Also on `origin/release` and `origin/lts_2026`.

**Release-target check: MATCH.** `origin/release` (2026.12.0) and `origin/lts_2026` (2026.3.3) both contain the commit. Open point: Jira shows 2026.3.3 LTS as unreleased, but tag `2026.3.3` already contains the fix and `lts_2026` is bumped to 2026.3.4.

## Manual test plan

**Verifying the fix**
1. In a web or NG solution, `streamFilesToServer(upload, convertToRemoteJSFile('/sub/target.pdf'))` writes `<default upload folder>/sub/target.pdf`.
2. A 4 KB file via `convertToRemoteJSFile('/big.bin')`, then `readFile(f, 1024)`, returns 1024 bytes.
3. `readFile(f, 1024)` on an uploaded `JSFile` without a backing file returns 1024 bytes.

**Regression checks**
1. `readFile(f)` and `readFile(f, -1)` return everything; `readFile(f, 0)` returns an empty array; a larger `size` returns everything.
2. A remote target `/a/README` (no extension) gives `/a/README/<name>`.
3. A non-remote `JSFile` target still uses the name only.
4. The String form `'/sub/x.pdf'` is unchanged.
5. A remote target with `..` that leaves the default folder throws `SecurityException` and writes nothing outside.
6. A remote target through a symlink inside the default folder that points outside is rejected (closed by SVY-21860, `8d372057`; confirm on the branch you ship).

Automated: `FileProviderWebClientTest` and `FilePluginUtilsTest` (project `com.servoy.extensions`, JUnit 6). Not run during the review.

## Possible improvements / follow-ups
- `readFile(JSFile, 0)` now returns an empty array instead of everything (intended, pinned by tests). A solution that passed 0 as "unlimited" changes behaviour.
- A remote target without extension now nests a folder (`/a/README/<name>`). Product call, follows the String-form rule.
- The release note says the `readFile` fix covers the headless client. The new branch is keyed on `IAllWebClientPluginAccess`, which only the NG client plugin access extends in `servoy-client`. Correct the wording or check headless behaviour.
- Is the release note enough for the `lts_2026` patch line, or was a deliberate decision taken to include it there?
- Not verified: the body of `FilePluginUtils.resolveInside` (symlink conclusion rests on the `8d372057` commit message), headless `readFile` with `size`, customer solutions that rely on the old flattening.
