# Spec: SVY-21867 — JWT plugin: shared secret jwt.secret.password is exposed as a JVM system property

## 1. Goal
Stop `JWTServer.initialize()` from copying `jwt.*` server settings, including the shared HMAC secret `jwt.secret.password`, into JVM-wide system properties. The secret must only be served through `IJWTService.getSecret(clientID)`, which restricts it to non-smart clients and server processes. HS256 create/verify with the shared secret must keep working unchanged.

## 2. Background
Details and root cause are in `docs/SVY-21867-triage.md` (authoritative, approved approach 1).

### 2.1 Current behaviour
`com.servoy.extensions/src/com/servoy/extensions/plugins/jwt/JWTServer.java`, `initialize(IServerAccess)`:
- assigns `settings` and `serverAccess`,
- registers the remote service `IJWTService` (exceptions are logged with `Debug.error`),
- then loops over `settings.keySet()` and, for every key starting with `jwt.` with a non-blank value, calls `System.setProperty(key, value)` (lines 83-95).

The only declared setting is `jwt.secret.password` (`getRequiredPropertyNames()`), so the loop effectively only exposes the secret. Any code in the JVM can read it with `System.getProperty`, and it can appear in `System.getProperties()` dumps, diagnostics and error reports. This bypasses the client-type check in `getSecret`.

### 2.2 Readers
Nothing reads the system property. The client side (`client/JWTProvider.getSecret()`) uses `jwtService.getSecret(clientID)`, and `JWTServer.getSecret` reads from the `settings` Properties object. A literal-string search of the local checkouts found no reader of a `jwt.*` system property (limits are in the triage report).

### 2.3 Git history
The loop was introduced together with the file in commit `45a485c9` (2020-02-04, SVY-14626), with no recorded rationale. Blame shows `f2db3cc5` only because of a later end-of-line normalization. Later commits (SVY-16292, SVY-16615) only changed the client side. `JWTServerTest` was added in SVY-21824.

## 3. Design

### 3.1 Production change
Remove the `jwt.*` to `System.setProperty` copy loop from `JWTServer.initialize()` and the then-unused `java.util.Iterator` import. Keep as is: `settings = app.getSettings()`, `serverAccess = app`, the `registerRemoteService` try/catch, `getRequiredPropertyNames()`, and `getSecret`.

No allow list or denylist is added (triage approaches 2 and 3 were rejected: no non-secret `jwt.*` setting exists, and a denylist is fragile).

### 3.2 Test change
File: `com.servoy.extensions/test/com/servoy/extensions/plugins/jwt/JWTServerTest.java`.
- `initializeCopiesNonBlankJwtSettingsToSystemProperties` pins the old behaviour. Invert it and rename it (e.g. `initializeDoesNotCopyJwtSettingsToSystemProperties`). With `SECRET_KEY` (`s3cret`), `EXTRA_KEY` with a non-blank value (e.g. `"extra"`) and `other.key` in the settings, after `initialize()` assert `System.getProperty` is null for all three.
- `initializeSurvivesAFailingRemoteServiceRegistration`: replace `assertEquals("s3cret", System.getProperty(SECRET_KEY))` with `assertNull(System.getProperty(SECRET_KEY))`. The test still shows `initialize` does not throw when registration fails. Optionally also assert that `getSecret` still works for a connected NG client afterwards, as the settings are still assigned.
- Keep the `@AfterEach` `System.clearProperty` cleanup as a safety net, so a regression cannot leak into other tests.
- Keep all `getSecret` tests unchanged. They prove the secret is still served through the remote service.
- No new dependencies. The tests use JUnit 6 and Mockito, as already in this file. Message arguments go last in Jupiter assertions.

### 3.3 Compatibility
External code (a solution, custom plugin or bean) that reads `System.getProperty("jwt.secret.password")` will stop working. This is an undocumented side effect and no known reader exists. Mention it in the release notes.

## 4. Implementation plan
1. Edit `JWTServer.java` (through the `eclipse-coder` tools, project `com.servoy.extensions`): delete the loop in `initialize()` and the `import java.util.Iterator;`. Do not touch the file header or other code.
2. Edit `JWTServerTest.java` as in 3.2.
3. Verify with `eclipse-ide` `getCompilationErrors` (project `com.servoy.extensions`, expect none), then `runJUnitTests` for `com.servoy.extensions.plugins.jwt` (`junitVersion: "6"`), including `JWTServerTest` and `JWTProviderTest`. Do not use the local `mvn` build (see AGENTS.md section 3).
4. Check that no other code in the repo reads `jwt.*` system properties (`grep` for `getProperty("jwt.`).

## 5. Acceptance criteria
- [ ] After `JWTServer.initialize()`, `System.getProperty("jwt.secret.password")` is null, and no other `jwt.*` setting is copied to system properties.
- [ ] `initialize()` still assigns settings and registers `IJWTService` (`initializeRegistersTheRemoteService` passes), and still does not throw when registration fails.
- [ ] `getSecret(clientID)` behaves as before (NG client gets the secret, smart client does not unless it is a server process, unknown or null client gets null). Those tests are unchanged and pass.
- [ ] HS256 create/verify through the client `JWTProvider` is unchanged (`JWTProviderTest` passes).
- [ ] `JWTServer.java` has no unused imports and the workspace has zero compilation errors.

## 6. Out of scope
- Changes in `servoy-client`, `server` or other repos (separate case if a reader is found).
- Removing the secret from the in-memory `settings` Properties object.
- Adding an allow list or a new non-secret `jwt.*` setting.
- Changes to `getSecret` access rules or the client `JWTProvider`.

## 7. Open questions
| Question | Owner | Status |
|----------|-------|--------|
| Should the removal be listed in the release notes as a behaviour change? (recommended) | Product | open |
| Does any reader exist in checkouts outside `C:\Users\merae\git` or with a dynamically built key? | Reviewer | open |
