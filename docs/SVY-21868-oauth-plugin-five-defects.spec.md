# Spec: SVY-21868 — OAuth plugin: FRAPPE provider unusable, responseMode('fragment') ignored for the redirect url, debug url runs the login flow, unclear errors

## 1. Goal

Fix five defects in the oauth plugin (`com.servoy.extensions.plugins.oauth`) that were found while writing the unit tests of SVY-21824, and change the five tests that pin the buggy behaviour (`current behaviour (bug)`) so they assert the corrected behaviour. Existing flows (code, implicit/token, PKCE, client credentials, custom apis) must keep working and the tests must stay network free.

## 2. Background

Source: Jira SVY-21868 (status In Progress, no comments, no attachments, links: Relates SVY-21824, Relates SVY-21872) and the triage report `docs/SVY-21868-triage.md` (verdict PROCEED, approach 1: fix all five as described). I re-read the code facts below in the sources.

Main files (all in `com.servoy.extensions/src/com/servoy/extensions/plugins/oauth/`):

| # | Defect | Code fact (verified) |
|---|--------|----------------------|
| 1 | `OAuthProviders.FRAPPE` cannot be built | `OAuthProvider.getApiInstance` (l.203-230) has explicit cases for `MICROSOFT_AD` and `OKTA` (`OktaApi.custom(domain)`); everything else goes to the default branch `Class.forName(provider).getDeclaredMethod("instance")`. scribejava `FrappeApi` only has `custom(domain)`. |
| 2 | `responseMode('fragment')` ignored for the redirect url | `OAuthServiceBuilder.responseMode` (l.251-263) only does `additionalParameters.put("response_mode", mode)`. The field `responseMode` (l.84) is read in `isFragmentResponse()` (l.452) and never assigned. |
| 3 | `getUsedAuthorizationURL(String)` runs the login flow | l.349-357 calls the private `build(DefaultApi20)` (l.398-439): refresh token handling, client credentials, "Please specify a callback" exception, `buildWithCallback` (global methods, wait task, showURL). The `CustomApiBuilder` overload (l.364-372) only does `builder.build(api.build())` wrapped in `new OAuthService(service, _state)`. |
| 4 | Raw reflection exceptions in `CustomApiBuilder` | `withAccessTokenExtractor` (l.124-137) and `withClientAuthentication` (l.147-160): `Class.forName` throws `ClassNotFoundException`, `getDeclaredMethod` throws `NoSuchMethodException` (never returns null, so `instance != null` is dead code). The plugin message is only reached when `instance()` exists but the class has the wrong type. |
| 5 | `OAuthLandingServlet.doGet` NPE | l.51 `req.getPathInfo().replaceFirst("/oauth", "")` before the `pathInfo != null` check at l.62 (dead check). |

Pinned tests (names as in the ticket):
- `OAuthProviderTest.everyProviderConstantCanBeCreated` (l.79-98, comment l.96) asserts FRAPPE is the only failing constant. Uses `getApiInstance(provider, "tenant", "domain.example")`.
- `OAuthProviderTest.responseModeFragmentDoesNotChangeTheRedirectUrl` (l.160-169, comment l.165).
- `OAuthServiceBuilderTest.theDebugAuthorizationUrlForAProviderRunsTheWholeLoginFlow` (l.193-204, comment l.196). The sibling `theDebugAuthorizationUrlForACustomApiHasNoSideEffects` (l.206-213) is the model.
- `CustomApiBuilderTest.unknownOrUnsuitableClassesThrowTheReflectionError` (l.115-123; comment says "current behaviour" without "(bug)").
- `OAuthLandingServletTest.aRequestWithoutPathInfoFails` (l.90-95, comment l.93), uses the helper `get(scheme, port, pathInfo, query)`.

No change in core bundles (`servoy_base`, `servoy_shared`) is needed.

## 3. Design

### 3.1 Defect 1: FRAPPE provider

In `OAuthProvider.getApiInstance` add, next to `OKTA`:

