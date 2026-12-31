# Spec: SVY-22031 ÔÇö Extensions: review REST web service CORS, PDF forms servlet action ids and AMQP hostname verification default

## 1. Goal
Close or harden five spots found by a code audit, on master. Items 1 and 3 change behaviour on master (release notes below). Item 2 only adds an optional check. Item 4 adds a log warning. Item 5 removes the dead `servoy.ks` deserialization. Backport to lts_2026/2025/2024 follows later, separately.

Basis: `docs/SVY-22031-triage.md` (authoritative, not repeated) and the human review of the first spec version (decisions recorded in section 2).

## 2. Background
Findings are in the triage report. Facts and decisions relevant for the design, checked on master:

### 2.1 Item 1: REST CORS
`RestWSServlet.service` (about line 216) sets `Access-Control-Allow-Origin` to the `Origin` header (`*` if absent), `Access-Control-Allow-Credentials: true`, and echoes `Access-Control-Request-Headers`. Authentication is only the `Authorization: Basic` header. Plugin settings are named `rest_ws_*` (`RestWSPlugin`) and documented in `getRequiredPropertyNames()`. The setting introduced here is new, so there is no existing default to change: its default value is `*`. Decision: this is a behaviour change on master, with a release note.

### 2.2 Item 2: PDF action_id
`PDFServlet` reads `action_id` (GET `pdf_form`, POST `pdf_process_data`). `closed = 1` is only written after a first successful submit. The `pdf_actions` table is created by the solution. This repo has no DDL for it, so the plugin never alters the table. Consequences for the design:
- An optional token column can only be enforced, not created, by the plugin. The solution must create the token together with the row and put it in the link it hands out. Without that, nothing changes.
- Existing rows keep a null token and behave as today. There is no backfill or migration script: links already in circulation carry no token and would break, and open actions are short-lived.
- A stateless HMAC token derived from the id would not help: the first GET would hand it to whoever guesses the id. A real secret has to be created by the solution.

### 2.3 Item 3: overrideTemplateLocation
`overrideTemplateLocation` (GET `pdf_form`, about line 201) is the url the PDF viewer opens the template from (FDF `SetFile`, XDP `<pdf href>`), not a storage location. The server does not fetch it. Nothing in master servoy-client, servoy-eclipse or servoy-plugins sends it, so the caller is a solution or an external link. Assumption (human decision): the parameter IS used. Decision: a foreign override target is off by default on master and only active when the new setting `pdf_forms_plugin_allowed_template_locations` lists its prefix. This is an intentional breaking change for solutions or links that pass a foreign template url. The generated url is `base + sub + "/pdf_forms/pdf_template/" + filename + "?template_id=" + id + "&rnd=" + n`. The generic location setting is `pdf_forms_plugin_template_location` (`genericTemplateLocation`).

### 2.4 Item 4: AMQP hostname verification
`DataNotifyBroadCaster.initialize` calls `enableHostnameVerification()` only when `amqpbroadcaster.hostnameverification=true` (keystore branch and `tlsprotocols`-only branch). Documented, default false, stays false. A warning exists only for the no-keystore branch.

### 2.5 Item 5: servoy.ks
`AllowedCertTrustStrategy.getCertificatesHolder()` deserializes `<user.home>/<J2DBGlobals.CLIENT_LOCAL_DIR>servoy.ks` without a filter (CWE-502). New facts: the writer lived in this repo on lts_2024 only (`CertificateDialog` plus a write method in `AllowedCertTrustStrategy`, smart client only, commit f8dc5cd2, SVY-3871, 2013). On master the smart client code was removed (c27915a7, SVY-21330, 2026-11-25), so nothing writes `servoy.ks` any more. No other repo (servoy-client master or lts_2024) references it, and the server docs only describe the Java `cacerts` route. So the file is dead input on master and the right fix is to stop reading it, not to filter it.

