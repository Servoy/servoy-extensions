# Triage Report ÔÇö SVY-22031

**Subject:** Extensions: review REST web service CORS, PDF forms servlet action ids and AMQP hostname verification default

**Verdict:** PROCEED

Four of the five items need a code change. Items 1 and 4 also need a compatibility decision from a human. Item 4 is documented behaviour and only needs a log warning. See the per-item verdicts below.

## Reported problem

A code audit (run 52763660674) listed five items that need a decision or compatibility check. The Jira description is the only source. There are no comments, links or attachments. Fix versions are 2026.12 (master), 2024.3.13 LTS, 2025.3.8 LTS and 2026.3.3 LTS.

1. `RestWSServlet.service` echoes the request `Origin` in `Access-Control-Allow-Origin` together with `Access-Control-Allow-Credentials: true` (CWE-942).
2. `PDFServlet` takes `action_id` from the request, and the ids are sequential. Another action's values could be overwritten (CWE-639). The reporter asks how far the `closed` flag and the "Security violation" branch protect.
3. `PDFServlet` uses the `overrideTemplateLocation` request parameter unvalidated as the template location in the FDF (CWE-601 / CWE-73).
4. `DataNotifyBroadCaster` enables AMQP hostname verification only when `amqpbroadcaster.hostnameverification=true`, default false (CWE-297).
5. `AllowedCertTrustStrategy` deserializes `~/<client dir>/servoy.ks` without an `ObjectInputFilter` (CWE-502).

The ticket proposes: an allowed-origins setting (1), a check of the existing protections (2), restricting to the known template url or an allow list (3), documentation plus a log warning (4), and an allow-list filter like `BroadcastObjectInputFilter` (5).

## Root-cause assessment

Line numbers refer to master. The other lines are listed in the branch table.

### Item 1: REST CORS. REAL, conditional impact. PROCEED, needs a compatibility decision.

- `RestWSServlet.java` lines 216-218 set `Access-Control-Allow-Origin` to the `Origin` header (`*` when absent) and `Access-Control-Allow-Credentials: true`. `Access-Control-Allow-Headers` echoes `Access-Control-Request-Headers`. `Access-Control-Allow-Methods` is fixed.
- It is deliberate. Credentials was added in d5188731 (2018) and the Origin echo in 0db39796 (2021). Solutions with browser front ends depend on it. `*` combined with credentials would be rejected by browsers, which is why the echo exists.
- Authentication is the `Authorization: Basic` header only (`checkAuthorization`, line 898 onwards). No session cookie authenticates the request. The cookies the servlet reads (line 1204) are only user-property cookies, not credentials.
- Impact:
  - If no `ws_authenticate` method and no authorized groups are configured (line 905), the service is open to anyone and CORS adds nothing.
  - If Basic auth is required, a foreign site cannot read the password. It can still send credentialed requests when the browser has cached Basic credentials for that host, and in that case it can read the responses (CWE-942).
  - The ticket's "depends on cookies or cached Basic auth" matches the code: only cached Basic auth applies.

### Item 2: PDF action ids. REAL, and the existing protection is weaker than assumed. PROCEED, needs a design decision.

- Write path, `pdf_process_data`: `PDFServlet.java` lines 430-473. The `action_id` comes from the request parameter or from the FDF field `servoy_action_id`. The queries are parameterized. There is no authentication or session binding: the id is the only capability, and nothing ties it to the user who got the form.
- The `closed` flag protects only after the first successful submit: `closed = 1` is written at line 586, and a later submit gets the "Security violation" page (line 595). So each EDIT action can be written once by whoever submits first, which can be an id-guesser rather than the intended user. After that it is refused.
- Read path, `pdf_form` (GET): lines 132-148 return the stored form values as FDF/XDP for any `action_id` with `closed == 0`. The ticket only mentions the write, but this is an information-disclosure path with the same cause. The id is concatenated into the SQL string (line 140), but it is an `int` from `Utils.getAsInteger`, so it is not injectable.
- Gap in the `closed` protection: it is only set by `pdf_process_data`. For a non-EDIT action (`action_type != EDIT`) the generated form has no submit button (line 220-252). An attacker can still post to `pdf_process_data` with that id. If such actions are never closed elsewhere, they stay writable and readable indefinitely.
  - The actions are created by the solution through the `pdf_actions` table, outside this repo, so I could not verify whether VIEW actions are closed by other code. Needs confirmation by the author of the pdf system or a test against a real `pdf_actions` table.
