# Spec: SVY-21872 — OAuth plugin: refresh token, id token, response and revoke issues

## 1. Goal

Fix five defects in the oauth plugin (`com.servoy.extensions.plugins.oauth`) that were found while writing the unit tests of SVY-21824, and change the tests that pin the buggy behaviour so they assert the corrected behaviour:

1. `refreshToken()` without arguments can send a blank refresh token.
2. `getIdToken()` never returns the id_token of the token response.
3. `ResponseFactory.create` throws a `NullPointerException` for a successful response without `Content-Type`.
4. `setAccessToken(...)` leaks the scribejava `OAuth2AccessTokenErrorResponse` raw, while IO errors get a generic message.
5. `revokeToken(token)` keeps the revoked token on the service.

Existing flows (code, implicit, PKCE, client credentials, refresh with explicit arguments) must keep working and the tests must stay network free.

## 2. Background

Source: Jira SVY-21872 and the triage report `docs/SVY-21872-triage.md` (verdict PROCEED, approved approach 1: fix all five with small local changes in `OAuthService` and `ResponseFactory`). Related: SVY-21824 (tests), SVY-21868 (other oauth defects, no overlap). Fix version 2026.3.3 LTS. No core bundle change is needed.

Files (in `com.servoy.extensions/src/com/servoy/extensions/plugins/oauth/`), line numbers as read on branch `lts_2026`:

| # | Defect | Code fact (verified) |
|---|--------|----------------------|
| 1 | blank refresh token sent | `OAuthService.refreshToken()` (l.207-214) passes the check `accessToken.getRefreshToken()` OR `_refreshToken` non empty, then calls `refreshToken(accessToken.getRefreshToken(), accessToken.getScope())`. `getRefreshToken()` (l.195) already returns the right value (access token first, `_refreshToken` as fallback). After `refreshToken(rt, scope)` with a server answer without a new refresh token, `_refreshToken = rt` (l.241) but the new access token has an empty one, so the next `refreshToken()` fails with "the provided refresh token is blank". |
| 2 | id token lost | `getIdToken()` (l.538-545) calls `((OpenIdOAuth2AccessToken)accessToken).getOpenIdToken();` and discards the result. |
| 3 | NPE | `ResponseFactory.create` (l.32-33): `response.getHeader("Content-Type")` is null when the header is missing, then `content_type.contains("json")`. Only the successful branch reads the header. |
| 4 | raw error | `setAccessToken(String)` (l.135-150), `setAccessToken(String, String)` (l.159-174) and `setAccessToken(AccessTokenRequestParams)` (l.551-567) catch `IOException \| InterruptedException \| ExecutionException` only. `setAccessTokenClientCredentialsGrant()` (l.569-) has the same catch. `refreshToken(rt, scope)` already catches `Exception` and rethrows a message (l.246-250). |
| 5 | token kept | `revokeToken` (l.307-311) calls `service.revokeToken(token)` and only sets `accessTokenExpire = null`; `accessToken` and `_refreshToken` stay. |

Verified in the scribejava 8.3.3 sources jar (`~/.m2/.../scribejava-core-8.3.3-sources.jar`): `OAuth2AccessTokenErrorResponse extends OAuthResponseException`, and `OAuthException extends RuntimeException`. So it is unchecked, is not caught by the current multi-catch and reaches the script as is. Its getters are `getError()` (an `OAuth2Error` enum), `getErrorDescription()` and `getErrorUri()`. Its message is built by scribejava from the error response; it can contain the raw response body.

Pinned tests (`com.servoy.extensions/test/com/servoy/extensions/plugins/oauth/`):
- `OAuthServiceTest.refreshUsesTheRefreshTokenOfAnEarlierRefresh` (l.261-272, comment l.268): asserts the "blank" exception.
- `OAuthServiceTest` getIdToken test (l.~410-416, comment l.415): asserts `assertNull(service.getIdToken())`.
- `OAuthResponsesTest.aSuccessfulResponseWithoutContentTypeFails` (l.62-67, comment l.65): asserts `NullPointerException`.
- `OAuthServiceTest.anOAuthErrorResponseIsNotCaught` (l.150-159, comment l.156 "current behaviour", not marked "(bug)"): asserts the raw message contains `invalid_grant` or `bad code`.
- `OAuthServiceTest.revokeTokenCallsTheRevokeEndpoint` (l.286-301, comment l.299): asserts `getAccessToken()` is still `at-1`.