```java
case OAuthProviders.FRAPPE :
	if (domain == null || domain.trim().isEmpty())
		throw new Exception("The FRAPPE provider needs a domain, set it with serviceBuilder.domain(...)");
	return FrappeApi.instance(domain);
```

- Import `com.github.scribejava.apis.FrappeApi`.
- The domain comes from the existing `OAuthServiceBuilder.domain(...)` (`_domain`, passed as parameter by `build(String)` and `getUsedAuthorizationURL(String)`). Check the exact JS method name on the builder (l.~222) when implementing and use it in the message.
- Plain (unprefixed) message on purpose: it tells the script what to do. OKTA is left as is (out of scope, see 6).
- scribejava 8.3.3 has `FrappeApi.instance(String domain)` (not `custom` as the ticket and triage said); verified during implementation.

### 3.2 Defect 2: responseMode sets the field

In `OAuthServiceBuilder.responseMode(String mode)` after the validation add `this.responseMode = mode;` (keep the `additionalParameters.put("response_mode", mode)`). `isFragmentResponse()` already checks `"fragment".equalsIgnoreCase(responseMode)`, so the landing servlet url for `responseMode('fragment')` was always the intent (and the javadoc documents it); only the assignment was missing. `"query"` keeps the plain url.

Decision (reviewer, after discussion): this is a fix that makes the code do what the javadoc and `isFragmentResponse()` already describe. With `response_mode=fragment` and the plain redirect url the provider puts the code behind `#`, which the browser never sends to the server, so that combination could not deliver the code anyway. Still mention it in the release notes: apps that call `responseMode('fragment')` must register `https://<host>/servoy-service/oauth/solutions/<solution>/m/<deeplink>` at the provider.

Explicitly NOT changed: the precedence in `isFragmentResponse()`. A response type containing `token`/`id_token` still uses the landing servlet url, also with `responseMode('query')`. Making an explicit mode win over the response type was tried and rejected as a breaking change.

### 3.3 Defect 3: debug url without the login flow

Rewrite `getUsedAuthorizationURL(String api)` to mirror the `CustomApiBuilder` overload:

```java
String redirectURL = provider.getRedirectURL(getDeeplinkName(), isFragmentResponse());
builder.callback(redirectURL);
OAuth20Service service = builder.build(OAuthProvider.getApiInstance(api, _tenant, _domain));
return getAuthUrlBuilder(new OAuthService(service, _state)).build();
```

No refresh, no client credentials grant, no callback requirement, no global methods, no wait task, no `showURL`. The redirect url computation stays, so `redirect_uri`, `state`, scope etc. stay in the url. Consider extracting a small private helper shared by both overloads (optional, keep the diff small). Note: when the api is invalid, the `getApiInstance` exception is still thrown (javadoc `@throws Exception`).

### 3.4 Defect 4: clear errors in CustomApiBuilder

In `withAccessTokenExtractor` and `withClientAuthentication` wrap the reflection in try/catch and rethrow the plugin message, same pattern as `getApiInstance`:

```java
try
{
	Class< ? > clazz = Class.forName(accessTokenExtractor);
	if (TokenExtractor.class.isAssignableFrom(clazz))
	{
		Method instance = clazz.getDeclaredMethod("instance");
		tokenExtractor = (TokenExtractor<OAuth2AccessToken>)instance.invoke(null, (Object[])null);
		return this;
	}
}
catch (ReflectiveOperationException e) { /* fall through to the plugin message */ }
throw new Exception("'" + accessTokenExtractor + "' extractor was not found or is not a Token Extractor");
```

- Messages stay exactly the existing ones (`"... extractor was not found or is not a Token Extractor"`, `"... was not found or is not a client authentication type"`), so `CustomApiBuilderTest` lines 105-113 keep passing.
- Drop the dead `instance != null` check; check assignability before looking up `instance()`.
- `ReflectiveOperationException` covers ClassNotFound, NoSuchMethod, IllegalAccess and InvocationTargetException. Also catch `LinkageError` only if trivial; not required.

### 3.5 Defect 5: landing servlet without path info

