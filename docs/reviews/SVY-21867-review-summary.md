# Review summary — SVY-21867: JWT shared secret no longer exposed as a JVM system property

**Risk: LOW.** The only surviving risk is that unknown external code (customer beans, scripts, third-party plugins) reading `System.getProperty("jwt.secret.password")` now gets null. That is the intended effect of removing the copy loop in `JWTServer.initialize`. No reader was found in servoy-extensions, servoy-client, server, servoy-eclipse, servoy-plugins or Servoy-Copilot. The secret is now served only through `IJWTService.getSecret(clientID)`, which is unchanged.

**Scope reviewed:** servoy-extensions, commit `e59eab4b` (on `master`, `release` and `lts_2026`; `JWTServer.java` and `JWTServerTest.java` are identical on all three).

## Manual test plan

### Verifying the fix

1. Start a Servoy app server with `jwt.secret.password` set on the admin page. From server-side Java (debugger or a bean), evaluate `System.getProperty("jwt.secret.password")`. Expected: null, and the key is absent from `System.getProperties()`.
2. In an NG client solution, call `plugins.jwt.create({...})` and then `plugins.jwt.verify(token)` with the shared secret. Expected: both work.
3. Repeat step 2 in a headless client.

### Regression checks

1. With `jwt.secret.password` not configured, `plugins.jwt.create()` fails with the explicit "set the password on the admin page" message (`Algorithm.java`) and does not sign with an empty key.
2. Change the secret on the admin page and check that newly created tokens use the new value.
3. Smart client (plain `CLIENT`, not a server process): `getSecret` still returns null, as before.

Automated: `JWTServerTest` through `tools["eclipse-ide"].runJUnitTests` (project `com.servoy.extensions`, `junitVersion: "6"`). It was not run during the review.

## Possible improvements / follow-ups

- **Release note.** Removing the `jwt.*` system properties can silently break external code that read them. The spec leaves the release note open for Product.
- **`getSecret` trust model.** Now that it is the only path to the secret: any RMI caller who knows the ID of a connected NG or headless client gets the secret. This is pre-existing and out of scope here, but worth a hardening look.
- **Test strength.** `initializeDoesNotCopyJwtSettingsToSystemProperties` checks three named keys. Comparing `System.getProperties()` before and after `initialize()` would catch a copy under any key.
- **Jira Fix Version.** Tag `2026.3.3` already contains the commit, but Jira still shows `2026.3.3 LTS` as unreleased.
