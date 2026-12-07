# Triage Report — SVY-21859

**Subject:** XmlReader plugin is vulnerable to XXE (external entities are resolved)

**Verdict:** PROCEED

## Reported problem
`plugins.XmlReader` parses XML with a default `DocumentBuilderFactory`. DOCTYPE declarations and external entities are resolved. A solution that passes untrusted XML to the plugin can be made to:
- read local files of the server/client (XXE),
- make outbound requests (SSRF),
- hit entity-expansion DoS (billion laughs).

The reporter reproduced it on JDK 25 with `<!DOCTYPE r [<!ENTITY x SYSTEM "file:///...">]><r>&x;</r>`. The file content came back as the root text value.

A comment from Laurian Vostinar (2026-11-26) reports the same pattern in `PDFServlet.doPost` (pdf_forms plugin). That endpoint is `/servoy-service/pdf_forms/pdf_process_data`. It needs no authentication, only a valid open `action_id`.

## Root-cause assessment
The problem is in this repo's code, not in a dependency or in user misuse. I confirmed all of it by reading the source.

- `com.servoy.extensions/src/com/servoy/extensions/plugins/xmlreader/XmlReaderProvider.java`
  - `js_readXmlDocumentFromString` (line 99) calls `DocumentBuilderFactory.newInstance()` with no hardening, then `parse(new InputSource(new StringReader(...)))` (line 103).
  - `js_readXmlDocument(Object)` (line 138) does the same and calls `parse(file)` (line 142). It is deprecated, and `readXmlDocumentFromFile` goes through the same path according to the ticket.
- `com.servoy.extensions/src/com/servoy/extensions/plugins/pdf_forms/servlets/PDFServlet.java` (line 489)
  - The unhardened factory parses `baos.toByteArray()`, the raw POST body. This branch runs when the body is not a valid FDF (`FdfInput == null`).
  - This is the more exposed instance. It is remotely reachable without a login, so it is a real XXE/SSRF, not only a risk for solutions that pass untrusted data.

I grepped all of `com.servoy.extensions/src` for other XML parsers: `DocumentBuilderFactory`, `SAXParserFactory`, `XMLInputFactory`, `TransformerFactory`, `SAXBuilder`, `XMLReader`, `SchemaFactory`, `XPath`, `Unmarshaller`, `.parse(`. These are the only 3 unhardened parse sites, 2 in XmlReader and 1 in PDFServlet. The only other `.parse(` hit is `URLEncodedUtils.parse` in `RestWSServlet`, which is not XML.

The ticket also mentions servoy-client. That is outside this repo and I did not check it.

## Ticket premise check
The premise holds. The default JAXP factory resolves external entities and DTDs unless it is configured otherwise, so the bug is real.

Notes on the proposed fix:
- All the proposed settings are standard Xerces/JAXP features, and the JDK's built-in parser supports them. `disallow-doctype-decl=true` alone blocks XXE and billion-laughs. The other features are defence in depth.
- Not every feature is portable. `setFeature(...)` throws `ParserConfigurationException` if the parser does not know it. A helper should therefore fail closed. If the main feature cannot be set, it should not silently fall back to an unhardened parser.
- `setExpandEntityReferences(false)` is effectively redundant once DOCTYPE is disallowed.
- Parse failures are already caught and logged (`Debug.error`), and the method returns `null`. A rejected DOCTYPE will therefore surface as `null` plus a log line, not as an exception to the solution. That matches existing behaviour for malformed XML.
- The ticket's "Decision needed" items are listed under the recommendation below.
- The ticket's scope covers only XmlReader, but its own comment widens it to PDFServlet. The fix should include both, with one shared helper.

## Approaches considered
1. Block DOCTYPE entirely (`disallow-doctype-decl=true`) plus the other hardening features and `FEATURE_SECURE_PROCESSING`, in one shared helper used by XmlReader and PDFServlet.
   - Pros:
     - Strongest protection: it stops XXE, SSRF and entity-expansion DoS.
     - Simple, one code path, easy to unit test.
     - Matches the OWASP recommendation.
   - Cons:
     - It breaks documents that carry a harmless internal DTD or DOCTYPE (they now return `null`).
     - It is a behaviour change for existing solutions.
2. Allow DOCTYPE but disable external general and parameter entities and external DTD loading, with secure processing on.
   - Pros: it keeps documents with a plain `<!DOCTYPE ...>` or an internal subset working.
   - Cons:
     - It is a weaker guarantee. It depends on the parser honouring every feature, and the JDK's default entity limits are the only protection against billion laughs.
     - Behaviour differs between JAXP implementations if a different parser is on the classpath.
     - There are more settings to test.
3. Approach 1 plus a server or admin property that re-allows DOCTYPE (approach 2 mode) for solutions that need it.
   - Pros: secure by default, with an escape hatch for legacy solutions.
   - Cons:
     - More code and a new documented setting.
     - A way to turn the protection off, which weakens the fix.
     - It adds a decision for every deployment.
4. No code change.
   - Pros: no compatibility risk.
   - Cons: not acceptable, because the vulnerability is confirmed. The PDFServlet endpoint is reachable without authentication.

## Recommendation
PROCEED with approach 1: a shared hardening helper, applied to both XmlReader methods and to `PDFServlet`.

- One package-visible or public static helper, for example `newSecureDocumentBuilderFactory()`, with the settings from the ticket.
- Use the helper in `js_readXmlDocumentFromString`, `js_readXmlDocument`, and `PDFServlet.doPost` (line 489).
- If any security feature cannot be set, fail closed. Treat it as a parse error and return `null` / log, as the code does today. Do not fall back to a default factory.
- Keep the other behaviour unchanged. XML without a DOCTYPE parses exactly as before, and error handling stays "log and return `null`".

Answers to the ticket's open questions, as a recommendation. These are for the human to confirm:
- Decision 1 (DOCTYPE): block DOCTYPE entirely. A DTD-based XML feature is not documented for this plugin, and the plugin only reads nodes.
- Decision 2 (configurable): no configuration, so there is no way to turn the protection off. Revisit only if a customer reports a real DTD use case.
- Decision 3 (other XML parsing): done for `servoy-extensions`. The `servoy-client` check is a separate case against that repo.

Tests, per the ticket and AGENTS.md rules (JUnit 6, no network, `@TempDir`):
- `test/com/servoy/extensions/plugins/xmlreader/` already exists, so add the XXE cases there. Use a temp file as the entity target and assert its content is not returned, for both the string and file paths.
- Add a test for a normal document without a DOCTYPE, and one for an entity-expansion document.
- For `PDFServlet`, extend the existing tests in `test/.../pdf_forms`, or test the shared helper directly.

## Git history findings
- `XmlReaderProvider`: the parse code at lines 99 and 138 was introduced in `afbf3e7f` by Jan Blok in 2010 (the plugin's original code), and was never hardened. The only recent change is `260c26df` (SVY-21823, Laurian Vostinar, 2026-11-24), which added the null check on `argument`. It does not touch parser configuration.
- `PDFServlet`: I did not run `git blame` on lines 489-491. It looks like the same long-standing pattern, and I did not verify when it was introduced.
- No dependency or JDK bump is involved. This is not a regression, it is a latent default-configuration problem. The ticket's JDK 25 repro is consistent with the JDK default behaviour.
- No earlier spec for this key exists in `docs/`.