In `OAuthLandingServlet.doGet` read `req.getPathInfo()` first. If null: `resp.sendError(HttpServletResponse.SC_NOT_FOUND)` and return, before anything else is read or written. **Decision: 404** (confirmed by the reviewer; there is no landing resource without a path, the exact code is not important). Then `String pathInfo = rawPathInfo.replaceFirst("/oauth", "")` and drop the dead `if (pathInfo != null)` check at l.62 (append directly). Keep the output, the `StringEscapeUtils.escapeEcmaScript` escaping and the rest unchanged. Do not echo any request value in the error.

### 3.6 Git history

- `3c18acbc SVY-21824 Unit tests for the oauth token flow and responses [ai]` is the latest commit on the oauth plugin and added the pinned tests (the ticket mentions `4d276b1`, not verified, probably a pre-rebase hash).
- `1431b058 SVY-16240 Add OKTA as oauth provider` added the OKTA case in `getApiInstance`; FRAPPE never got one (cause of defect 1).
- `37e30f09 SVY-20987 ... execute the callback immediately if the state does not match`: unrelated.
- The `responseMode` field is declared and read but never assigned in the oauth package; `git blame` was not run, so it is unknown when the assignment got lost.

## 4. Implementation plan

1. `OAuthProvider.getApiInstance`: add the FRAPPE case and the `FrappeApi` import (3.1).
2. `OAuthServiceBuilder.responseMode`: add `this.responseMode = mode;` (3.2). Do not change `isFragmentResponse()`.
3. `OAuthServiceBuilder.getUsedAuthorizationURL(String)`: build only the `OAuth20Service` (3.3). Update the javadoc if needed (still "DEBUGGING PURPOSES ONLY").
4. `CustomApiBuilder.withAccessTokenExtractor` / `withClientAuthentication`: try/catch + plugin message (3.4).
5. `OAuthLandingServlet.doGet`: null check first, 404, drop the dead check (3.5).
6. Update tests in `com.servoy.extensions/test/com/servoy/extensions/plugins/oauth/` (remove every `current behaviour (bug)` comment of the five):
   - `OAuthProviderTest.everyProviderConstantCanBeCreated`: assert `failing` is empty. Add `frappeNeedsADomain` (null and blank domain: exception with the new message, no `Could not create OAuth Service` prefix) and a test that FRAPPE with a domain returns a `FrappeApi` whose authorization url starts with the domain (e.g. check `getAuthorizationUrl`/`getAccessTokenEndpoint` contain `domain.example`; verify the real urls when writing).
   - `OAuthProviderTest.responseModeFragmentDoesNotChangeTheRedirectUrl`: rename to `responseModeFragmentGoesThroughTheLandingServlet`, expect `https://example.com/servoy-service/oauth/solutions/mysol/m/deeplink_svy_oauth`; add `responseModeQueryKeepsThePlainRedirectUrl` (and case insensitive `"Fragment"`).
   - `OAuthServiceBuilderTest.theDebugAuthorizationUrlForAProviderRunsTheWholeLoginFlow`: rename to `theDebugAuthorizationUrlForAProviderHasNoSideEffects`: no callback needed, returns a url starting with `https://github.com/login/oauth/authorize` containing `client_id`, `redirect_uri` and `state`; `verify(client.executor, never()).execute(any())`, `verify(client.access, never()).showURL(...)`. Add: url with `responseMode("fragment")` contains the `servoy-service/oauth` redirect uri and `response_mode=fragment`; with a refresh token / client credentials set it still does not call the token endpoint (FakeHttpClient has no requests) if cheap to assert.
   - `CustomApiBuilderTest.unknownOrUnsuitableClassesThrowTheReflectionError`: assert plain `Exception` messages equal the plugin messages for `no.such.Extractor`, `java.lang.String`, `no.such.Authentication` (both methods), and that `ClassNotFoundException`/`NoSuchMethodException` are not the thrown type.
   - `OAuthLandingServletTest.aRequestWithoutPathInfoFails`: rename to `aRequestWithoutPathInfoIsNotFound`; assert status 404 (via the existing response fake/mock), no NPE and no body written. Check how the test helper `get(...)` exposes the response and extend it minimally.