### Git history

`git blame` of every line to change (`refreshToken()` l.207-214, `revokeToken` l.307-311, `getIdToken` l.538-545, `ResponseFactory` l.30-34) shows only `f2db3cc5` (Johan Compagner, 2026-06-06, end-of-line normalization), which rewrote every line, so it says nothing about the origin. The triage found `c7d3fdd3 SVY-10291` as the original `ResponseFactory` and `d39cbb47 SVY-20850` as the last functional change in `OAuthService`. The defects date from that original code; no recent regression.

## 3. Design

### 3.1 Defect 1: refreshToken() sends the blank token

In `refreshToken()` compute the token once and use it for check and call:

```java
String refresh = getRefreshToken();   // access token first, remembered one as fallback
if (Utils.stringIsEmpty(refresh))
	throw new Exception("Could not refresh the access token, the access token does not contain a refresh token.");
return refreshToken(refresh, accessToken.getScope());
```

- `getRefreshToken()` already throws the "access token was not set" exception for `accessToken == null`; keep the explicit null check message and order so the existing messages do not change.
- The scope stays `accessToken.getScope()` (null falls back to the service default scope in `refreshToken(rt, scope)`).
- After the fix repeated `refreshToken()` calls keep working when the server never sends a new refresh token.

### 3.2 Defect 2: getIdToken returns the OpenID token

```java
if (idToken == null && accessToken instanceof OpenIdOAuth2AccessToken)
	idToken = ((OpenIdOAuth2AccessToken)accessToken).getOpenIdToken();
return idToken;
```

- Assign the value to `idToken` (the minimal fix of the dropped assignment, decided in spec review), then return it.
- Known trade-off: the value is cached. A later `setAccessToken`/`refreshToken` that replaces the access token keeps serving the first id token, because `idToken` is no longer null. Accepted; not changed here.
- An explicit `setIdToken(...)` keeps winning (current precedence, non null `idToken` is returned first).
- For a plain `OAuth2AccessToken` the result stays null. This turns null into a value for OpenID providers (release note, positive).

### 3.3 Defect 3: null Content-Type

In `ResponseFactory.create` treat a null header as unknown content, i.e. binary (the existing `else` branch):

```java
String content_type = response.getHeader("Content-Type");
if (content_type != null && content_type.contains("json")) ...
else if (content_type != null && (content_type.contains("text") || content_type.contains("xml"))) ...
else return new OAuthResponseBinary(response);
```

Decision (open question a): binary, because without a Content-Type nothing says the body is text or JSON, binary exposes the raw bytes (`getAsBytes`-style API of `OAuthResponseBinary`) without parsing errors, and the failure branch (`OAuthResponseText`) is not touched. Alternative considered: text. Rejected: a body that is not text would be decoded wrongly.

### 3.4 Defect 4: error of setAccessToken

Add a catch for `OAuth2AccessTokenErrorResponse` in all four `setAccessToken*` methods (the three overloads and `setAccessTokenClientCredentialsGrant`, which has the same defect; a small private helper avoids copying):

```java
catch (OAuth2AccessTokenErrorResponse e)
{
	String error = e.getError() != null ? e.getError().getErrorString() : "unknown";
	log.error("Could not set the access token, the server answered: " + error + " " + e.getErrorDescription(), e);
	throw new Exception("Could not set the access token: " + error +
		(Utils.stringIsEmpty(e.getErrorDescription()) ? "" : " - " + e.getErrorDescription()));
}
```

