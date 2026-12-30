# AGENTS.md — Servoy Extensions Repository

This Git repository contains the **Servoy Extensions** — the server/client plugins and beans
that ship with Servoy (mail, http, file, rest_ws, datanotifybroadcaster/AMQP, pdf_output,
clientmanager, oauth, serial, spellcheck, amortization, workflows, …). The plugins build
against the shared Servoy runtime bundles (`servoy_base`, `servoy_shared`, …) which live in the
`servoy-client` / core checkout, not in this repo.

---

## 1. Repository Structure

This is a multi-module Maven project. Java 21 required. Since `2026.3.3` it is a **parent
reactor** (`com.servoy.extensions.parent`, root `pom.xml`, packaging `pom`). The reactor
currently has a single module:

### `com.servoy.extensions`
- **Type:** plain Java/Maven project (NOT a PDE/OSGi plugin — its `.project` has only the
  Maven + Java natures, there is no `MANIFEST.MF`/`build.properties`; the jar assembly and
  signing are done in the `pom.xml`).
- **Eclipse project name:** `com.servoy.extensions` (use this for the Eclipse MCP tools).
- **Main Role:** All production plugin/bean code. Each plugin lives under
  `src/com/servoy/extensions/plugins/<pluginname>/`; the big `pom.xml` assembles the signed
  plugin/bean jars into `target/plugins_beans/plugins/...` and copies the third-party jars.
- **Tests live in this same module**, in a separate `test/` source folder
  (`<testSourceDirectory>test</testSourceDirectory>`), under
  `test/com/servoy/extensions/plugins/<pluginname>/` — the **same package** as the code under
  test, so tests get package-private access without any inter-module dependency. This is the
  standard Maven layout (tests compiled and run in the `test` phase, which is **before**
  `package`/`verify` sign the jar, so tests always run against the plain, unsigned
  `target/classes` and never hit a signed-vs-unsigned split-package clash).
  - Historical note: tests briefly lived in a separate `com.servoy.extensions.test` module.
    That required a `<dependency>` on the main jar (plain Maven does not share a classpath
    across reactor modules — only Tycho resolves sibling bundles via the manifest) and a
    parent-version link that broke on a release merge, and it made the tests run against the
    **signed** jar (java.lang.SecurityException: signer information does not match …). Moving
    the tests into this module removed all three problems. From 2026.03 LTS up this is the
    layout; older branches (e.g. 2024) may still have the separate test project.
- **Key detail:** the build is heavy — it unpacks the doc-generator product, runs a Tycho
  `eclipse-run` doc-generation step, pulls many third-party artifacts and **signs** jars. A full
  local `mvn package` is rarely needed for a single-plugin change.