- Mitigation options sit in the database schema (a random token column on `pdf_actions`), which is user-created. A compatible change has to work without that column.

### Item 3: overrideTemplateLocation. REAL, low impact. PROCEED.

- `PDFServlet.java` line 201, unchanged since 50e7006b (2011, Jan Blok). It is used only in the GET `pdf_form` branch, and only after an open `action_id` was found.
- The value goes into `outputFDF.SetFile(templateLocation)` (line 217) for FDF, or the `href` of the XDP `<pdf>` element (line 298, HTML-escaped). It is not a server-side fetch (no SSRF/file read on the server) and not an HTML response. The risk is the client: a crafted link opens the user's PDF reader on an attacker-chosen PDF (open redirect / phishing, CWE-601). A `file:` URL could point at a local path of the user.
- The parameter is an intentional override (the generic template location setting `genericTemplateLocation` exists for the same purpose, lines 205-213). Whether any customer solution still uses the override is unknown.
- Exposure requires a valid open `action_id` (see item 2), so fixing item 2 reduces this one too.

### Item 4: AMQP hostname verification. DOCUMENTED, not a code bug. Only a warning is needed. PROCEED (small).

- `DataNotifyBroadCaster.java` lines 232 and 260: `enableHostnameVerification()` only when `amqpbroadcaster.hostnameverification=true`, default `"false"`. It is documented in `getRequiredPropertyNames()` (line 682, "default false"). `amqpbroadcaster.tlsprotocols` text also warns "Without a keystore this will not verify the certificates" (line 681).
- Two cases:
  - Keystore configured (line 212-235): `ctx.init(kmf.getKeyManagers(), null, null)` uses the default trust managers, so the chain is validated and only the hostname check is missing.
  - `tlsprotocols` only, no keystore (line 252-263): RabbitMQ `useSslProtocol(String)` uses a trust-everything manager, so there is no certificate validation at all. Enabling hostname verification there does not make it safe either.
- The default cannot change to `true` without breaking existing setups, as the ticket says. The code already logs a warning for the no-keystore case (line 256) but nothing when verification is off with a keystore.
- Recommended: log a `Debug.warn` when TLS is enabled and `hostnameverification` is not true, and extend the setting description. Keep the default.

### Item 5: servoy.ks deserialization. REAL as a hardening gap, low exploitability. PROCEED.

- `AllowedCertTrustStrategy.java` lines 73-74: `new ObjectInputStream(...).readObject()` on `<user.home>/<CLIENT_LOCAL_DIR>servoy.ks`, with no filter. The file is only read if it exists.
- The attacker needs write access to the home directory of the account running the server or client. That user can usually run code already, so the practical gain is limited (and a malicious `servoy.ks` could also simply list attacker certificates as trusted).
- The object graph is small: `CertificatesHolder` (`Serializable`, one `List<X509Certificate[]>`), so an exact-name allow list is cheap: `CertificatesHolder`, `java.util.ArrayList`, `[Ljava.security.cert.X509Certificate;`, `java.security.cert.Certificate$CertificateRep` (the serial form of `X509Certificate`) and the primitives/`byte[]`/`String` it carries. The exact names must be confirmed with a round trip test, as was done for SVY-21887.
- `servoy.ks` is written only by `CertificatesHolder`/trust strategy users; no other writer exists in this repo (grep for `servoy.ks`: only this class). The writer is probably in the Servoy client code (core checkout), which I could not check. If another class (not on the allow list) is also stored there, the filter would break loading, so that needs a check before the change.

## Ticket premise check

- The ticket proposes solutions that hold up: a setting for CORS (1), an allow list for the template (3), warning plus docs for the hostname default (4), and an allow-list filter for the key store (5).
- Item 2 has no concrete proposal. The investigation shows the `closed` flag is not a sufficient protection: it limits writes to one per action but does not authenticate the writer, and it does not cover reads.
- Item 4 is intended, documented behaviour. The only real change is the log warning.

## Approaches considered