- Decision (open question b): an `Exception` (as `refreshToken` already does, and `setAccessToken` declares `throws Exception`) whose message carries the OAuth error code and description (for example `Could not set the access token: invalid_grant - bad code`), plus a log entry. This is the information a script needs to react; the generic message is kept for IO errors.
- Never put the authorization code, the client secret or the raw response body in the message or in the log text. Only the error code and description of the server are used. The exception passed to `log.error` is the scribejava one, whose own message is built by scribejava from the response; if the review of its source shows it echoes request data, pass only the composed string and no throwable.
- `OAuth2Error.getErrorString()` is used for the code; check the exact accessor name when implementing.
- Catch order: the new catch is a RuntimeException type, so it does not clash with the existing multi-catch.
- `setToken` (implicit grant, l.516-526) catches `OAuthException` and only logs; unchanged.
- `getAccessToken()` stays null after a failed exchange (the field is only assigned on success).

### 3.5 Defect 5: revokeToken

```java
public void revokeToken(String token) throws Exception
{
	service.revokeToken(token);
	if (accessToken != null && token != null && token.equals(accessToken.getAccessToken()))
	{
		accessToken = null;
		accessTokenExpire = null;
	}
	if (token != null && token.equals(_refreshToken))   // also the refresh token of the access token, see below
		_refreshToken = null;
}
```

Decision (open question c):
- Revoking the access token clears `accessToken` and `accessTokenExpire`, so `getAccessToken()` returns null and requests need a new token. The remembered `_refreshToken` is kept (the refresh token is still valid for most providers, a refresh can issue a new access token).
- Revoking a token equal to the remembered `_refreshToken` or to `accessToken.getRefreshToken()` clears `_refreshToken`. `accessToken` is cleared only when the revoked token equals the access token string (a refresh token revoke does not invalidate the current access token on the service side per RFC 7009; providers may do so, but the plugin does not guess). When the revoked token equals the refresh token held inside `accessToken`, the holder object cannot be edited, so `getRefreshToken()` must not return it any more: keep a `revokedRefreshToken` check or, simpler, drop `accessToken` too only if it has no access token use. Chosen simple rule: refresh token revoke clears `_refreshToken` and, when it equals `accessToken.getRefreshToken()`, replaces `accessToken` by a copy without refresh token (`new OAuth2AccessToken(access, tokenType, expiresIn, null, scope, raw)`), so `getRefreshToken()` returns null afterwards.
- A token that matches neither (an unknown string) changes no state besides the existing `accessTokenExpire` behaviour: `accessTokenExpire = null` is only reset when the access token itself is revoked (previously it was always reset; this is the minimal correction, mention it in the tests).
- `service.revokeToken` throwing leaves the state untouched (the clearing happens after the call).
- Behaviour change: after `revokeToken(accessToken)` `getAccessToken()` returns null instead of the revoked token. Mention it in the release notes.

## 4. Implementation plan

1. `ResponseFactory.java`: null safe Content-Type (3.3).
2. `OAuthService.java`:
   1. `refreshToken()` (3.1).
   2. `getIdToken()` (3.2).
   3. `setAccessToken` x3 and `setAccessTokenClientCredentialsGrant`: catch `OAuth2AccessTokenErrorResponse` (3.4), import `com.github.scribejava.core.model.OAuth2AccessTokenErrorResponse`.
   4. `revokeToken` (3.5).
3. Tests (JUnit 6, network free, `FakeHttpClient`, no sleeps):
   - `OAuthResponsesTest`: replace `aSuccessfulResponseWithoutContentTypeFails` by `aSuccessfulResponseWithoutContentTypeIsBinary` (class `OAuthResponseBinary`, code 200, body bytes); keep the failure test with null content type (text).
   - `OAuthServiceTest.refreshUsesTheRefreshTokenOfAnEarlierRefresh`: flip, the second `refreshToken()` sends `rt-kept` (`http.last().body()` contains `refresh_token=rt-kept`) and returns the new access token; add a second consecutive `refreshToken()` to prove it keeps working.
   - `OAuthServiceTest` getIdToken test (~l.415): use a real `OpenIdOAuth2AccessToken` (token response JSON with `id_token`), assert `getIdToken()` returns it; explicit `setIdToken("x")` wins; plain token gives null; second call returns the same value (cached in `idToken`).
   - `OAuthServiceTest.anOAuthErrorResponseIsNotCaught` → rename `anOAuthErrorResponseIsReportedWithCodeAndDescription`: for all three `setAccessToken` overloads and the client credentials grant assert the message equals `Could not set the access token: invalid_grant - bad code`, that it does not contain the authorization code used in the call, and that `getAccessToken()` is null. Add a case with an error response without description.
   - `OAuthServiceTest.revokeTokenCallsTheRevokeEndpoint`: flip the last assertion to `assertNull(service.getAccessToken())`. Add tests: revoking the refresh token clears `_refreshToken`/`getRefreshToken()` and keeps the access token; revoking an unknown token keeps both; a failing revoke endpoint (`http.respond(400,...)`/IO failure) keeps the state.