### Shared servoy bundles (read-only here)
`servoy_base`, `servoy_shared`, `servoy_headless_client`,
`org.eclipse.dltk.javascript.rhino` and core classes such as `com.servoy.j2db.*` (e.g.
`SQLEngine` in `j2db_server`) come from the separate core checkout. In Eclipse they resolve as
**workspace project references** (see each module's `.classpath`); for the Maven CLI they are
pulled from the repository by the `not_dev` profile (see §3). **Do not edit these from this
repo** — a change there means a separate SVY case against the core repo.

---

## 2. Relationship to Other Repositories

| Repository | Relationship |
|-----------|-------------|
| `servoy-client` | Provides `servoy_base`, `servoy_shared`, `servoy_headless_client` — the extensions compile and run against those bundles (not against `servoy_smart_client` any more, see SVY-21330) |
| `server` (`j2db_server`) | Server-side runtime (e.g. `SQLEngine`, databroadcast distribution) that the server plugins integrate with |
| `servoy-eclipse` | The Servoy Developer IDE; consumes the built plugin jars |

Changes to shared classes must be coordinated across those repos.

---

## 3. Build & the parent reactor

- **Build (CI / full):** `mvn -f pom.xml <goals>` from the repo root (the Jenkins pipeline runs
  exactly this). The unit tests run in `com.servoy.extensions`'s own `test` phase, and their
  surefire results are collected in CI (`**/target/surefire-reports/*.xml`).
- **Build system:** Maven; Tycho 5.x only for the doc-generator `eclipse-run` step in
  `com.servoy.extensions`. Java 21 (source + target), UTF-8.
- **The `not_dev` profile** (the parent + `com.servoy.extensions`) is auto-activated when **not**
  running under m2e/Eclipse (`<activation><property><name>!m2e.version</name></property></activation>`).
  It supplies the servoy bundles as repository dependencies for the Maven CLI. Their **versions
  are centralized** in the parent pom's `not_dev` `<dependencyManagement>`; the module's `not_dev`
  profile only lists the bundles it needs (versionless). The heavy docgen/unpack/sign/toolchains
  build stays in `com.servoy.extensions`.

### ⚠️ Local `mvn` build caveat (version not yet published)

The servoy bundle dependencies resolve to **`${project.version}`** (currently
`2026.3.3-SNAPSHOT`). That snapshot is only published once a full Servoy core build for the
release has run, so a **local `mvn` CLI build cannot resolve the bundles and will fail** — this
is expected, not a setup bug. Two consequences:

- **Verify locally through the Eclipse workspace**, which resolves the bundles via project
  references: `tools["eclipse-ide"].getCompilationErrors` (scoped to `com.servoy.extensions`)
  and `tools["eclipse-ide"].runJUnitTests` (project `com.servoy.extensions`, passing
  `junitVersion: "6"`). CI does the full reactor build.
- If you need a quick CLI sanity build, point a **throwaway copy** at the last published
  version (e.g. `2026.3.2-SNAPSHOT`); never commit a downgraded version — the real poms stay at
  `${project.version}`.

- **No separate lint/typecheck** — compilation validates the code.

---

## 4. Commit Message Convention

- Commits related to a Jira case must include the case number: `SVY-21803 short description`
- AI-assisted commits must end with `[ai]`: `SVY-21803 short description [ai]`
- Add a `Co-Authored-By: opencode <noreply@opencode.ai>` trailer on AI-assisted commits.
- Never amend a commit that has already been pushed; prefer a new commit. Only amend a
  **local-only** commit (verify with `git branch -r --contains <sha>` / `git log @{u}..HEAD`).
- Keep comments that describe behaviour/intent; only remove clearly stale or trivial ones.

---

## 5. Prioritize Eclipse MCP Tools Over Standard Tools

This workspace is a multi-project Eclipse environment, so **always prioritize Eclipse-specific
MCP/PDE tools** over general-purpose command-line or filesystem tools, to keep the Eclipse
index, builder and classpath in sync.

### ⚠️ Everything runs through Code Mode — READ THIS FIRST

The Eclipse MCP servers (`eclipse-coder`, `eclipse-ide`, `eclipse-git`, `eclipse-pde`,
`eclipse-runner`, `eclipse-context`) and the other MCP tools (`memory`, `time`) are exposed
**only through Code Mode**. There is **no direct top-level tool** for any of them.

- To call any Eclipse/MCP tool you MUST write JavaScript inside the **`execute`** tool and call
  it by its exact catalog `path`, using bracket notation:
  `await tools["eclipse-coder"].replaceString({ ... })`,
  `await tools["eclipse-ide"].getCompilationErrors({ ... })`,
  `await tools["eclipse-git"].gitStatus({ ... })`.
- **NEVER** call these as if they were plain tools (e.g. `eclipse-coder_replaceString` or
  `tools.eclipse_ide.getCompilationErrors`). Those names do not exist in Code Mode; the call
  fails with *"No tool named … is currently available."* When that happens, do **not** fall back
  to the built-in `edit`/`write` — fix the call by wrapping it in `execute` with the bracket form.
- The Code Mode catalog is **partial**. If a tool is not shown, find it with `search(...)`
  **inside** an `execute` script (synchronous — call it without `await`), then call it by the
  returned `path`. Do not guess tool names.
- Throughout this document, a tool written as `eclipse-coder_replaceString` is shorthand for
  `tools["eclipse-coder"].replaceString(...)` called via `execute`.

**The only tools called directly (not through Code Mode):** the built-in `read`, `grep`, `glob`
and `shell`. Everything else goes through `execute`.

**Every file inside an Eclipse workspace project MUST be edited through the `eclipse-coder`
tools**, never the built-in `edit`/`write` (they write behind Eclipse's back and desync the
editor, JDT model and undo history). This is a hard rule.

- **File Reading:** `tools["eclipse-ide"].readProjectResource` (plus `getSource`,
  `getFilteredSource`, `getMethodSource`, `getClassOutline`) instead of the generic `read` tool.
- **File Writing & Creating:** `tools["eclipse-coder"].createFile` / `replaceFileContent`
  instead of the generic `write` tool.
- **File Editing:** `tools["eclipse-coder"].applyPatch`, `insertIntoFile`, `replaceString`,
  `applyTextEdits` or `deleteLinesInFile` instead of the generic `edit` tool.
- **File / Class Searching:** `tools["eclipse-ide"].fileSearch`, `fileSearchRegExp`,
  `searchTypes`, `searchMethods` instead of generic `grep`/`glob` for Java facts.
- **Git Operations:** `tools["eclipse-git"]` (`gitStatus`, `gitDiff`, `gitAdd`, `gitRemove` (stage a
  deletion), `gitCommit`, …) instead of shell `git` where practical.
- **Testing:** `tools["eclipse-ide"].runJUnitTests` (discover with `findTestClasses`) over shell
  test commands. (The main module's `mvn` build is heavy and, see §3, often not resolvable
  locally.) `listTestRuns` and `getTestRunResults` (`runId` or `file`) re-read the results of
  earlier runs without re-running. `findTestNGTests`/`runTestNGTests` exist but this repo uses
  JUnit 6 only.
- **Edit safety parameters (`eclipse-coder`):** `replaceString`, `applyPatch`, `applyTextEdits`,
  `insertIntoFile`, `deleteLinesInFile`, `replaceFileContent` and `normalizeLineDelimiters` accept
  `preview` (show the result without writing it) and `expectedModificationStamp` (the edit is
  rejected if the file changed since you read it, so it will not overwrite a concurrent edit by the
  user or another tool). `applyPatch` also accepts `showDialog`. When `oldString` of `replaceString`
  occurs more than once, narrow it with `startLine`/`endLine` or pick a match with
  `occurrence`/`occurrenceIndex`.
- **Editor / project state:** `getCurrentlyOpenedFile`, `getEditorSelection`, `openFile` (open a file
  at a line/column), `listProjects`, `openProject`, `closeProject`, `deleteProject` (destructive:
  ask first).

### Build, problems and logs (`eclipse-ide`)

- **Build:** `buildWorkspace` (`buildKind`, optional `refreshBeforeBuild`) builds the workspace and
  reports problems; `cleanProjects` cleans and rebuilds the named projects.
- **Only the new problems:** call `markProblems` before your change, then `getCompilationErrors`
  with `sinceMark: true` to see just the problems introduced since the mark.
- **Eclipse error log:** `getErrorLogStatus`, `markErrorLog` then `getErrorLog` with
  `sinceMark: true` (`severity`, `includeStack` filter), `clearErrorLog`. Mark before launching or
  testing, then read the log to catch exceptions the Developer logged.
- **Console:** `getConsoleOutput` (`consoleName`, `maxLines`, `includeAllConsoles`) reads console
  output of launched applications and Maven builds.
- **Export:** `exportJar` (`projectNames`, `outputPath`) exports projects to a jar.

The repo root itself is an Eclipse project (**`servoy-extensions`**, a plain project with no
Java nature — it just holds the reactor `pom.xml`, `Jenkinsfile`, this file, `docs/`,
`opencode.json` and `.opencode/`), and `com.servoy.extensions` is imported as its own
Eclipse project. So **every file in this checkout lives inside some Eclipse project** — edit
through the `eclipse-coder` tools so the IDE stays in sync. For the root-level files use
`projectName: "servoy-extensions"` (e.g.
`readProjectResource`/`replaceString` on `AGENTS.md`, `pom.xml`, `Jenkinsfile`). The built-in
`edit`/`write` are a last resort only for a path that is genuinely outside every imported
project; when in doubt, use `eclipse-coder`.

---

## 6. Post-Modification Compilation & Quick-Fix Loop

After any code change via the Eclipse MCP tools, run a self-verification loop:

1. **Check for errors:** `tools["eclipse-ide"].getCompilationErrors(...)` scoped to the touched
   project(s). Pair it with an earlier `markProblems` and `sinceMark: true` to isolate your own
   errors.
2. **Review quick fixes** on any reported marker.
3. **Apply quick fixes** that are safe via `tools["eclipse-ide"].executeQuickFix` (`markerId` +
   `proposalIndex`).
4. **Re-check** until the workspace is clean. Zero compilation errors must remain.

---

## Testing

Unit tests live **in the `com.servoy.extensions` module itself**, in its `test/` source folder
(`<testSourceDirectory>test</testSourceDirectory>`), under
`test/com/servoy/extensions/plugins/<pluginname>/`, in the **same package** as the code under
test for package-private access. JUnit 6 / Jupiter; surefire runs the JUnit Platform provider
(`surefire-junit-platform`), include pattern `**/*.java` (JUnit finds the tests by their annotations), Jupiter version from the parent
pom property `junit.jupiter.version`. They run in the module's `test` phase (before the jar is
assembled/signed), so they always compile and run against the plain unsigned `target/classes`.

