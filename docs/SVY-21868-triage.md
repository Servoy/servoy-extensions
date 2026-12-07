# Triage Report — SVY-21868
**Subject:** OAuth plugin: FRAPPE provider unusable, responseMode('fragment') ignored for the redirect url, debug url runs the login flow, unclear errors
**Verdict:** PROCEED

## Reported problem
Five defects found while writing the oauth unit tests for SVY-21824 (commit 3c18acbc on lts_2026). Each one is pinned by a test marked `current behaviour (bug)`:

1. `OAuthProviders.FRAPPE` cannot be built. `getApiInstance` calls a static `instance()` and `FrappeApi` only has `custom(domain)`.
2. `responseMode('fragment')` does not switch the redirect url to the `servoy-service/oauth/...` landing servlet.
3. `getUsedAuthorizationURL(String)` runs the whole login flow although it is documented as debugging only.
4. `CustomApiBuilder.withAccessTokenExtractor` and `withClientAuthentication` leak raw reflection exceptions.
5. `OAuthLandingServlet.doGet` throws a NullPointerException when there is no path info.

Linked: SVY-21824 (the unit test case) and SVY-21872 (other oauth issues: refresh token, id token, response and revoke). I did not check whether SVY-21872 overlaps these five. Its summary suggests it does not.

## Root-cause assessment
I confirmed all five in the code. The ticket's causes are correct. I did not run anything. I did not open the scribejava 8.3.3 sources for item 1, but the default branch of `getApiInstance` makes the failure clear.

1. `OAuthProvider.getApiInstance` (OAuthProvider.java:203-230) has explicit cases for MICROSOFT_AD and OKTA. Everything else goes through `Class.forName(...).getDeclaredMethod("instance")`. FRAPPE (OAuthProviders.java:54) falls into that default branch. A domain is already available through `OAuthServiceBuilder.domain()` (`_domain`, which is passed in as a parameter), so a `case FRAPPE: return FrappeApi.custom(domain);` is the natural fix. Without a domain it should fail with a clear message, as OKTA should.
2. `OAuthServiceBuilder.responseMode` (OAuthServiceBuilder.java:252-263) only does `additionalParameters.put("response_mode", mode)`. The field `responseMode` (line 84) is read in `isFragmentResponse()` (line 452) and is never assigned anywhere in the oauth package. So `getRedirectURL(..., false)` is always used for the fragment mode. The fix is `this.responseMode = mode;`.
3. `getUsedAuthorizationURL(String)` (lines 350-357) calls the private `build(DefaultApi20)`. That method does the refresh and client credentials handling, throws without a callback, generates the global deeplink methods and starts the wait task via `buildWithCallback`. The CustomApiBuilder overload (lines 365-372) does it correctly with `builder.build(api.build())` wrapped in `OAuthService`. Fix by mirroring that overload.
4. `CustomApiBuilder` lines 127-134 and 150-157: `getDeclaredMethod("instance")` throws NoSuchMethodException and never returns null. So the `instance != null` check is dead code, and the plugin's own message only appears when `instance()` exists but the class has the wrong type. The same applies to `Class.forName`. Fix by wrapping in try/catch and rethrowing the plugin message, as `getApiInstance` does.
5. `OAuthLandingServlet.java:51` calls `req.getPathInfo().replaceFirst(...)`. The later `pathInfo != null` check on line 62 is therefore dead.

## Ticket premise check
The premise is sound. All five are real defects in this repo's code. No core bundle change is needed.

Caveats for the fix:
- Item 2 is a behaviour change. Anyone who calls `responseMode('fragment')` today and has registered the plain `/solutions/...` redirect url at the provider will get a different redirect url after the fix. That matches the javadoc, which documents the `servoy-service/oauth/...` form. `getUsedRedirectUrl` shows the same wrong value today. The fix should be mentioned in the release notes.
- Item 1 offers a choice: support FRAPPE through `custom(domain)`, or remove the constant. Supporting it is cheaper and keeps the existing constant valid.
- Item 5: the response for a missing path should be decided. The ticket suggests 400 or 404. Pick one and pin it in the test.
- Item 3: keep the redirect url computation. The authorization url must still contain `redirect_uri`, `state` and so on, as in the CustomApiBuilder variant.

## Approaches considered
1. **Fix all five as described (recommended).** Each fix is small and local. Update the pinned tests to assert the corrected behaviour.
   - FRAPPE: add a case in `getApiInstance` using `domain`.
   - `responseMode`: set the field.
   - Debug url: build only an `OAuth20Service` for the provider api.
   - CustomApiBuilder: catch the reflection errors and throw the plugin message.
   - Servlet: null-check the path info first.
2. **Remove the FRAPPE constant instead of supporting it.** Smaller, but it breaks any script that references `OAuthProviders.FRAPPE`. The constant is only usable with the fix, so this is a fallback if Frappe support is not wanted.
3. **Fix only 2 to 5 and leave FRAPPE.** Not recommended, since the ticket asks for all five.
4. **No code change needed.** Not valid. All five are reproduced by existing tests and confirmed in the code.

## Recommendation
PROCEED with approach 1. Keep each fix to the one place the ticket names. Update these tests together with the fix:
- `OAuthProviderTest` lines 96 and 165
- `OAuthServiceBuilderTest` line 196
- `OAuthLandingServletTest` line 93
- `CustomApiBuilderTest` (the reflection errors test)

Keep the tests network free. Verify through Eclipse: `getCompilationErrors` and `runJUnitTests` on `com.servoy.extensions` with `junitVersion` "6". Mention the item 2 behaviour change in the commit or release notes.

## Git history findings
- 3c18acbc `SVY-21824 Unit tests for the oauth token flow and responses [ai]` is the latest commit touching the oauth plugin. The ticket names 4d276b1 for the tests. I did not check that hash. It may be a local hash from before a rebase or amend.
- 1431b058 `SVY-16240 Add OKTA as oauth provider` added the explicit OKTA case in `getApiInstance`. FRAPPE never got one, which explains item 1.
- 37e30f09 `SVY-20987 oauth problem - execute the callback immediately if the state does not match` also touched the oauth code. It is unrelated to these five.
- The `responseMode` field is declared and read but not assigned in the files searched (`rg responseMode\s*=` in the oauth package returned nothing). I did not run a blame on it, so I cannot say when the assignment was lost or whether it was ever there.
