# Review summary — SVY-21868: OAuth plugin, five fixes

**Risk: MODERATE.** The worst item is the intended change of the `responseMode("fragment")` redirect url. Existing code-flow solutions that registered the plain solution url at their provider will get `redirect_uri_mismatch` after the LTS patch until they register the new url. Everything else turns a crash or a wrong exception into a defined answer. The blast radius stays inside the oauth plugin. No API shape changes, and the security relevance is low.

**Scope reviewed:** servoy-extensions, uncommitted working tree on `lts_2026` (base `e59eab4b`).
- Production: `com.servoy.extensions/src/com/servoy/extensions/plugins/oauth/{CustomApiBuilder,OAuthLandingServlet,OAuthProvider,OAuthServiceBuilder}.java`
- Tests: the matching `*Test.java` classes
- Docs: `AGENTS.md`, `docs/SVY-21868-triage.md` and `docs/SVY-21868-oauth-plugin-five-defects.spec.md`

**Release target:** Fix Version `2026.3.3 LTS`, check INDETERMINATE. `origin/lts_2026` (servoy-client `ClientVersion` 2026.3.3 LTS) is the branch that ships this version, but the change is not committed yet. The check becomes MATCH once it is committed and pushed to `origin/lts_2026`. It then has to merge forward to `release` (2026.12.0) and `master` (2027.3.0). The oauth sources are identical on those branches, so no conflicts are expected.

## Manual test plan

Prerequisite: a properly built `plugins/oauth.jar` with these parts:
- the classes from `src/`
- `META-INF/services/com.servoy.j2db.plugins.IPlugin`
- the scribejava jars in `plugins/oauth/`

A jar without the services file leaves `plugins.oauth` undefined.

### Verifying the fix

1. **FRAPPE.**
   - With a domain: `serviceBuilder(id).secret(s).domain('https://<frappe-host>').callback(cb).build(plugins.oauth.OAuthProviders.FRAPPE)` redirects to `https://<frappe-host>/api/method/frappe.integrations.oauth2.authorize?...`. If an instance is available, finish the login and check that the callback receives a token.
   - Without `.domain(...)`: the script gets "The FRAPPE provider needs a domain, set it with serviceBuilder.domain(...)".
2. **responseMode, with response type `code`.**
   - `.responseMode('fragment')`: `plugins.oauth.getUsedRedirectUrl(builder)` and `getUsedAuthorizationURL(...)` show `redirect_uri=<server>/servoy-service/oauth/solutions/<sol>/m/<deeplink>` plus `response_mode=fragment`.
   - `'query'` / `'QUERY'`: the url stays `<server>/solutions/<sol>/m/<deeplink>`.
   - `'form_post'`: still gives the "not a valid response mode" error.
3. **Debug url.** `getUsedAuthorizationURL(<provider>)`:
   - Without a callback, it returns a url with `client_id`, `redirect_uri` and `state`.
   - With a callback, there is no redirect, the callback does not run, and no `globals` deeplink method or variable is created.
   - With `.refreshToken(...)` / `.withClientCredentials()`, no token request goes out.
4. **CustomApiBuilder.**
   - `withAccessTokenExtractor('does.not.Exist')` and `withAccessTokenExtractor('java.lang.String')` give "'...' extractor was not found or is not a Token Extractor". `withClientAuthentication` gives its own plugin message for the same inputs.
   - A valid extractor such as `com.github.scribejava.core.extractors.OAuth2AccessTokenJsonExtractor` still works.
5. **Landing servlet.** `GET <server>/servoy-service/oauth` with no path answers 404, with no page body and no NPE in the server log.

### Regression checks

1. A normal code flow (`build(provider)` with a callback) against one real provider: the login, the callback and the `state` check still work.
2. `responseType('token')` or `'id_token'` still uses the landing url, also together with `responseMode('query')`. That precedence is unchanged on purpose. The token reaches the deeplink.
3. In a browser, `<server>/servoy-service/oauth/solutions/<sol>/m/<deeplink>#code=...&state=...` forwards to `<server>/solutions/<sol>/m/<deeplink>?code=...&state=...`.
4. Refresh token and client credentials through `build(...)` behave as before.
5. A custom api (`customApi(...)` plus `build(customApi)`) works with and without the `with...` methods.
6. OKTA (domain) and MICROSOFT_AD (tenant) still build.
7. A real fragment-mode code flow against a provider that honours `response_mode=fragment`, for example the Microsoft identity platform: the code reaches the deeplink and the state check passes.

Automated: run `OAuthProviderTest`, `OAuthServiceBuilderTest`, `CustomApiBuilderTest` and `OAuthLandingServletTest` through `tools["eclipse-ide"].runJUnitTests` (project `com.servoy.extensions`, `junitVersion: "6"`). All four were green during the review, at 19, 28, 9 and 5 tests. After the commit, check the Jenkins `lts_2026` build.

## Possible improvements / follow-ups

- **Release note for 2026.3.3.** `responseMode("fragment")` now sends the `servoy-service/oauth/...` redirect url, so apps must register that url at their provider. The note should also say that FRAPPE needs `serviceBuilder.domain(...)`. The note has no owner yet.
- **The `CustomApiBuilder` catch is broad (Low).** `catch (ReflectiveOperationException e)` also catches `InvocationTargetException` and `IllegalAccessException`. A valid custom extractor whose `instance()` throws therefore reports "not found", with no cause. Possible fixes: catch only `ClassNotFoundException | NoSuchMethodException`, or chain `e` as the cause.
- **A real FRAPPE login was not tried.** Only the scribejava url construction is tested.
- **Javadoc wording.** The `responseMode` javadoc says the mode "will be ignored if the response type is token/id_token". That is true for the redirect url, but `response_mode` is still sent to the provider, so the wording could be sharper.
- **Out of scope here, tracked in SVY-21872.** `OAuthService.getIdToken()` drops the OpenID token of a code-flow token response.