- **Run locally:** `tools["eclipse-ide"].runJUnitTests` with `projectName =
  "com.servoy.extensions"`, the test class/package, and `junitVersion: "6"`. Use this, not `mvn`
  — see the §3 caveat (the `2026.3.x-SNAPSHOT` servoy bundles may not be published yet for a CLI
  build, but Eclipse resolves them via project references). If a run reports no tests / a missing
  `Testable`, the build path is stale: `updateMavenProject` + `buildWorkspace` on
  `com.servoy.extensions`, then re-run.
- **In CI:** the Jenkins build (`mvn -f pom.xml …`) runs the tests in the `test` phase; results
  are collected from `**/target/surefire-reports/*.xml`.
- **Broker-free fakes:** RabbitMQ `Channel`/`Connection`/`ShutdownListener` are interfaces, so
  the AMQP broadcaster is tested with hand-written fakes — no live broker. Keep unit tests
  broker-free and deterministic (drive async recovery via observable state, not wall-clock sleeps).

### Test rules: real unit tests, no integration tests

We want **pure JUnit 6 unit tests**, not integration tests. They must be fast and deterministic and
must run in CI without any external service. The goal is a high coverage number that is cheap to
keep green.

- **Real I/O is fine when it is cheap.** Time is not lost on the file system, so plugins like
  `file` should be tested against real files and folders created in a `@TempDir`. Do not mock
  `java.io`/`java.nio` just to avoid touching disk. The same goes for in-memory work such as
  parsing, serialization, converters, validators, XML/JSON, excel/pdf/tab export into a temp folder.
- **Mock or fake everything that needs a network, a broker or a running service.** That means
  RabbitMQ/AMQP (broadcaster), SMTP/IMAP/POP (mail), HTTP endpoints (http, oauth, openid, jwt key
  fetches), LDAP, UDP/serial sockets, databases and any Servoy server/client runtime
  (`IServerAccess`, `IClientPluginAccess`, `IApplication`, ...). Never open a real connection
  from a test and never depend on a service being reachable.
- **Prefer Mockito for interfaces.** For types where a fake reads clearer (RabbitMQ
  `Channel`/`Connection`), write a small hand-written fake that only **records** calls, like the
  `Fake*` classes in the broadcaster tests. The decision logic must stay in production code, the
  fake must not re-implement it.
- **Test the plugin's own logic, not the library.** Assert on our branching, validation, error
  handling and mapping. Do not re-test Apache HttpClient, Jackson, POI, etc.
- **No `Thread.sleep` or wall-clock timing.** Drive async work through observable state, a
  same-thread executor, or an injectable clock/backoff. If production code hard-codes a delay that
  makes a test slow, add a small package-private seam (setter/constructor) instead of waiting.
- **Reaching a private path: reflection only as the last resort.** Tests live in the same package as
  the code under test. Test through the public API first. Otherwise make the member package-private
  (visibility only, no logic change, with a short comment on why it is not private) and call it from
  the test. A package-private seam is better than widening production visibility to `public`. Reflection
  stays only where what the test checks IS the set of members (every public constant of a class, every
  class of a package), with a comment saying so (`OAuthProviderTest.everyProviderConstantCanBeCreated`,
  `BroadcastObjectInputFilterDriftTest`, the `Class.forName` of the allow list names in
  `BroadcastObjectInputFilterRejectionTest`). A dynamic proxy
  (`java.lang.reflect.Proxy`) is reflection too: use a Mockito mock; a proxy only where a Mockito
  mock cannot do it, with a comment saying why. A test of a class that lives in
  another package of the module uses a small `XxxTestAccess` class in the test folder, in the package of
  the class (`SecureXmlTestAccess`), never reflection.
- **How the build finds a test:** surefire hands every class to JUnit (`**/*.java` in the module pom),
  which runs the methods that carry `@Test` / `@ParameterizedTest`; the class name selects nothing.
  Do not add includes or excludes for a test. The reports carry the physical class name, so the
  `@Nested` / `@DisplayName` tests are grouped by package on Jenkins and not put under `(root)`.
- **If a class cannot be mocked** (final type or static call inside a shared Servoy core bundle),
  do not fall back to an integration test. Wrap it behind a small seam in this repo, or when the
  blocker is in core, raise a separate SVY case against the core repo.
- **Naming and layout:** `test/com/servoy/extensions/plugins/<plugin>/<ClassUnderTest>Test.java`,
  JUnit Jupiter, one behaviour per test method with a descriptive name.
- **Coverage is reported per build.** JaCoCo runs in the module's `test`/`verify` phases and
  Jenkins shows it through `recordCoverage`. The raw data is archived as build artifacts:
  `**/target/site/jacoco/**` (jacoco.xml + HTML report) and `**/target/jacoco.exec`. When you
  add tests, check the coverage of the touched plugin in the Jenkins build.

### SVY-21803 — AMQP databroadcaster channel recovery + payload size guard

Covers the channel-level recovery and the serialized-payload size guard added to
`DataNotifyBroadCaster` / `DataNotifyListener` (plugin
`com.servoy.extensions.plugins.broadcaster`). Reported via support ticket SCS-3537: a
broker `precondition_failed` on an oversized (~22 MB) databroadcast closed the single shared
channel, which was never rebuilt, silently stopping pod-wide databroadcast until restart.

| Test class | Package | Type | Runner |
|-----------|---------|------|--------|
| `DataNotifyBroadCasterRecoveryTest` | `com.servoy.extensions.plugins.broadcaster` (in `com.servoy.extensions/test`) | Plain JUnit 6 (Jupiter), broker-free (fakes `FakeChannel`/`FakeConnection`/`FakeServerAccess`) | CI: surefire in the `test` phase (`**/*Test.java`). Locally: `eclipse-ide_runJUnitTests` (project `com.servoy.extensions`, `junitVersion: "6"`) |