1. **Per-item hardening with compatible defaults** (recommended)
   - 1: setting `restws.allowedorigins` (or similar), empty by default = current behaviour; when set, echo the origin only if it matches, and omit credentials otherwise. Pro: no break. Con: unsafe by default.
   - 2: add an optional random token to the action (an extra nullable column, checked when present), or an unguessable id. Con: schema change on a user-created table.
   - 3: allow only `overrideTemplateLocation` values that match the generated template url, the generic location prefix, or a new allow-list setting.
   - 4: warning in the log only.
   - 5: exact-name `ObjectInputFilter`, failing closed to an empty holder with a logged error.
2. **Safe-by-default change** for items 1 and 3: Pro: closes the hole. Con: breaks front ends and solutions on LTS branches, which is not acceptable on 2024.3, 2025.3 and 2026.3 and needs a release note on master.
3. **Split the case**: items 4 and 5 are small and safe and can go to all branches now. Items 1, 2 and 3 need a decision first.
4. **No code change.** Pro: no risk of breaking customers. Con: items 3 and 5 are cheap to fix, item 4's warning costs nothing, and item 1 stays open. Honest only for item 4's default value, which should stay `false`.

## Recommendation

PROCEED with approach 1, in this order:

| Item | Verdict | Change |
|------|---------|--------|
| 4 | PROCEED (small) | Log warning when TLS is on and hostname verification is off, extend the setting description. Keep default false. |
| 5 | PROCEED | Exact-name allow list filter. Confirm the exact class names by a round trip with real certificates. |
| 3 | PROCEED | Validate `overrideTemplateLocation` against the known template url / generic location / new allow-list setting. Decide what to do with values not on it (ignore or refuse). |
| 1 | PROCEED, human decision | Allowed-origins setting. Decision needed: keep today's behaviour as default (recommended on LTS) or change the default on master only. |
| 2 | PROCEED, human decision | Decision needed: accept a token column or a signed action id. Also confirm whether non-EDIT actions are ever closed. |

Questions for a human (decisions, not blockers for items 3-5):
- Item 1: is the default behaviour allowed to change on master (2026.12) with a release note?
- Item 2: is a change to the `pdf_actions` schema acceptable, and how are VIEW actions closed today?
- Item 3: is the `overrideTemplateLocation` parameter used by customers?

## Git history findings

- Item 1: Origin echo 0db39796 (Rob Gansevles, 2021-12-17), credentials header d5188731 (2018-03-30). Intentional.
- Item 3: line unchanged since 50e7006b (Jan Blok, 2011-08-17). Intentional override feature.
- Items 4 and 5: blame points to f2db3cc5 (Johan Compagner, 2026-06-06) on master, which is a later change to the file and not the introduction. The behaviour is older. The same code exists in the three LTS checkouts.
- Item 2: the `closed` logic is old and has had later edits only (the SVY-21859 XXE hardening touched this file, not the id handling).
- `BroadcastObjectInputFilter` (SVY-21887) exists only on master and `lts_2026` (the 2024 and 2025 checkouts have no such class), so the model for item 5 is not available there and would have to be backported or written fresh.

## Existence per branch

I read the checkouts only. Items exist on all four lines, with the same logic. The code differs only in line numbers and the available filter model.

| Item | master | lts_2026 (D:\git\servoy_2026.03) | lts_2025 (D:\git\servoy_lts_latest) | lts_2024 (D:\git\servoy_201903) |
|------|--------|-----------------------------------|--------------------------------------|----------------------------------|
| 1 CORS | yes, `RestWSServlet` 216-218 | yes, 216-218 | yes, 210-212 | yes, 210-212 |
| 2 action_id | yes, 132/430 | yes, 132/430 | yes, 133/431 | yes, 133/431 |
| 3 overrideTemplateLocation | yes, 201 | yes, 201 | yes, 202 | yes, 202 |
| 4 hostname verification | yes, 232/260 | yes, 232/260 | yes, 167/195 | yes, 149/177 |
| 5 servoy.ks | yes, 73-74 | yes, 73-74 | yes, 76-77 | yes, 76-77 |
| `BroadcastObjectInputFilter` present | yes | yes | no | no |

On 2024 and 2025 the test layout also differs (2024 may still have a separate test project), so tests for the fixes need to be placed according to each branch.