4. Compile and run: `getCompilationErrors` and `runJUnitTests` (`com.servoy.extensions`, `junitVersion: "6"`) for `OAuthServiceTest`, `OAuthResponsesTest` and the other oauth tests.
5. Add a short section for SVY-21872 to `AGENTS.md` (as for SVY-21868) once the tests exist.

## 5. Acceptance criteria

- [ ] `refreshToken()` after `refreshToken(rt, scope)` with a response without refresh token sends `rt` (no "blank" exception), repeatedly.
- [ ] `refreshToken()` with neither access token refresh token nor remembered one still throws "...does not contain a refresh token."; without access token still "...was not set on the service."
- [ ] `getIdToken()` returns the id_token of a real `OpenIdOAuth2AccessToken`; `setIdToken` value wins; null for a plain token; the value is cached in `idToken` (a replaced access token does not reset it, accepted).
- [ ] `ResponseFactory.create` for a successful response without `Content-Type` returns an `OAuthResponseBinary` and does not throw; json/text/xml/binary and failure routing unchanged.
- [ ] A scribejava error response in any `setAccessToken` overload and in `setAccessTokenClientCredentialsGrant` gives an `Exception` (not the scribejava type) with the error code and description; the message and the log never contain the authorization code; `getAccessToken()` stays null.
- [ ] IO errors still give "Could not set the access token. See the log for more details".
- [ ] `revokeToken(accessTokenString)` makes `getAccessToken()` null and `getAccessExpiresIn()` throw.
- [ ] `revokeToken(refreshTokenString)` clears the remembered refresh token (`getRefreshToken()` null afterwards) and keeps the access token.
- [ ] `revokeToken` of an unknown token, or a failing revoke call, changes no state.
- [ ] The five pinned tests are flipped, no `current behaviour (bug)` comment remains for these items, new tests for items 4 and 5 exist.
- [ ] No compilation errors; all oauth tests pass; no network access, no sleeps.

## 6. Out of scope

- The defects of SVY-21868 (FRAPPE, responseMode, debug url, reflection errors, landing servlet).
- `setToken` (implicit grant) error handling; `OAuthService.execute` request error handling.
- Changing the scribejava version or core bundles.
- Revoking at the provider both tokens at once; automatic refresh on expiry.
- Release notes text itself (only the behaviour changes are flagged below).

Release notes: item 5 is a behaviour change (`getAccessToken()` is null after revoking the access token and a new token is needed); item 4 changes the exception message of `setAccessToken` for provider errors; item 2 returns a value for OpenID providers where it was null.

## 7. Open questions

| Question | Owner | Status |
|----------|-------|--------|
| (a) Content-Type missing on a successful response: binary or text? | Spec | Decided: binary (3.3) |
| (b) Error raised by `setAccessToken` for `OAuth2AccessTokenErrorResponse` | Spec | Decided: `Exception` with error code and description plus log entry, never the code (3.4) |
| (c) What does revoking a refresh token do? | Spec | Decided: clear `_refreshToken` (and the refresh token of the current access token), keep the access token; the access token is cleared only if the revoked token equals it (3.5) |
| Does the scribejava error message echo request data (so the throwable must not be logged)? | Developer | Open, check while implementing |
| Is extending the fix to `setAccessTokenClientCredentialsGrant` accepted (same defect, not named in the ticket)? | Reviewer | Open, included by default |