Notes:
- The test starts the plugin through the real `initialize` (the `createConnectionFactory` seam hands out the
  `FakeConnection`, the `createShutdownExecutor` seam a same-thread executor), fires the shutdown listener that
  `initialize` installed to run `rebuildChannel`, calls `getEffectiveMaxMessageSize` directly, and asserts
  on the `FakeChannel`/`FakeConnection` recordings — the fakes only record, the flush-vs-row
  decision stays in production (`DataNotifyListener`).
- Covers the 10 acceptance criteria of `docs/SVY-21803-amqp-channel-recovery-size-guard.spec.md`
  plus the non-reentrant/FIFO `failedList` drain. The bounded-rebuild tests incur the production
  2 s backoff (observable-state assertions, not timing).

### SVY-21895 — rest_ws body read after authorization + charset allowlist

Covers the deferred body handling in `RestWSServlet` (plugin `com.servoy.extensions.plugins.rest_ws`): the
request body of POST/PUT/PATCH (JSON, XML, text, form, binary and multipart) is read, buffered and decoded
only after `checkAuthorization()` succeeded (deferred `BodyDecoder` invoked in `doWsService`), and
request/part charsets go through the `checkCharset` allowlist (UTF-8, US-ASCII, ISO-8859-1, UTF-16,
UTF-16BE, UTF-16LE, windows-1252; anything else is a 415 "Unsupported charset", value never echoed).

| Test class | Package | Type | Runner |
|-----------|---------|------|--------|
| `RestWSServletAuthBeforeBodyTest` | `com.servoy.extensions.plugins.rest_ws.servlets` (in `com.servoy.extensions/test`) | Plain JUnit 6 (Jupiter) + Mockito, same end-to-end setup as `RestWSServletTest` (real servlet, mocked headless client, commons-pool2 pool) | CI: surefire in the `test` phase (`**/*Test.java`). Locally: `eclipse-ide_runJUnitTests` (project `com.servoy.extensions`, `junitVersion: "6"`) |

Notes:
- Recording seams only, no logic in the fakes: a servlet subclass records the package-private
  `checkAuthorization` / `decodeContent` / `decode` calls, a `RestWSPlugin` subclass hands out a
  `JSONSerializerWrapper` that records `fromJSON` (and returns a marker object), the request input stream
  counts every access/read, and a `RestWSClientPlugin` subclass records `setRequestResponseContents`.
- Covers: 401 (with `WWW-Authenticate`) / 403 for POST, PUT, PATCH with zero body access and zero
  deserialization; the happy path (decoded once, first ws_* argument, contents set and cleared); multipart
  with failing and successful authorization; `checkCharset` accept/reject (`@ParameterizedTest`); 415 for a
  disallowed request charset and for disallowed part charsets incl. the multipart form-field branch; the
  call order (authorization, incl. `ws_authenticate`, before any body access); GET/DELETE unchanged.
- Bodies are neutral (`{}`), only charset names are used as test input.

### SVY-21873 — udp plugin: writeUTF/readUTF, getHost, sendPacket port, early buffer access

Covers the fixes in `com.servoy.extensions.plugins.udp`: `JSPacket.writeUTF` returns `utflen + 4` (0 and nothing written
when the 4 byte prefix plus string does not fit), `readUTF` reads 3 byte characters (euro, CJK), `getHost` returns the literal
IP (`null` without an address), `UDPSocket.sendPacket(host, packet)` uses the local port, and `getReceivedPacket`/`testPacket`
work before `start()` / `js_startSocket()`.

| Test class | Package | Type | Runner |
|-----------|---------|------|--------|
| `JSPacketTest`, `UDPSocketTest`, `UDPProviderTest` | `com.servoy.extensions.plugins.udp` (in `com.servoy.extensions/test`) | Plain JUnit 6 (Jupiter), no network: `FakeDatagramSocket` records sends (its `localPort` is settable), the provider tests bind loopback sockets only | CI: surefire `test` phase. Locally: `eclipse-ide_runJUnitTests` (project `com.servoy.extensions`, `junitVersion: "6"`, one `className` per run) |

### SVY-21980 — udp plugin: readUTF length check without int overflow, setIndex ignores negative values

Covers `JSPacket.readUTF` (the bound is `utflen <= length - index` with `index >= 0`, so a length prefix such as `7F FF FF FD` returns `null` instead of an `OutOfMemoryError`) and `JSPacket.setIndex` (a negative index is ignored).

| Test class | Package | Type | Covers |
|-----------|---------|------|--------|
| `JSPacketTest` (extended) | `com.servoy.extensions.plugins.udp` (in `com.servoy.extensions/test`) | Plain JUnit 6 (Jupiter), in memory | `aHugeLengthPrefixReturnsNull` (prefix `7FFFFFFD`, index 4 afterwards), `aHugeGivenLengthAfterTheIndexMovedReturnsNull`, `otherWrappingOrInvalidLengthsReturnNull` (`@ParameterizedTest`: `MAX_VALUE`, `0x7FFFFFF0`, `MAX-3`, `MAX-4`, `MIN_VALUE`, -1, 0), `aLengthExactlyTheRemainingBytesIsRead`, `aLengthOneMoreThanTheRemainingBytesIsRejected`, `aLengthWithIndexBeyondTheLengthIsRejected`, `aNegativeIndexIsIgnoredBySetIndex`, `aThreeByteStringOfAGivenLengthAfterTheIndexMovedIsRead`, `aTruncatedThreeByteCharacterAtTheEndIsNull` |

### SVY-21887 — AMQP databroadcaster: exact-name deserialization allow list

Covers `BroadcastObjectInputFilter` (plugin `com.servoy.extensions.plugins.broadcaster`), the `ObjectInputFilter` that
`DataNotifyBroadCaster.declareAndConsume` installs on every delivery: exact binary class names only (no wildcards), arrays judged
by their innermost component, limits derived from the body length, reject logged and dropped (never thrown out of the consumer),
and the escape hatch setting `amqpbroadcaster.deserializationfilter.extraallowed`.