Current usage on master (grep): `CertificatesHolder` is used only by `AllowedCertTrustStrategy`. `AllowedCertTrustStrategy` is used only by `HttpClient.createAllowedCertSSLContext()` (called when `config == null`) and by tests. `createAllowedCertSSLContext()` is `SSLContexts.custom().loadTrustMaterial(new AllowedCertTrustStrategy()).build()`. With only a `TrustStrategy`, the context uses the default JVM trust store, and the strategy is only asked when the default validation fails. With an empty holder (no file) the strategy returns false for every chain, so today's behaviour without `servoy.ks` is exactly the default JVM trust.

## 3. Design

### 3.1 Item 1: REST CORS allowed origins
New setting `rest_ws_allowed_origins` in `RestWSPlugin`: comma separated list of origins, trimmed, empty entries ignored, compared case-insensitively and exactly (scheme, host, port; no wildcard other than the single entry `*`). Documented in `getRequiredPropertyNames()`. Default when unset or empty: `*`.

Response headers per request, decided by a package-private pure method (for example `static String[] resolveCors(String origin, Set<String> allowed)` or a small result type):
- Origin matches an explicit entry: `Access-Control-Allow-Origin: <origin as sent>`, `Access-Control-Allow-Credentials: true`, `Vary: Origin`.
- No explicit match and `*` is in the list (also the default): `Access-Control-Allow-Origin: *`, NO `Access-Control-Allow-Credentials` header, NO `Vary` header.
- No explicit match and no `*` in the list: no `Access-Control-Allow-*` headers at all. The request is still served (CORS is a browser rule, not authorization).
- A request WITHOUT an `Origin` header (non-browser client, same-origin request): no `Access-Control-*` headers at all, whatever the setting is (human decision; a change from today, where `*` was sent).
- `Access-Control-Allow-Headers` keeps echoing `Access-Control-Request-Headers`, so a preflight that asks for `Authorization` is answered with `Authorization` allowed. `Access-Control-Allow-Methods`, `Access-Control-Max-Age` and `Access-Control-Expose-Headers` are set as today, whenever an `Access-Control-Allow-Origin` header is sent. When no origin is allowed, or the request has no `Origin`, none of the `Access-Control-*` headers is sent.
- The plugin reads the setting once (accessor on `RestWSPlugin`); the servlet does not read settings per request.

Behaviour change on master: credentialed cross-origin requests that depend on cookies or on credentials cached by the browser now fail unless the origin is listed. Explicitly set `Authorization` headers keep working with `*`.

Release note text: "REST web service plugin: cross-origin responses no longer combine the echoed request origin with `Access-Control-Allow-Credentials: true`. The new setting `rest_ws_allowed_origins` (comma separated origins, default `*`) controls this. With the default, the response is `Access-Control-Allow-Origin: *` without credentials: browser clients that send an explicit `Authorization` header keep working, but cross-origin requests that rely on cookies or on credentials cached by the browser stop working. Requests without an `Origin` header (non-browser clients) no longer get any `Access-Control-*` header. List the origins of such clients in `rest_ws_allowed_origins` (for example `https://app.example.com`) to get the previous behaviour for them."

### 3.2 Item 2: PDF action_id hardening (no schema change by the plugin)
- Parse `action_id` strictly: a positive int, otherwise the request is handled like today's invalid id, with no database access (GET and POST, including the FDF field `servoy_action_id`).
- Replace the concatenated id in the `pdf_actions` and related selects by `PreparedStatement` parameters (defence in depth; it is an `int` today). Results for valid ids stay identical.
- Optional token: when `pdf_actions` has a column `action_token` AND the row's value is not null, the request must carry the same value (GET parameter `action_token`; POST parameter or FDF field `servoy_action_token`). A missing or wrong token gets the same "Security violation" page as a closed action, and nothing says which check failed. The comparison is constant time (`MessageDigest.isEqual` on the UTF-8 bytes). Without the column, or with a null value in the row, behaviour is unchanged.
- The column check is done once (`DatabaseMetaData`, cached per servlet instance, retried never until restart) and logged once with `Debug.log`. The generated form/FDF carries the token back (hidden field `servoy_action_token`) only when the row has one, so the submit of a tokened action works.
- `closed` handling is not changed. The plugin never creates, alters or fills the column; the solution must create the token with the row and put it in its link. Documented in the release note.
- Whether VIEW (non-EDIT) actions are closed anywhere is open (section 7); this spec does not change that.

