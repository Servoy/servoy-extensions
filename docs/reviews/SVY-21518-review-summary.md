# Review Summary — SVY-21518: http plugin multipart POST loses part headers over HTTP/2

**Risk: MODERATE.** Every multipart upload of the http plugin now goes through a rewritten `MultiPartEntityProducer` state machine that is only tested with stub channels, not a real HTTP/2 channel.

**Reviewed scope:** `servoy-extensions`, `master` (also on `origin/release`): `07e684c9`, `6c88bd44`, `71dc4d25`.

## Manual test plan

**Verifying the fix**
1. Send a multipart POST with one text field and one file to Jira Cloud (issue attachment endpoint) with default settings (HTTP/2). Expect success and no `Required part 'file' is not present`.
2. Repeat with `forceHttp1 = true`. Expect the same result.
3. Upload a large file (tens of MB) over HTTP/2 to force back-pressure. Compare the server-side size and checksum with the original.

**Regression checks**
1. Send multipart POST, PUT and PATCH requests with several parts to an HTTP/1.1 server. Check that all parts arrive and Content-Length matches.
2. Send a part with and without a content type. Content-Type must only appear for file parts.
3. Send a multipart request with a file part that is redirected or needs an authentication retry. Check that the resent body is complete.
4. Kill the connection mid-file during a large upload. Check that no file handle stays open.

Automated: `MultiPartEntityProducerTest` and `HttpRequestsTest` (project `com.servoy.extensions`, JUnit 6).

## Possible improvements / follow-ups
- `releaseResources()` resets the counters but does not release or reset the inner part producers. They are only released in `endStream` on success, so a cancel, failure or retry may leave a file part open or the resend short. This is not worse than before the change.
- The inner `endStream` calls the inner producer's `releaseResources()` before the trailing CRLF is flushed. This is probably fine, but it is untested under back-pressure.
- CI: a failing unit test now makes the build FAILURE instead of UNSTABLE, because the removed `Test Extensions` stage ran with `-Dmaven.test.failure.ignore=true` and the `Build Extensions` stage does not. Confirm this is intended.
- CR/LF in part name, filename or content type is not neutralised. This is pre-existing and unchanged by this fix. Consider a separate case if end-user filenames are forwarded.
- Docs `SVY-21518-*.md`, `SVY-21803-*.spec.md` and `SVY-21895-*.spec.md` still mention the removed `com.servoy.extensions.test` module.
- No automated end-to-end test over a real HTTP/2 channel.

## Proof status
No proof tests were run.