| Test class | Type | Covers |
|-----------|------|--------|
| `BroadcastObjectInputFilterRoundTripTest` | Plain JUnit 6, real core objects, real `ObjectOutputStream` like the producer | Spec 3.7 A, the primary proof that no legitimate class is missed: UPDATE `String[]` changed columns, every cell value family, all `ValueFactory` markers, `BufferedDataSet` (10 000 rows, `hadMore`, `ColumnType[]` via `ReplacedObject`), `DataSetWithIndex`, `BroadcastFilter[]` with `IN`, flush, `BroadcastMessage`, all-null, bare multi-dimensional arrays |
| `BroadcastObjectInputFilterRejectionTest` | Plain JUnit 6 + hand-written `StubFilterInfo` | Spec 3.7 B: `HashMap`, gadget (never instantiated, readObject counter), arrays of rejected classes, other JDK classes, the other Serializable `dataprocessing` classes and look-alike names, exact list equals the spec table, one-character variants, depth bomb (50 / 40), patched oversized array length, references/stream byte limits, null class, never UNDECIDED, fail closed, garbage bytes |
| `BroadcastObjectInputFilterSettingTest` | Plain JUnit 6 | Spec 3.7 C: `parseExtraAllowed` exact names, trim/empty entries, `*` entries ignored and reported, `Outer` vs `Outer$Inner`, arrays of extras, extras cannot remove built-ins |
| `BroadcastObjectInputFilterDriftTest` | Plain JUnit 6, reflective | Spec 3.7 D: scans every class of `com.servoy.j2db.dataprocessing` (directory or jar, nested included) plus the field type graph (arrays, generics, super classes); each Serializable class must be allowed or in the documented `NOT_SENT` map (`JDK_DECLARED_ONLY` for wide JDK types). Meta tests prove the check fails for a missing allow list entry, missing `NOT_SENT` entry, field/array/generic/super class reach. Reverse checks (no stale/contradictory exclusions, names resolve) and a recording filter that asserts the wire classes of all round-trip graphs are a subset of the allow list |
| `BroadcastObjectInputFilterConsumerTest` | Plain JUnit 6 with `FakeConnection`/`FakeChannel`/`FakeServerAccess` | Spec 3.7 E: through the real `initialize()` and `rebuildChannel()`: a rejected payload is dropped, the handler does not throw, the channel stays open, the next valid message is delivered; the setting reaches the consumer filter; wildcard setting does not allow and does not stop startup; documented in `getRequiredPropertyNames()` |

Notes:
- Shared helpers are in `BroadcastFilterTestSupport` (`serialize`/`deserialize`, `StubFilterInfo`, `RecordingFilter`, test-local `Gadget`/`ExtraType`/`Outer`). No Mockito, no sleeps.
- A new Serializable class in `com.servoy.j2db.dataprocessing` makes `BroadcastObjectInputFilterDriftTest` fail with the class list: add the exact name to the allow list (and a round-trip test) or to `NOT_SENT` with a reason.
- `BufferedDataSet(String[], List)` keeps the given list, so a producer that passes `List.of`/`Arrays.asList` is dropped by the receiver (only `SafeArrayList`/`ArrayList` are allowed); `DataNotifyBroadCasterInitializeTest` was adjusted to use an `ArrayList` for that reason.

### SVY-21868 — oauth plugin: FRAPPE provider, responseMode redirect url, debug url, reflection errors, landing servlet

Covers the five fixes in `com.servoy.extensions.plugins.oauth`: `OAuthProviders.FRAPPE` can be built (`FrappeApi.instance(domain)`, a null/blank domain
throws "The FRAPPE provider needs a domain, set it with serviceBuilder.domain(...)"), `responseMode("fragment")` (any case) sends the redirect url through
`servoy-service/oauth` (`"query"` keeps the plain url), `getUsedAuthorizationURL(String)` only builds the scribejava service (no callback, executor,
`showURL`, global methods, refresh or client credentials call), `CustomApiBuilder.withAccessTokenExtractor`/`withClientAuthentication` throw the plugin
message instead of `ClassNotFoundException`/`NoSuchMethodException`, and `OAuthLandingServlet.doGet` answers 404 without path info.

| Test class | Type | Covers |
|-----------|------|--------|
| `OAuthProviderTest` | Plain JUnit 6 + Mockito | every provider constant creatable (`everyProviderConstantCanBeCreated` has no failing constant), `frappeNeedsADomain` (null/empty/blank), `frappeUsesTheDomain` (token and authorization urls), responseMode fragment / `Fragment` (landing servlet url) and query / `QUERY` (plain url) redirect url, invalid mode still throws |
| `OAuthServiceBuilderTest` | Plain JUnit 6 + Mockito | debug url for a provider without callback and without side effects (executor, `showURL`, global methods), with `responseMode("fragment")` (landing servlet redirect url), with refresh token + client credentials (`FakeHttpClient` records no request), invalid api, FRAPPE with/without domain |
| `CustomApiBuilderTest` | Plain JUnit 6 | unknown class and class without `instance()` give the exact plugin message and the plain `Exception` type, for both methods |
| `OAuthLandingServletTest` | Plain JUnit 6 + Mockito | no path info: `sendError(404)`, no writer, no content type; requests with path info unchanged |

Notes:
- FRAPPE urls are `<domain>/api/method/frappe.integrations.oauth2.authorize` and `.get_token` (`FrappeApi.instance(String)`, scribejava 8.3.3).
- `responseMode("fragment")` changes the registered redirect url to `.../servoy-service/oauth/solutions/<solution>/m/<deeplink>` (release note); this is
  what the javadoc and `isFragmentResponse()` already described, only the assignment of the field was missing.
- The precedence in `isFragmentResponse()` is intentionally unchanged: a `token`/`id_token` response type uses the landing servlet url, also with
  `responseMode("query")`. Letting an explicit mode win was rejected as a breaking change.

### SVY-21872 — oauth plugin: refresh token, id token, response and revoke

Covers the five fixes in `com.servoy.extensions.plugins.oauth`: `refreshToken()` sends the refresh token it checked (access token first, remembered one as fallback), `getIdToken()` returns and caches the `id_token` of an `OpenIdOAuth2AccessToken`, `ResponseFactory.create` answers a successful response without `Content-Type` with an `OAuthResponseBinary`, a scribejava error response in every `setAccessToken` overload and in `setAccessTokenClientCredentialsGrant` becomes a plain `Exception` `Could not set the access token: <error> - <description>`, and `revokeToken` clears the revoked token from the service.