Release note text: "PDF forms plugin: if the `pdf_actions` table has an `action_token` column, an action whose row has a non-null token is only served and accepted when the request carries that token (parameter `action_token`). The plugin does not create the column or the tokens: the solution must create the token with the action row and add it to the link. Actions without a token behave as before."

### 3.3 Item 3: overrideTemplateLocation, foreign targets only when listed
In the GET `pdf_form` branch the `overrideTemplateLocation` value is accepted only if one of these holds (checked in this order, all on the value as a url string):
1. it equals the generated template url, ignoring the `rnd` parameter;
2. it starts with `genericTemplateLocation`, when that setting is set;
3. it starts with the server's own base url + `"/pdf_forms/"` (same `base`/`sub` as used for the generated url);
4. it starts with an entry of the new setting `pdf_forms_plugin_allowed_template_locations` (comma separated url prefixes, trimmed, empty entries ignored).

Design choice: targets 1 to 3 are the server's own and stay accepted whether or not the setting is set, because they cannot lead to a foreign site. Target 4 is the only way to allow a foreign url. With the setting unset or empty, any other value is refused (a foreign override is off by default). With the setting set, an override outside 1 to 3 is accepted only when it starts with a listed prefix. Whether even the own-server targets should require the setting is an open question (section 7), default answer: no.

Prefix matching is on a path boundary: the value equals the prefix, or continues with `/`, `?`, `#` (or the prefix itself ends with `/`), so `https://a.com` does not match `https://a.com.evil.net` or `https://a.com@evil.net`. Scheme and host are compared case-insensitively. `file:`, `javascript:` and relative values never match unless a prefix explicitly lists them (an entry that is not an absolute url is ignored with a `Debug.warn` at startup, except an explicit `file:` entry). A value containing control characters or whitespace is refused.

A value that is not allowed is REFUSED: HTTP 400 with a short page "template location not allowed, contact the administrator" (the value is not echoed, content type `text/html`, fixed text). A `Debug.warn` names the setting `pdf_forms_plugin_allowed_template_locations` and logs the value bounded to 200 characters, so the administrator knows what to add. No other state is touched (the action is not closed).

There is no on/off switch: the old flag `pdf_forms_plugin_validate_template_location` is dropped. The allow list is the control.

