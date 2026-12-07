# Triage Report — SVY-21872
**Subject:** oauth plugin: refresh token, id token, response and revoke issues
**Verdict:** PROCEED

## Reported problem
Five defects found while writing the oauth unit tests for SVY-21824. Linked: SVY-21824 (tests) and SVY-21868 (other oauth defects, already triaged and specced; no overlap with these five). Fix version 2026.3.3 LTS.

1. `refreshToken()` without arguments can send a blank refresh token.
2. `getIdToken()` never returns the id_token of the token response.
3. `ResponseFactory.create` throws a NullPointerException for a successful response without Content-Type.
4. `setAccessToken(...)` leaks the scribejava `OAuth2AccessTokenErrorResponse` raw, while IO errors get a generic message.
5. `revokeToken(token)` keeps the revoked access token on the service.

## Root-cause assessment
I read the code in `OAuthService.java` and `ResponseFactory.java`. I did not run anything. Items 1 and 2 have a test marked `current behaviour (bug)` (OAuthServiceTest lines 268 and 415) and item 3 has one in OAuthResponsesTest line 65. My grep found no such marker for items 4 and 5, so I did not check how (or whether) those two are pinned.

1. Confirmed. `refreshToken()` (OAuthService.java:207-214) checks `accessToken.getRefreshToken()` OR the remembered `_refreshToken`, but then always calls `refreshToken(accessToken.getRefreshToken(), accessToken.getScope())`. After `refreshToken(rt, scope)` the server may return no new refresh token. Line 241 stores `rt` in `_refreshToken`, but the new access token has an empty one. The next `refreshToken()` passes the check and then fails with "the provided refresh token is blank". Fix: pass the same value `getRefreshToken()` returns (line 195).
2. Confirmed. `getIdToken()` (lines 538-545) calls `((OpenIdOAuth2AccessToken)accessToken).getOpenIdToken();` and discards the result. Fix: return it (or assign it to `idToken`). An explicit `setIdToken` value should keep winning (current precedence).
3. Confirmed. ResponseFactory.java:32-33 uses `content_type.contains(...)` without a null check. The failure branch (line 47) does not read the header, so only successful responses are affected. Fix: treat a null header as binary (the existing else branch) and pin it in the test.
4. Confirmed by reading. Both `setAccessToken` overloads (lines 135-174) catch only `IOException | InterruptedException | ExecutionException`. `OAuth2AccessTokenErrorResponse` is, from my knowledge of scribejava, a RuntimeException, so it escapes raw. I did not open the scribejava 8.3.3 sources; verify the hierarchy when implementing. `refreshToken(rt, scope)` already catches `Exception` and rethrows with the message (lines 246-250). `setToken` (line 517) catches `OAuthException` only.
5. Confirmed by reading. `revokeToken(token)` (lines 307-311) only clears `accessTokenExpire`; `accessToken` stays, so `getAccessToken()` still returns it. The parameter can also be a refresh token (OAuth revocation allows both), so do not clear blindly: clear `accessToken` only if the revoked token equals `accessToken.getAccessToken()`. What revoking a refresh token should do (clear `_refreshToken`) is a spec decision.

## Ticket premise check
The premise is sound: all five are in this repo's code, no core bundle change is needed. Caveats:
- Item 5 is a behaviour change: after `revokeToken`, `getAccessToken()` returns null and requests need a new token. That is the intended result. Mention it in the release notes.
- Item 4: the ticket does not say what the new error should be. Options: (a) the same generic message, which hides the `invalid_grant` detail from the script; (b) rethrow an Exception that includes the error code and description, with a log entry. I recommend (b), consistent with `refreshToken`. Never echo the authorization code.
- Item 2 turns a null into a value for OpenID providers. Test with a real `OpenIdOAuth2AccessToken`.

## Approaches considered
1. **Fix all five (recommended).** Small local changes in `OAuthService` and `ResponseFactory`. Flip the pinned tests to the corrected behaviour and add tests for items 4 and 5.
2. **Fix 1-3 and 5, leave 4 as is.** Item 4 is a design choice, but leaving it keeps raw scribejava exceptions in scripts and the handling inconsistent.
3. **Split item 5 into its own case** if the refresh token semantics turn out to be contentious.
4. **No code change needed.** Not valid: all five are real defects in the code read.

## Recommendation
PROCEED with approach 1. Update OAuthServiceTest (lines ~268, ~415 and the setAccessToken/revoke tests) and OAuthResponsesTest (~65). Keep tests network free (FakeHttpClient). Verify via Eclipse `getCompilationErrors` and `runJUnitTests` (project `com.servoy.extensions`, `junitVersion` "6"). The spec should decide: the null Content-Type fallback, the item 4 error message, and what revoking a refresh token does.

## Git history findings
- OAuthService.java: latest commits are f2db3cc5 (end-of-line normalization), d39cbb47 `SVY-20850 Sending email using Oauth -client credentials flow`, then doc-only commits. I did not run blame on the specific lines, so I cannot say which commit introduced each defect.
- ResponseFactory.java: c7d3fdd3 `SVY-10291 investigate if we can make the oauth plugin work with NG client` (original) and f2db3cc5 (EOL only). The missing null check dates from the original code.
- docs/SVY-21868-triage.md covers the five other oauth defects; no overlap. I did not check scribejava version bumps in pom.xml.