| Test class | Type | Covers |
|-----------|------|--------|
| `OAuthServiceTest` (extended) | Plain JUnit 6 + `FakeHttpClient` | `refreshUsesTheRefreshTokenOfAnEarlierRefresh` (flipped, repeated `refreshToken()` keeps sending `rt-kept`), `refreshMessagesAreUnchanged`, `idTokenOfAnOpenIdTokenResponseIsReturned` (flipped, cached), `anExplicitIdTokenWinsOverTheOneOfTheResponse`, `aPlainAccessTokenHasNoIdToken`, `anOAuthErrorResponseIsReportedWithCodeAndDescription` (three overloads + client credentials, exact message, no authorization code, `getAccessToken()` null), `anOAuthErrorResponseWithoutDescriptionOnlyHasTheCode`, IO error message unchanged (also client credentials), `revokeTokenCallsTheRevokeEndpoint` (flipped: access token null), refresh token revoke clears it and keeps the access token, remembered refresh token revoke, access token revoke (`getAccessExpiresIn` throws), unknown token and failing revoke call change no state |
| `OAuthResponsesTest` (extended) | Plain JUnit 6 | `aSuccessfulResponseWithoutContentTypeIsBinary` (flipped from the NullPointerException test) |

Notes:
- Behaviour changes (release notes): `getAccessToken()` is null after revoking the access token; the `setAccessToken` provider error message now carries the OAuth error code and description; `getIdToken()` returns a value for OpenID providers.
- The id token is cached in `idToken`: a replaced access token keeps serving the first one (accepted in the spec, not asserted).
- No network, no sleeps, no Mockito.

### SVY-21867 — JWT shared secret no longer copied to JVM system properties

Covers `JWTServer.initialize()` (plugin `com.servoy.extensions.plugins.jwt`): the `jwt.*` server settings, incl.
the shared HMAC secret `jwt.secret.password`, must not be copied into `System` properties. The secret is only
served through `IJWTService.getSecret(clientID)`.

| Test class | Package | Type | Runner |
|-----------|---------|------|--------|
| `JWTServerTest` | `com.servoy.extensions.plugins.jwt` (in `com.servoy.extensions/test`) | Plain JUnit 6 (Jupiter) + Mockito | CI: surefire in the `test` phase. Locally: `eclipse-ide_runJUnitTests` (project `com.servoy.extensions`, `junitVersion: "6"`) |

Notes:
- `initializeDoesNotCopyJwtSettingsToSystemProperties` asserts no `jwt.*` (nor other) setting becomes a system
  property; `initializeSurvivesAFailingRemoteServiceRegistration` asserts no system property and that
  `getSecret` still serves a connected NG client. The `getSecret` tests are unchanged.

### SVY-21859 — XXE hardening of XML parsing (XmlReader + pdf_forms)

Covers `SecureXml.newSecureDocumentBuilderFactory()` / `newSecureDocumentBuilder()` (identical package-private copy in `plugins.xmlreader` and `plugins.pdf_forms.servlets`, because the plugin jars are separate) and its use in `XmlReaderProvider` and `PDFServlet.doPost`: a DOCTYPE is accepted and parsed but inert (no external DTD loaded, no external general/parameter entities, no XInclude, expansion bounded by secure processing; the builder carries an empty `EntityResolver`).

| Test class | Package | Type | Covers |
|-----------|---------|------|--------|
| `XmlReaderProviderTest` (extended) | `com.servoy.extensions.plugins.xmlreader` | Plain JUnit 6, `@TempDir` | External entity (string, File, path, JSFile, deprecated `readXmlDocument`): secret never in the returned tree, external DTD + parameter entity (local file URL only), billion-laughs bomb returns `null`, plain / internal-subset / XHTML DOCTYPE parsed with real node names and text, encoding regression (ISO-8859-1 declaration, UTF-8 BOM, UTF-16, string with XML declaration) |
| `SecureXmlParityTest` | `com.servoy.extensions.plugins.xmlreader` | One `@ParameterizedTest` set over both copies, reached through `SecureXmlTestAccess` of each package | DOCTYPE parses, external DTD not loaded, empty entity resolver, undefined entity is an error, plain document parses, expand-entity-references at default and XInclude off, all feature flags read back, XInclude not processed, external entity not resolved; fail closed (AC7): a test-local `FailingFactory` (installed via the `javax.xml.parsers.DocumentBuilderFactory` system property, guarded by `@ResourceLock`) refuses each of the four required `setFeature` calls in turn and `newSecureDocumentBuilderFactory()` must throw `ParserConfigurationException` on both copies; one test asserts both copies expose identical settings |
| `PDFServletTest` (extended) | `com.servoy.extensions.plugins.pdf_forms.servlets` | Plain JUnit 6 + Mockito (as the existing tests) | A non-FDF body with an external entity pointing to a temp file: secret not in the statements, response or body; a plain DOCTYPE in an XFA submission is still read and stored (`aPlainDoctypeInAnXfaSubmissionIsStillReadAsXml`); `anXfaSubmissionIsReadAsXml` stays green |

Notes:
- Behaviour asserted on purpose: documents with a DOCTYPE are still parsed (a DOCTYPE is accepted but inert); an external entity reference is skipped and its file content never appears; internal entities are still expanded.
- No network: only `file:` URLs of `@TempDir` files are used. No sleeps; the bomb exceeds the secure processing entity limit and is rejected by the parser.
- If a new XML parse site is added in this repo, use the `SecureXml` helper of that plugin and keep both copies identical (the parity test fails when they drift).

### SVY-21865 — file plugin (browser clients): streamFilesToServer keeps the remote target folder, readFile(JSFile, size) honours size

Covers `FileProvider.js_streamFilesToServer` (a remote JSFile target keeps its sub folder, a target without extension is a folder, a non-remote JSFile target
still uses the name only, `..` in a remote target is rejected with a SecurityException and nothing is written outside the upload folder) and
`FileProvider.readFile(Object, long)` (size honoured for local, remote and upload-only JSFiles: smaller, equal, larger, 0 gives an empty array, negative and the no-size overload give everything).

| Test class | Package | Type | Runner |
|-----------|---------|------|--------|
| `FileProviderWebClientTest` (extended; replaces `uploadToARemoteJSFileOnlyUsesItsName` and `readFileOfAJSFileReturnsAllBytes`) | `com.servoy.extensions.plugins.file` (in `com.servoy.extensions/test`) | Plain JUnit 6 (Jupiter) + the Mockito mocks the class already uses, real files in `@TempDir` | CI: surefire `test` phase. Locally: `eclipse-ide_runJUnitTests` (project `com.servoy.extensions`, `junitVersion: "6"`) |

### SVY-21860 — file plugin: server paths stay inside the default folder (`..` and symbolic links)