7. Verify: `tools["eclipse-ide"].getCompilationErrors` on `com.servoy.extensions`, then `runJUnitTests` (project `com.servoy.extensions`, `junitVersion: "6"`) for `OAuthProviderTest`, `OAuthServiceBuilderTest`, `OAuthServiceBuilderFlowTest`, `CustomApiBuilderTest`, `OAuthLandingServletTest`, `OAuthServiceTest`, `OAuthPluginTest` (one `className` per run).
8. Commit locally on `lts_2026`: `SVY-21868 Fix FRAPPE provider, responseMode redirect url, debug url, reflection errors and landing servlet NPE [ai]` with the `Co-Authored-By: opencode <noreply@opencode.ai>` trailer. Mention the redirect url change for `responseMode('fragment')` in the commit body.

## 5. Acceptance criteria

- [ ] `getApiInstance(OAuthProviders.FRAPPE, _, "domain.example")` returns a `FrappeApi` based on the domain; `everyProviderConstantCanBeCreated` has no failing constant.
- [ ] FRAPPE with a null or blank domain throws an exception with a clear message that mentions the domain (no raw `NoSuchMethodException` text).
- [ ] `serviceBuilder(id).responseMode("fragment")` (any case) makes `getUsedRedirectUrl` return `https://example.com/servoy-service/oauth/solutions/mysol/m/deeplink_svy_oauth`; `responseMode("query")` keeps `.../solutions/mysol/m/...`; an invalid mode still throws the existing message.
- [ ] `isFragmentResponse()` precedence unchanged: a `token`/`id_token` response type still uses the landing servlet url.
- [ ] `response_mode` is still sent as an authorization url parameter.
- [ ] `getUsedAuthorizationURL(String)` works without a callback, returns a url containing `client_id`, `redirect_uri` and `state`, does not start the executor/wait task, does not call `showURL`, does not create global methods and does not do a refresh or client credentials call.
- [ ] `getUsedAuthorizationURL(String)` with an invalid api still throws; `getUsedAuthorizationURL(CustomApiBuilder)` unchanged.
- [ ] `withAccessTokenExtractor` / `withClientAuthentication` with an unknown class or a class without `instance()` throw an `Exception` with the plugin message (not `ClassNotFoundException` / `NoSuchMethodException`); valid names still work.
- [ ] `OAuthLandingServlet.doGet` without path info answers 404, does not throw and writes no page; requests with path info behave as before (url build, escaping).
- [ ] No `current behaviour (bug)` comment is left for these five tests and each asserts the corrected behaviour.
- [ ] Existing oauth tests (flow, service, responses, plugin, apis) pass; no network access in the tests; zero compilation errors in `com.servoy.extensions`.
- [ ] The redirect url change for `responseMode('fragment')` is mentioned in the commit message and handed over for the release notes.

## 6. Out of scope

- Other oauth issues of SVY-21872 (refresh token, id token, response handling, revoke) and the other `current behaviour (bug)` comments in `OAuthServiceTest` / `OAuthResponsesTest`.
- Validating the OKTA domain (null domain) or other providers.
- Removing the FRAPPE constant (approach 2 was rejected).
- Changes to scribejava or core bundles; refactoring `build(DefaultApi20)`.
- Changing the JS API surface or docs besides javadoc touch-ups.

## 7. Open questions

| Question | Owner | Status |
|----------|-------|--------|
| Landing servlet without path info: 400 or 404? Decided 404 (see 3.5), pinned in the test. | Developer / reviewer | Closed |
| Exact JS method name for the domain on the builder (for the FRAPPE message) and the scribejava `FrappeApi.custom` signature in 8.3.3 | Developer | To confirm during implementation |
| Ticket names commit `4d276b1`, git has `3c18acbc` for the tests. Same change after a rebase? | Developer | Not verified, no impact on the fix |
| Release notes entry for the fragment redirect url change: who writes it? | Release notes owner | Open |