The setting `pdf_forms_plugin_allowed_template_locations` is documented with this text (adapt wording): "Comma separated list of url prefixes that the request parameter overrideTemplateLocation may point to, for example https://templates.example.com/pdf. Empty (default): only this server's own template urls and pdf_forms_plugin_template_location are accepted, any other value is refused with HTTP 400. Prefixes are matched on a path boundary." It is documented (together with the existing `pdf_forms_plugin_template_location` description) where the `pdf_forms_plugin_*` settings are described (check `PDFPlugin`'s `getRequiredPropertyNames()`; add the description there, or in the place the other pdf_forms settings are described if there is none). The decision is a package-private pure method (for example `static boolean isTemplateLocationAllowed(String override, String generatedWithoutRnd, String generic, String ownBase, List<String> allowedPrefixes)`).

Release note text: "PDF forms plugin: the request parameter `overrideTemplateLocation` is off for foreign urls unless they are listed. It is accepted when it points to the generated template url, to `pdf_forms_plugin_template_location` or to this server's `/pdf_forms/` url, or when it starts with a prefix listed in the new setting `pdf_forms_plugin_allowed_template_locations` (comma separated url prefixes, empty by default). Any other value is refused with HTTP 400, and the server log has a warning that names the setting and the value. Solutions or links that pass another template url must add its prefix to `pdf_forms_plugin_allowed_template_locations`."

### 3.4 Item 4: AMQP hostname verification (warning only)
- After the TLS setup in `DataNotifyBroadCaster.initialize`, when TLS is configured (a keystore context was installed, or `tlsprotocols` without keystore) and `amqpbroadcaster.hostnameverification` is not `true`, log one `Debug.warn` that names the setting and says that the server certificate host name is not verified. In the no-keystore case the text also says that the certificate chain is not validated either (RabbitMQ `useSslProtocol(String)` trusts everything), so hostname verification alone does not make it safe.
- Extend the description of `amqpbroadcaster.hostnameverification` in `getRequiredPropertyNames()`: default false, recommended true with TLS, and why the default stays.
- Default stays `false`. No change to the connection.
- Decision in a small package-private seam (for example `static boolean shouldWarnAboutHostnameVerification(boolean tlsEnabled, boolean verificationEnabled)` and a package-private method that emits the warning), so it is testable without a broker. No warning when TLS is off.

### 3.5 Item 5: stop reading servoy.ks (remove, do not filter)
Nothing writes `servoy.ks` on master, so the read is removed and the CWE-502 sink is gone. Decision: delete the two classes and make the default path use the default SSL context.
- Delete `AllowedCertTrustStrategy` and `CertificatesHolder` (both only serve the removed file; `CertificatesHolder` is `Serializable` and only used by the strategy).
- In `HttpClient`, replace `createAllowedCertSSLContext()` by a small package-private `createDefaultSSLContext()` returning `SSLContexts.createDefault()` (the default JVM trust, which is what the old context did for every chain not in the holder; with no `servoy.ks` the holder was always empty). The `config == null` branch calls it. `useSystemProperties()` in `createTlsFactory` and everything else stays untouched, so the TLS behaviour of the default path is identical to today's behaviour without a `servoy.ks`.
- A user who still has an old `servoy.ks` in the home directory loses the extra trusted certificates it listed (only reachable for the removed smart client on master). Mentioned in the release note; the supported route is the Java `cacerts` store.
- Remove the now unused imports and check that no other class references the two classes (grep showed none).

Release note text: "HTTP plugin: the per-user certificate file `servoy.ks` (written by the removed smart client certificate dialog) is no longer read. Servers and clients trust the certificates of the default Java trust store; to trust an additional certificate, import it in the Java `cacerts` store, or use the plugin's certificate configuration."

### 3.6 Logging and secrets
All new messages go through `Debug`. Never log tokens, certificate content, or unbounded request values (value logging is bounded to 200 characters).

### 3.7 Scope
Master only. Backport to lts_2026/2025/2024 follows later, separately.

## 4. Implementation plan
Order: small and safe first. Each step must compile on its own (`getCompilationErrors` clean on `com.servoy.extensions`).

1. Item 5: delete `AllowedCertTrustStrategy.java` and `CertificatesHolder.java` (through `eclipse-coder`, `gitRemove` for the staged deletion); `HttpClient`: replace `createAllowedCertSSLContext()` by `createDefaultSSLContext()` and update the `config == null` call and imports. Tests: in `HttpPluginTest` (lines ~178-215) remove `certificatesHolderMatchesWholeChains`, `certificatesHolderComparesEachCertificate` and `trustStrategyRemembersTheLastChain` (and the `certificate()` helper and imports if nothing else uses them); in `HttpClientTest.trustAllAndAllowedCertContextsAreCreated` (line ~186) call `createDefaultSSLContext()` and rename the test accordingly. Add `HttpClientTest` tests: the default path builds the client with the default SSL context, and a `servoy.ks` file is ignored (see 5).
2. Item 4: `DataNotifyBroadCaster`: warning seam and call in both TLS branches; extend the description in `getRequiredPropertyNames()`. Test `DataNotifyBroadCasterHostnameVerificationTest` (package `plugins.broadcaster`, broker-free, existing fakes).
3. Item 3: `PDFServlet`: `isTemplateLocationAllowed` seam, read `pdf_forms_plugin_allowed_template_locations` in `init` next to `TEMPLATE_LOCATION_PROPERTY`, refusal with HTTP 400 page and warning, document the setting. Tests: new `PDFServletTemplateLocationTest` (pure method, all accepted/refused cases) and `PDFServletTest` (extended) for the servlet 400 path.
4. Item 1: `RestWSPlugin`: read and parse `rest_ws_allowed_origins` (default `*`), accessor, description; `RestWSServlet.service`: `resolveCors` and conditional headers. Tests: new `RestWSServletCorsTest` (pure method plus servlet-level header assertions using the `RestWSServletTest` setup).
5. Item 2: `PDFServlet`: strict `action_id`, prepared statements, optional `action_token` check with the cached column check and token in the generated form. Tests with Mockito mocks for `Connection`/`PreparedStatement`/`ResultSet`/`DatabaseMetaData` as `PDFServletTest` already does.
6. Add an SVY-22031 section to AGENTS.md (test classes and notes, as for earlier cases) and put the four release note texts of section 3 where the repo collects them (the Jira case release note field).
7. Run `runJUnitTests` (project `com.servoy.extensions`, `junitVersion: "6"`) for the new and touched classes and the full test packages of broadcaster, http, rest_ws, pdf_forms.

## 5. Acceptance criteria
Item 1
- [ ] Default (setting unset), request WITH `Origin`: response has `Access-Control-Allow-Origin: *`, NO `Access-Control-Allow-Credentials` header and NO `Vary` header. Regression test.
- [ ] Default (and any setting), request WITHOUT `Origin`: no `Access-Control-*` header at all. Regression test.
- [ ] Default, preflight with `Origin` and `Access-Control-Request-Headers: Authorization` (and `Access-Control-Request-Method`): the response allows that header (`Access-Control-Allow-Headers` contains `Authorization`), `Access-Control-Allow-Methods` and `Access-Control-Max-Age` are set as today. Regression test.
- [ ] Explicit origin listed: the exact (case-insensitive) match gets the echoed origin, `Access-Control-Allow-Credentials: true` and `Vary: Origin`.
- [ ] Origin not matching and `*` also listed: the `*` form (no credentials, no `Vary`). Origin not matching and `*` not listed: no `Access-Control-*` headers, the request is still served.
- [ ] Origins that differ in scheme, port or host suffix (`https://app.example.com.evil.net`) do not match. Empty entries are ignored.
- [ ] The setting is documented in `getRequiredPropertyNames()`; the release note text is in the spec/AGENTS.md section.

Item 2
- [ ] Invalid, zero, negative or non-numeric `action_id` (GET parameter, POST parameter, FDF field) does not reach the database.
- [ ] The `pdf_actions` lookups use parameters, with the same results for valid ids as before; the existing `PDFServletTest` tests stay green.
- [ ] Without the `action_token` column, or with a null token in the row: behaviour identical to today.
- [ ] With a non-null token: missing or wrong token gives the "Security violation" page for GET and POST, a correct token behaves as today, and the generated form carries the token. The column lookup happens once.
- [ ] The plugin issues no DDL (no `ALTER`/`CREATE` statement) in any test path.

Item 3
- [ ] Setting unset or empty: the generated url (any `rnd`), a value under `pdf_forms_plugin_template_location` and a value under `<base><sub>/pdf_forms/` are accepted; every other value (foreign `https://` host, `file:`, `javascript:`, relative, whitespace/control characters) is refused with HTTP 400 and the fixed page (the value is not in the response).
- [ ] Setting set: the same own-server values are still accepted; a value under a listed prefix is accepted (path boundary, case-insensitive scheme/host); a value outside all of them is refused. `https://a.com.evil.net` and `https://a.com@evil.net` are refused against a listed `https://a.com`. `file:` is accepted only when listed explicitly.
- [ ] A refusal logs a `Debug.warn` that names `pdf_forms_plugin_allowed_template_locations` and the value cut to 200 characters; the action is not closed and the database is not written.
- [ ] No override parameter: behaviour unchanged.
- [ ] Release note text ("off unless listed") and the setting description exist.

Item 4
- [ ] TLS on with keystore and `hostnameverification` unset or false: one `Debug.warn` naming the setting. Same for `tlsprotocols` without keystore, with the additional "chain not validated" text.
- [ ] `hostnameverification=true`: no warning, `enableHostnameVerification()` still called. TLS off: no warning. Default stays false; the description mentions default and recommendation.

Item 5
- [ ] `AllowedCertTrustStrategy` and `CertificatesHolder` no longer exist; no source or test references them; no `ObjectInputStream` in `plugins.http`.
- [ ] `HttpClient` with `config == null` builds with the default SSL context (`createDefaultSSLContext()`), and the existing client tests pass.
- [ ] A `servoy.ks` file in `user.home` is ignored: a test creates a `servoy.ks` with garbage or a serialized marker object whose `readObject` sets a flag, points `user.home` to a `@TempDir` (restored in `@AfterEach`, guarded with `@ResourceLock` on system properties), builds the default client/context and asserts that the flag is not set and no error is logged. No test that scans the source set is needed: the deletion of the two classes plus the grep in the criterion above covers that no class reads the file.
- [ ] The three obsolete tests in `HttpPluginTest` are removed and no unrelated test is changed.

General
- [ ] Zero compilation errors. All new tests are pure unit tests (no network, no sleeps, no reflection unless AGENTS.md allows it). New files carry the AGPL header and tabs.
- [ ] Release notes for items 1, 2, 3 and 5 are written (section 3).

## 6. Out of scope
- Backport to lts_2026, lts_2025, lts_2024 (follows later, separately). For lts_2024, where the smart client still writes `servoy.ks`, an exact-name `ObjectInputFilter` instead of removal is the relevant fix.
- Creating, altering or filling the `pdf_actions` token column, or changing the solution that creates the actions (outside this repo); a stateless token scheme; session binding for the PDF servlet.
- Changing the AMQP default, or making the AMQP no-keystore TLS mode validate certificates.
- Changes to core bundles (`servoy_shared`, `j2db_server`) or other repos.

## 7. Open questions
| Question | Owner | Status |
|----------|-------|--------|
| Item 2: how are VIEW (non-EDIT) actions closed today, if at all? If never, they stay readable and writable by anyone who guesses the id. Unknown for now, not changed by this case (out of scope). | PDF plugin author | open |
| Item 2: is the optional-column approach (enforce a token only when the `action_token` column exists and the row has a value, the solution creates it) acceptable? | Product owner | decided: accepted by the human |
| Item 1: request without `Origin`: which headers? | Product owner | decided: no `Access-Control-*` headers at all |
| Item 3: should even the own-server targets (generated url, `pdf_forms_plugin_template_location`, own `/pdf_forms/` url) require the allow list setting? Default answer: no. | Product owner | open |

## Backport lts_2024

Ported by hand onto `lts_2024` (Java 17 source level per the Eclipse settings, no pattern matching, no new language features). This branch has no `test/` folder, so no unit tests were added; verification was a `javac --release 17` compile of the changed files against the `2024.3.13-SNAPSHOT` servoy jars and throwaway smoke programs outside the repo that call the package-private seams.

Per item:

- **Item 1 (REST CORS), different from master: opt-in.** `RestWSServlet.resolveCors(origin, allowed)` has an extra branch for "setting not configured" (`allowed == null`): it returns exactly the previous lts_2024 headers (request origin echoed, `*` without an `Origin` header, `Access-Control-Allow-Credentials: true`, no `Vary`, the other `Access-Control-*` headers as before, also for requests without `Origin` and in `doOptions`). `RestWSPlugin.getAllowedOrigins()` returns `null` when `rest_ws_allowed_origins` is unset, empty or holds only empty entries. When the setting is set, the master behaviour applies (listed origin, exact and case-insensitive with `Locale.ROOT`: echo + credentials + `Vary: Origin`; a `*` entry: `*` without credentials and without `Vary` for the other origins; no match without `*` or no `Origin` header: no `Access-Control-*` headers; `Access-Control-Allow-Headers` keeps echoing `Access-Control-Request-Headers` when an origin is allowed). The setting description says that empty keeps the previous behaviour and recommends listing the origins.
- **Item 2 (PDF action_id / action_token): as on master.** Strict `parseActionId` (GET parameter, POST parameter, FDF field), `PreparedStatement` parameters for the GET `pdf_actions`/`pdf_templates`/`pdf_form_values` selects, optional `action_token` column (enforced only when the column exists and the row value is not null, constant-time compare, column lookup cached after a successful lookup and retried after a failure with one `Debug.error` per failure streak, synchronized), token carried in the generated form, POST does not store `servoy_action_token`. No DDL.
- **Item 3 (overrideTemplateLocation): as on master.** Same `isTemplateLocationAllowed` / `parseAllowedTemplateLocations` / `hasUnsafePath` / `boundedForLog`, HTTP 400 with the fixed page, new setting `pdf_forms_plugin_allowed_template_locations` documented in `PDFFormsPlugin.getRequiredPropertyNames()`.
- **Item 4 (AMQP host name verification warning): as on master.** Warning in both TLS branches when `amqpbroadcaster.hostnameverification` is not true, the no-keystore text also says the chain is not validated, extended setting description; the default stays false.
- **Item 5 (servoy.ks), different from master: filter instead of removal.** On lts_2024 the smart client still writes the file (`CertificateDialog`, `AllowedCertTrustStrategy.add`), so nothing is removed. `AllowedCertTrustStrategy.getCertificatesHolder()` now reads the file through `readCertificatesHolder(File)`, which installs the new package-private `CertificatesObjectInputFilter` with `ois.setObjectInputFilter(...)` before `readObject()`. The filter allows exact binary names only (no wildcards), judges arrays by their innermost component, caps depth (10) and references, array length and stream bytes (each at most the file length, files above 10 MB are not read), answers REJECTED for anything else and never UNDECIDED; a null class (limit check) is allowed when the limits pass. Fail closed: a rejection, a non-holder object or any exception gives an empty `CertificatesHolder` and one `Debug.error` with the file path (never the content); the file is never deleted or rewritten on read.
  The allow list was determined by a real round trip (a `CertificatesHolder` with two `X509Certificate` chains from a keytool-generated PKCS12, written like `add()` does, read back with a recording filter) and is exactly what the stream hands to the filter on JDK 25:
  - classes: `com.servoy.extensions.plugins.http.CertificatesHolder`, `java.util.ArrayList`, `java.security.cert.Certificate$CertificateRep`, `sun.security.x509.X509CertImpl` (the `readResolve` result of `CertificateRep`)
  - array components: `byte` (`[B`), `java.security.cert.X509Certificate` (`[Ljava.security.cert.X509Certificate;`), `java.lang.Object` (`[Ljava.lang.Object;`, checked by `ArrayList.readObject`)
  - `java.lang.String` is not passed to the filter and is not on the list.

### Release notes (lts_2024)

- **REST web service plugin:** new optional setting `rest_ws_allowed_origins` (comma separated origins, for example `https://app.example.com`). Empty (default): the CORS headers are unchanged. When set, a listed origin gets `Access-Control-Allow-Origin` with that origin, `Access-Control-Allow-Credentials: true` and `Vary: Origin`; the entry `*` allows every other origin without credentials; requests from origins that are not listed, and requests without an `Origin` header, get no `Access-Control-*` headers. Listing the origins of the browser clients is recommended.
- **PDF forms plugin (action token):** if the `pdf_actions` table has an `action_token` column, an action whose row has a non-null token is only served and accepted when the request carries that token (parameter `action_token`). The plugin does not create the column or the tokens: the solution must create the token with the action row and add it to the link. Actions without a token behave as before.
- **PDF forms plugin (overrideTemplateLocation):** the request parameter `overrideTemplateLocation` is off for foreign urls unless they are listed. It is accepted when it points to the generated template url, to `pdf_forms_plugin_template_location` or to this server's `/pdf_forms/` url, or when it starts with a prefix listed in the new setting `pdf_forms_plugin_allowed_template_locations` (comma separated url prefixes, empty by default). Any other value is refused with HTTP 400, and the server log has a warning that names the setting and the value. Solutions or links that pass another template url must add its prefix to `pdf_forms_plugin_allowed_template_locations`.
- **HTTP plugin:** the per-user certificate file `servoy.ks` (written when a user accepts a certificate in the smart client) is now only read when it contains the certificate holder classes; any other content is ignored (no certificates are trusted from it) and logged as an error with the file path.
- Item 4 (AMQP warning) needs no release note.