Covers `FilePluginUtils.checkParentFile` / `resolveInside` and every entry point that maps a script supplied server path onto the default (server) folder: `js_streamFilesToServer`, `js_convertToRemoteJSFile`, `getRemoteFolderContents`, `js_streamFilesFromServer`, `JSFile.js_convertToRemote`, `RemoteFile` (`renameTo`, `delete` and every method that touches the disk, via `checkInside()`), the recursive `deleteFolder`/`copyFolder` (per element check) and the `getFolderContents` filtering. Rejections are a `SecurityException` with the constant message "Browsing on the server out of the defaultFolder is not allowed" (never the path).

| Test class | Package | Type | Covers |
|-----------|---------|------|--------|
| `FilePluginUtilsTest` (extended) | `com.servoy.extensions.plugins.file` (in `com.servoy.extensions/test`) | Plain JUnit 6, `@TempDir` | `checkParentFile`/`resolveInside`: `..`, `a/../../x`, `../../etc/passwd`, sibling prefix `server2`, folder itself, direct/nested child, `a/../b` inside, null, NUL, relative base, `\\` only where it is a separator (decided on `File.separatorChar`, no Assumptions), non existing base fails closed, normalized return value (no `..` left), message never contains the path. Nested `Symlinks`: link to outside (new, existing child, the link itself), `link/../x.txt` (round-1 bypass), link to inside (allowed), final component link (outside rejected, inside allowed), dangling link (outside rejected, inside allowed, `..` target rejected), link chains, symlinked base folder, sibling prefix via link, message without path/link target |
| `FileProviderWebClientTest` (extended) | same | Plain JUnit 6 + the Mockito mocks the class already uses | `uploadOutsideTheServerFolderIsRejected` enabled; String/remote JSFile upload escapes and through a symlinked sub-folder; `js_convertToRemoteJSFile`, `js_getRemoteFolderContents`, `js_streamFilesFromServer` (local target untouched), `deleteFolder`/`copyFolder` over a remote folder with an outside link (marker intact), `getFolderContents` filtering outside entries, `readFile` of an outside link entry; legitimate paths (`/a/../b`, inside link, plain folders) unchanged |
| `RemoteFileTest` (extended) | same | Plain JUnit 6, `@TempDir` | lexical `..` twins that need no link: every disk method (getBytes/setBytes/getInputStream/getContentType/getFile/exists/delete/list/listFiles/getFolderContent/createNewFile/mkdir/mkdirs/setLastModified/setReadOnly/renameTo/size/isDirectory/isFile/lastModified) on `new RemoteFile(new File(main, "../outsidearea/marker.txt"), main, null)` throws the constant message and the outside area stays untouched (removing any `checkInside()` makes it fail); `renameTo` (`..`, through an outside link, outside source; SecurityException not wrapped; outside file survives, source not moved), `delete` (outside link rejected, inside link deleted as a link), getBytes/setBytes/getInputStream/getContentType/getFile/exists/list/listFiles/getFolderContent/createNewFile/mkdir/mkdirs/setLastModified/setReadOnly on an outside link entry, main folder itself passes, inside link works, `contains` |
| `JSFileTest` (extended) | same | Plain JUnit 6, `@TempDir` | `js_convertToRemote` with `/../x` (and variants) and `/link/x` writes nothing outside, `/a/../b.txt` and inside link still work, `toString` of an outside entry does not throw (also the `..` twin, plus `js_deleteFile`/`js_exists`/`jsFunction_getBytes`/`js_setBytes` on a `..` entry) |
| `SymlinkSupport` (helper) | same | Test helper | `directoryLink()` (symbolic link, on Windows without the privilege a directory junction via `cmd /c mklink /J`), `symlink()` (file links, dangling, relative/`..` targets: symbolic link only), `isLink()` (true for symbolic links and junctions), `JunctionCleanup` (JUnit extension, removes junctions before `@TempDir` cleanup), `outsideArea()` (sibling folder with `marker.txt`), `markerIntact()` |

Notes:
- Containment is two step: lexical (`normalize()` + `Path.startsWith`, component based, never string prefix), then `toRealPath()` of the candidate (or of its deepest existing ancestor, a dangling link is judged on where it points) against the `toRealPath()` of the base folder. Any failure is a rejection (fail closed). A `File` that still contains `..` is rejected by `checkParentFile`.
- `resolveInside` returns the normalized file (what is checked is what is used), so `/link/../x.txt` becomes `x.txt` inside the folder instead of being resolved by the OS through the link.
- Recursive `deleteFolder`/`copyFolder` on a remote folder check every element (a link in a sub folder can point out); `deleteFolder` checks a whole level before deleting anything in it.
- Link helpers: tests that link a DIRECTORY use `SymlinkSupport.directoryLink(link, target)`: a symbolic link when possible, otherwise on Windows a directory junction (`cmd /c mklink /J`, needs no privilege, absolute target). Whether symbolic links work is decided once by a locale independent probe; after a successful probe every failure of a real link creation is a real error (not a skip). File links, dangling links and relative/`..` targets can only be symbolic links (`SymlinkSupport.symlink`) and fail on a machine without the privilege. NIO does not report junctions as symbolic links: use `SymlinkSupport.isLink(path)`. Test classes that create junctions carry `@ExtendWith(SymlinkSupport.JunctionCleanup.class)`, which deletes the junction itself (never its target) before the @TempDir cleanup, so the cleanup can't follow it and lose the outside marker.
- No skipping: when neither a symbolic link nor (directories, Windows) a junction can be created, the test fails with the reason (no `Assumptions`). On a Windows machine without the privilege the directory link tests run through junctions; the file/dangling/relative-target link tests (11 in 3 classes: 7 in `FilePluginUtilsTest`, 3 in `FileProviderWebClientTest`, 1 in `RemoteFileTest`) need developer mode or an elevated shell.
- `deleteFolder` on a remote folder that contains a link pointing INSIDE the folder follows that link (File.isDirectory follows it): the content of the target is deleted, then the link; the target folder itself stays. This is the pre-existing behaviour, a link that points inside can't escape; `deleteFolderOfARemoteFolderWithAnInsideLinkAlsoEmptiesTheInsideTargetAndRemovesTheLink` pins it.
- The link loop test (`a -> b`, `b -> a`) covers the MAX_LINK_DEPTH fail closed branch (symbolic links only, a junction needs an existing target). A resolution IOException other than a missing base can't be provoked deterministically with plain files (needs a file system fault), so only the missing base is tested.
- Known residual (TOCTOU): check and use are separate steps, a link created or swapped in between can still escape. Not closable with java.io / java.nio.file path checks alone.
- Rename/delete judge a final symlink component on its real target (outside: rejected, inside: allowed, the link itself is deleted/renamed).
- No network, no sleeps, real files in `@TempDir` only (the outside area is a sibling folder of the server folder inside the same `@TempDir`).

