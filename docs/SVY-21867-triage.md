# Triage Report — SVY-21867

**Subject:** JWT plugin: shared secret jwt.secret.password is exposed as a JVM system property

**Verdict:** PROCEED

## Reported problem
`JWTServer.initialize()` copies every non-blank server setting whose key starts with `jwt.` into JVM-wide system properties via `System.setProperty`. That includes the shared HMAC signing secret `jwt.secret.password`. Any code in the server JVM (other plugins, beans, libraries, solution code with Java access) can then read it with `System.getProperty("jwt.secret.password")`. It can also leak through dumps of `System.getProperties()`, thread/diagnostic dumps and error reports. The ticket also notes that `IJWTService.getSecret(clientID)` restricts the secret to non-smart clients or server processes, and the system property bypasses that check.

The ticket proposes removing the copy (or at least never copying the secret), optionally keeping an allow list of non-secret keys. It also asks to check servoy-client/server for readers of `jwt.*` system properties.

## Root-cause assessment
Confirmed in code. `com.servoy.extensions/src/com/servoy/extensions/plugins/jwt/JWTServer.java`, `initialize()` lines 83-95:

```java
Iterator it = settings.keySet().iterator();
while (it.hasNext()) {
    String key = (String)it.next();
    if (key.startsWith("jwt.")) {
        String value = settings.getProperty(key);
        if (value != null && !value.trim().equals(""))
            System.setProperty(key, value);
    }
}
```

The only setting the plugin declares is `jwt.secret.password` (`getRequiredPropertyNames()` returns just that key). So in practice the loop exists only to copy the secret. The loop also copies any other `jwt.*` key an admin adds, which no code consumes.

Nothing in this repo reads the property back:
- The client side (`client/JWTProvider.getSecret()`, line ~697-704) gets the secret only through the remote service `jwtService.getSecret(clientID)`. `Algorithm.build()` uses `provider.getSecret()`.
- `JWTServer.getSecret` itself reads from the `settings` Properties object (line 115), not from `System`.
- Grep for `System.getProperty("jwt.` / `getProperty("jwt.` / `getenv("jwt.` over the checkouts under `C:\Users\merae\git` (servoy-extensions, servoy-client, server, servoy-eclipse, and others) found no reader. Only the extensions test `JWTServerTest` references the system property.
- The bundled com.auth0 java-jwt and jwks-rsa libraries do not read system properties (stated in the ticket; I did not verify this independently in the library sources).
- Limit of this check: a reader that builds the key dynamically (a variable key, or `Boolean.getBoolean`-style helpers with a computed name) would not show up in a literal-string grep. Also, settings read from other Servoy checkouts not under `C:\Users\merae\git` were not covered.

The bug is real. Impact assessment: with the secret anyone in the JVM can forge HS256 tokens that `plugins.jwt.verify()` accepts. Note that solution code running in an NG or headless client can already call `plugins.jwt.create()`/`HS256()` with the shared secret, because the plugin signs with it on that client's behalf. So the new exposure is the raw secret value (readable and exportable), not the ability to sign. The scenario is still a real hardening issue: the secret ends up in logs and dumps, and bypasses the `getSecret` client-type check. The same Properties object `settings` stays in server memory either way, which this ticket does not change.

## Ticket premise check
The proposed fix holds up, with these remarks:
- The ticket's own analysis was checked and matches: nothing in this repo reads `jwt.*` system properties.
- "At least never copy jwt.secret.password" alone would leave the loop as dead code that copies unused keys, so removing the loop entirely is simpler and more correct. An allow list of non-secret keys has no current use since no non-secret `jwt.*` setting exists.
- Removing the copy changes behaviour for anyone who relies on `System.getProperty("jwt.secret.password")` in their own code (a solution, a custom plugin or a bean). That is the one compatibility risk. It cannot be ruled out from the checkouts, but it is relying on an undocumented side effect. The public docs (gitbook jwt README) only document the admin-page setting, not a system property.
- The ticket's remark "SVY-14626 introduced it" is right: `git log -S'System.setProperty(key, value)'` shows the line was added in commit `45a485c9` (2020-02-04, "SVY-14626 investigate/make a plugin that can make a Json Web Token (JWT) and verify it"), together with the file. The current blame shows `f2db3cc5` only because of a later end-of-line normalization commit. No rationale is recorded in the commit.

## Approaches considered
1. Remove the copy loop entirely (and the then-unused `Iterator` import). Pros: smallest change, removes the leak completely, no dead code, no new behaviour to design. Cons: breaks any external code that reads `jwt.*` system properties (none known).
2. Keep the loop but skip `jwt.secret.password` (denylist). Pros: keeps any other `jwt.*` key behaviour. Cons: any other future or custom secret-like `jwt.*` key (e.g. a key added later) is still leaked; keeps useless code; a denylist is fragile.
3. Keep the loop with an explicit allow list of non-secret keys. Pros: safe by default. Cons: the allow list would be empty today, so it is speculative code with no consumer.
4. No code change — Pros: zero compatibility risk. Cons: leaves a real secret exposure in place; the property is unused, so there is no benefit to keep it. Not recommended.

## Recommendation
PROCEED with approach 1: remove the `jwt.*` to `System.setProperty` copy from `JWTServer.initialize()`, keep `registerRemoteService` and `settings`/`serverAccess` assignment as is, and keep serving the secret only through `getSecret(clientID)`.

Scope notes for the spec:
- Production: `JWTServer.java` only (drop the loop and the unused `java.util.Iterator` import).
- Tests: update `com.servoy.extensions/test/com/servoy/extensions/plugins/jwt/JWTServerTest.java`. The test `initializeCopiesNonBlankJwtSettingsToSystemProperties` pins the old behaviour and must be inverted, so that after `initialize()` neither `jwt.secret.password` nor another `jwt.*` key is in `System` properties. `initializeSurvivesAFailingRemoteServiceRegistration` asserts `System.getProperty(SECRET_KEY)` equals `s3cret` and must be changed too (assert null / that initialize does not throw). The `@AfterEach` `System.clearProperty` cleanup can stay as a safety net. Keep the tests for `getSecret` unchanged, to show `plugins.jwt.create()/verify()` still gets the secret via the remote service (`JWTProviderTest` mocks `IJWTService`).
- Acceptance criteria from the ticket remain valid: no `System.getProperty` access to the secret after `initialize()`, and HS256 create/verify with the shared secret unchanged.
- Optionally mention the change in release notes, since third-party code reading the property would break.
- No change is needed in `servoy-client`/`server` based on the search above. If a reader is found later it is a separate case in that repo.

## Git history findings
- Introducing commit: `45a485c9` (2020-02-04) "SVY-14626 investigate/make a plugin that can make a Json Web Token (JWT) and verify it" added `JWTServer.java` including the copy loop. No rationale in the commit message.
- `f2db3cc5` "Introduce end-of-line normalization" is why blame points at it for the whole file.
- Later commits (SVY-16292 algorithms/headers, SVY-16615 JWK) changed the client side only, and did not add any consumer of the system properties.
- Related: SVY-21824 (unit tests phase 2: http, rest_ws, jwt, oauth) where this was found; the test `JWTServerTest` was added there.
- No dependency/JDK bump relevant to this issue.