### SVY-22031 — REST CORS allowed origins, PDF action_id/token, overrideTemplateLocation allow list, AMQP hostname warning, servoy.ks removed

Covers five hardening items (spec `docs/SVY-22031-extensions-security-review-hardening.spec.md`): `rest_ws_allowed_origins` (`RestWSServlet.resolveCors`, `RestWSPlugin.getAllowedOrigins`), the strict `action_id` and optional `action_token` of `PDFServlet`, the `overrideTemplateLocation` allow list (`pdf_forms_plugin_allowed_template_locations`), the AMQP warning for TLS without host name verification, and the removal of the `servoy.ks` deserialization (`HttpClient.createDefaultSSLContext()`).

| Test class | Type | Covers |
|-----------|------|--------|
| `RestWSServletCorsTest` | Plain JUnit 6 + Mockito, real servlet and plugin (setup as `RestWSServletTest`) | `resolveCors` table (explicit, `*`, mixed, no match, no Origin, case-insensitive, lookalike host suffix, scheme/port difference, empty list); setting parsing and default `*`, description; servlet headers: default with Origin (`*`, no credentials, no Vary), without Origin (none), preflight with `Access-Control-Request-Headers: Authorization`, listed origin (echo + credentials + Vary), not listed with and without `*`, lookalike host (request still served) |
| `PDFServletActionIdTest` | Plain JUnit 6 | `parseActionId` table, `tokenMatches` |
| `PDFServletTemplateLocationTest` | Plain JUnit 6 | `isTemplateLocationAllowed` (own targets with an empty setting, path boundary, lookalikes, `file:` only when listed, whitespace/control, backslash, `.`/`..` segments, `%2e/%2f/%5c`, query/fragment not refused), `parseAllowedTemplateLocations`, `boundedForLog` (replace before the cut) |
| `PDFServletTest` (extended, nested classes) | Plain JUnit 6 + Mockito | invalid ids (GET, POST parameter, FDF field) never reach the database, parameters are used (prepared statement verify), token enforced only with the column and a non-null row value (GET and POST, missing/wrong/correct), column lookup once, a failed lookup is retried, token in the generated form only when the row has one, token not stored as a value, no DDL, servlet refusal of a foreign override (400, fixed page, value not echoed, no update) |
| `DataNotifyBroadCasterHostnameVerificationTest` | Plain JUnit 6 + fakes | `shouldWarnAboutHostnameVerification` truth table, warning texts, setting description, through the real `initialize()` (keystore / tlsprotocols only; unset/false/true): `enableHostnameVerification` only for `true`, the warning seam is called |
| `HttpClientDefaultContextTest` | Plain JUnit 6 | a serialized marker written as `<user.home>/.servoy/servoy.ks` (`@TempDir` as `user.home`, restored, `@ResourceLock`) is never deserialized while the context of `createDefaultSSLContext()` validates a server certificate: an in-memory `SSLEngine` handshake (ByteBuffers, no sockets) against a server with an embedded self-signed PKCS12 certificate fails with a `CertificateException` cause, and the marker stays unread (the removed trust strategy read `servoy.ks` lazily during that validation) |

Notes:
- The `Debug.warn` output cannot be observed in a unit test. The log-injection proof is the direct test of `PDFServlet.boundedForLog` (CR/LF/tab/U+2028/U+2029/U+0085 replaced by `?` before the cut to 200 characters), and the AMQP warning is tested through its seams (`getHostnameVerificationWarning`, the `warnAboutHostnameVerification` call recorded by a plugin subclass).
- `parseActionId` trims, so `"12 "` is the valid id 12. A value with a sign, exponent, non-ASCII digit or more than an int is 0.
- The Rabbit client calls `enableHostnameVerification()` itself in `useSslProtocol`; the AMQP test counts only calls made directly by the plugin.
- The `pdf_actions` table is never altered or created by the plugin (tests assert no `ALTER`/`CREATE`).

Behaviour changes (release notes):
- **REST web service plugin:** cross-origin responses no longer combine the echoed request origin with `Access-Control-Allow-Credentials: true`. The new setting `rest_ws_allowed_origins` (comma separated origins, default `*`) controls this. With the default, the response is `Access-Control-Allow-Origin: *` without credentials: browser clients that send an explicit `Authorization` header keep working, but cross-origin requests that rely on cookies or on credentials cached by the browser stop working. Requests without an `Origin` header (non-browser clients) no longer get any `Access-Control-*` header. List the origins of such clients in `rest_ws_allowed_origins` (for example `https://app.example.com`) to get the previous behaviour for them.
- **PDF forms plugin (action token):** if the `pdf_actions` table has an `action_token` column, an action whose row has a non-null token is only served and accepted when the request carries that token (parameter `action_token`). The plugin does not create the column or the tokens: the solution must create the token with the action row and add it to the link. Actions without a token behave as before.
- **PDF forms plugin (overrideTemplateLocation):** the request parameter `overrideTemplateLocation` is off for foreign urls unless they are listed. It is accepted when it points to the generated template url, to `pdf_forms_plugin_template_location` or to this server's `/pdf_forms/` url, or when it starts with a prefix listed in the new setting `pdf_forms_plugin_allowed_template_locations` (comma separated url prefixes, empty by default). Any other value is refused with HTTP 400, and the server log has a warning that names the setting and the value. Solutions or links that pass another template url must add its prefix to `pdf_forms_plugin_allowed_template_locations`.
- **HTTP plugin:** the per-user certificate file `servoy.ks` (written by the removed smart client certificate dialog) is no longer read. Servers and clients trust the certificates of the default Java trust store; to trust an additional certificate, import it in the Java `cacerts` store, or use the plugin's certificate configuration.

> The spec-driven-development pipeline this repo uses records its per-repo context in
> `.opencode/sdd/project-context-java.md` (Java variant). Keep it in sync with this file.

---

## 7. Jira API

For anything Jira — reading, creating, updating, commenting, linking, searching (JQL), assigning
or transitioning issues — load the **`servoy-jira`** skill (global opencode skill) and follow its
instructions. It holds the connection details (base URL, `ATLASSIAN_AUTH_BASIC` auth), the
per-OS command recipes and the ADF templates. Always load the skill first rather than
hand-rolling the REST calls.
