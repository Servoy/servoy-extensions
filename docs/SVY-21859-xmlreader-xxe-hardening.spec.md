# Spec: SVY-21859 — XmlReader plugin is vulnerable to XXE (external entities are resolved)

## 1. Goal
Stop XML External Entity (XXE), SSRF and entity-expansion (billion laughs) attacks in the two places this repo parses XML with an unhardened `DocumentBuilderFactory`: the `XmlReader` plugin (`readXmlDocumentFromString`, `readXmlDocumentFromFile`, deprecated `readXmlDocument`) and `PDFServlet.doPost` (pdf_forms). A DOCTYPE declaration is still accepted and parsed, but it is made inert at parser level (no external DTD, no external entities, no file or network access). Documents with or without a DOCTYPE parse as before (see the Revision note at the end).

## 2. Background

### 2.1 Current behaviour
- `com.servoy.extensions/src/com/servoy/extensions/plugins/xmlreader/XmlReaderProvider.java`
  - `js_readXmlDocumentFromString` (line ~99) and `js_readXmlDocument` (line ~138) call `DocumentBuilderFactory.newInstance()` with no configuration. `js_readXmlDocumentFromFile` delegates to `js_readXmlDocument`.
  - Parse errors are caught (`catch (Exception e) { Debug.error(e); }`) and the method returns `null`.
- `com.servoy.extensions/src/com/servoy/extensions/plugins/pdf_forms/servlets/PDFServlet.java` `doPost` (line ~489)
  - When the POST body is not a valid FDF (`FdfInput == null`), the raw body (`baos.toByteArray()`) is parsed with an unhardened factory. The endpoint `/servoy-service/pdf_forms/pdf_process_data` needs no login, only an open `action_id`, so this is remotely exploitable.
  - Exceptions are caught by the outer `catch (Exception e) { Debug.error(e); }` (line ~637), so a parse failure is logged and nothing is stored. This stays unchanged.
- A full grep of `com.servoy.extensions/src` found no other XML parse sites (`SAXParserFactory`, `XMLInputFactory`, `TransformerFactory`, `SAXBuilder`, `XMLReader`, `SchemaFactory`, `XPath`, `Unmarshaller` were all checked in triage). `servoy-client` is out of scope (separate case).

### 2.2 Git history (from triage)
The XmlReader parse code dates from 2010 (`afbf3e7f`) and was never hardened. The latest change (`260c26df`, SVY-21823) only added a null check. PDFServlet line 489 was not blamed, but it is the same long-standing pattern. This is a latent default-configuration problem, not a regression. No earlier spec for this key exists.

### 2.3 Packaging constraint (decides where the helper lives)
`com.servoy.extensions/pom.xml` builds one jar per plugin directory (`makejar srcdir="xmlreader"`, `makejar srcdir="pdf_forms"`). Each jar only contains `com/servoy/extensions/plugins/<srcdir>/**`. A helper in a third package would not be in either jar. Making `pdf_forms` depend on the `xmlreader` jar would add a new cross-jar dependency to a jar that is distributed in its own folder (`adobe_pdf_forms`). To keep each jar self-contained, the hardening helper is a small identical class in each of the two plugin packages. The shared logic is tiny and the tests check both copies the same way.

### 2.4 Approved approach (triage approach 1)
Defence-in-depth parser features that make a DOCTYPE inert, fail closed, no configuration switch. (Original approach blocked DOCTYPE entirely, revised, see the Revision note.)

## 3. Design

### 3.1 Helper
Add a package-private final class with a static factory method, one in each package:
- `com.servoy.extensions.plugins.xmlreader.SecureXml`
- `com.servoy.extensions.plugins.pdf_forms.servlets.SecureXml`

Each has:

```java
static DocumentBuilderFactory newSecureDocumentBuilderFactory() throws ParserConfigurationException
```

It creates `DocumentBuilderFactory.newInstance()` and configures it with:
- `disallow-doctype-decl` is NOT set (a DOCTYPE is accepted, see the Revision note).
- `factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true)`
- `factory.setFeature("http://xml.org/sax/features/external-general-entities", false)`
- `factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false)`
- `factory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false)`
- `factory.setXIncludeAware(false)`
- `setExpandEntityReferences` is left at the JDK default (true): internal entities behave as before, expansion is bounded by the secure processing limits.
- `factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "")` and `ACCESS_EXTERNAL_SCHEMA` `""` only inside a try that ignores `IllegalArgumentException` (JAXP property, not supported by every implementation). These are extra, not required.

Fail closed:
- Every `setFeature` call listed above (the four required features, all except the two `setAttribute` calls) must succeed. If any throws `ParserConfigurationException`, the exception propagates. The helper never catches it and never returns a partially configured or default factory.
- Callers keep their existing try/catch, so a failure is logged and the method returns `null` (XmlReader) or is logged by the outer catch (PDFServlet), as with malformed XML today.
- No setting, system property or flag turns the protection off.

A second method `static DocumentBuilder newSecureDocumentBuilder() throws ParserConfigurationException` returns `newSecureDocumentBuilderFactory().newDocumentBuilder()` with an `EntityResolver` (`EMPTY_RESOLVER`) that answers every external reference with empty content (a factory cannot carry a resolver). `XmlReaderProvider` and `PDFServlet` use this method.

The class carries a comment explaining that the XmlReader and pdf_forms jars are separate, which is why it exists twice, and that both copies must be kept identical. Add the AGPL header copied from an existing file in the same package.

### 3.2 XmlReaderProvider
- In `js_readXmlDocumentFromString` and `js_readXmlDocument`, replace `DocumentBuilderFactory.newInstance()` with `SecureXml.newSecureDocumentBuilder()`. Move the call inside the existing `try` block, since it throws `ParserConfigurationException`. Remove the now unused local variable declaration outside the try.
- Everything else (null checks, `argument.trim()`, `readDoc`, `Debug.error(e)`, `return null`) stays the same.
- A document with a DOCTYPE is parsed and returns its nodes (as before the hardening, the DOCTYPE shows up as a first node of type UNKNOWN). The DOCTYPE is inert.

### 3.3 PDFServlet
- At line ~489 use `SecureXml.newSecureDocumentBuilder()` instead of `DocumentBuilderFactory.newInstance().newDocumentBuilder()`. The surrounding code already allows checked exceptions through the outer try/catch.
- Remove the `DocumentBuilderFactory` import if it is no longer used.
- The XFA submission path (`<xdp><form>...</form></xdp>`, with or without an XML declaration) keeps working. A plain DOCTYPE in an XFA submission is also still read.
- Behaviour on a document that fails to parse: the exception is logged by the outer catch and no values are stored. Nothing is echoed to the client, so no entity content can leak. The response stays as it is today for any other parse error.

### 3.4 Behaviour change to document
None for DOCTYPE: documents with a DOCTYPE keep parsing. Observed behaviour (JDK parser): an external general entity reference `&x;` (SYSTEM file) is skipped, never resolved, the file content is not in the result; an entity of an external DTD stays undefined/skipped, the DTD is not loaded; internal entities are still expanded; a billion-laughs document exceeds the secure processing limit and gives a parse error (`null`); an undefined entity without DTD is an error as before.

## 4. Implementation plan
1. Create `com.servoy.extensions/src/com/servoy/extensions/plugins/xmlreader/SecureXml.java` (section 3.1).
2. Create `com.servoy.extensions/src/com/servoy/extensions/plugins/pdf_forms/servlets/SecureXml.java` (identical logic, package changed).
3. Update `XmlReaderProvider.java`: both parse methods use the helper inside the `try`. Remove the unused `DocumentBuilderFactory` import if applicable.
4. Update `PDFServlet.java` line ~489 to use the helper. Clean up imports.
5. Add tests (section 5). Use Eclipse MCP (`getCompilationErrors` for project `com.servoy.extensions`, then `runJUnitTests` with `junitVersion: "6"`) to verify.
6. Commit message: `SVY-21859 Harden XML parsing against XXE in XmlReader and pdf_forms [ai]` with the `Co-Authored-By: opencode <noreply@opencode.ai>` trailer.

### Tests (JUnit 6, no network, `@TempDir`, same package as the code under test)
- `test/com/servoy/extensions/plugins/xmlreader/XmlReaderProviderTest.java` (extend; it already has a `@TempDir`):
  - `externalEntityInStringIsNotResolved`: write a secret file in the temp dir, parse `<!DOCTYPE r [<!ENTITY x SYSTEM "file:///<tempfile>">]><r>&x;</r>`, assert the result is `null` and that the secret text appears nowhere in the result.
  - `externalEntityInFileIsNotResolved`: same through `readXmlDocumentFromFile` (File and path string) and the deprecated `readXmlDocument`.
  - `parameterEntityAndExternalDtdAreNotLoaded`: a DOCTYPE with `SYSTEM "file:///<tempfile>"` DTD (defining an entity whose value is the secret) and a parameter entity: the secret never appears in the result, the document itself is still read. No network URL is used. Use a local file URL only.
  - `entityExpansionBombReturnsNull`: a small billion-laughs document (nested internal entities, a few levels) returns `null` quickly (over the secure processing limit).
  - `aPlainDoctypeIsParsed`, `anInternalSubsetDoctypeIsParsed`, `anInternalEntityIsStillExpanded`, `anXhtmlDoctypeIsParsedWithoutLoadingTheDtd` (unreachable DTD url), `anXhtmlDoctypeWithTheRealW3cUrlIsParsed`, `aDoctypeInAFileIsParsed`, `externalDtdWithoutReferencesStillParses`: a DOCTYPE is parsed and the real node names/text are returned.
  - Regression: the existing tests for documents without DOCTYPE (strings, files, comments, whitespace) must stay green.
- `test/com/servoy/extensions/plugins/xmlreader/SecureXmlParityTest.java` (new): ONE parameterized test that runs the same cases against BOTH copies of the helper (`com.servoy.extensions.plugins.xmlreader.SecureXml` and `com.servoy.extensions.plugins.pdf_forms.servlets.SecureXml`), so the two copies cannot drift apart. The class is package-private, so the test loads each copy by name and invokes `newSecureDocumentBuilderFactory` reflectively (`setAccessible(true)`). Cases per copy: a DOCTYPE parses (no `SAXParseException`) and `disallow-doctype-decl` reads back false; an external DTD is not loaded; the builder's `EMPTY_RESOLVER` returns empty content; an undefined entity without DTD is an error; a plain document parses; `isExpandEntityReferences()` is the default (true) and `isXIncludeAware()` is false; an XInclude directive is not processed; an external entity pointing to a `@TempDir` file is not resolved (secret never in the tree). One extra test asserts both copies expose the same feature settings (read back with `getFeature`/`isXIncludeAware`).
- Encoding regression (in `XmlReaderProviderTest`): the encoding comes from the XML declaration (`<?xml version="1.0" encoding="..."?>`) or a BOM, not from the DOCTYPE, so it is unaffected by the DOCTYPE handling. Add tests that a file with `encoding="ISO-8859-1"` containing non-ASCII characters (written as ISO-8859-1 bytes), a UTF-8 file with BOM, and a UTF-16 file all still parse to the right text through `readXmlDocumentFromFile`, plus a string with an XML declaration through `readXmlDocumentFromString`.
- `test/com/servoy/extensions/plugins/pdf_forms/servlets/PDFServletTest.java` (extend, using the existing `openAction`/`post` helpers like `anXfaSubmissionIsReadAsXml`): post an XML body with an external entity pointing to a temp file, with `action_id` set. Assert that no statement written to the data server (`statements`) contains the secret content and nothing from the file is in the response. Add `aPlainDoctypeInAnXfaSubmissionIsStillReadAsXml` (stored values asserted like `anXfaSubmissionIsReadAsXml`). The existing `anXfaSubmissionIsReadAsXml` test must still pass.

## 5. Acceptance criteria
- [ ] `plugins.XmlReader.readXmlDocumentFromString` with an external entity (`SYSTEM "file:///..."`) never returns the file content (the reference is skipped).
- [ ] `readXmlDocumentFromFile` and the deprecated `readXmlDocument` behave the same for a file containing such a document.
- [ ] A DOCTYPE (external or internal subset) is accepted and parsed by XmlReader but inert: external DTDs and parameter entities are not loaded, the secret never appears, billion-laughs documents return `null`.
- [ ] XML without a DOCTYPE parses exactly as before (existing XmlReader tests unchanged and green), including documents whose encoding is given by the XML declaration or a BOM (UTF-8, ISO-8859-1, UTF-16).
- [ ] A single parity test exercises both copies of `SecureXml` with the same cases.
- [ ] `PDFServlet.doPost` no longer resolves external entities in a non-FDF body. The secret from a temp file is not stored or echoed, a plain DOCTYPE is still read, and the XFA test `anXfaSubmissionIsReadAsXml` still passes.
- [ ] If a hardening feature cannot be set, the helper throws and no unhardened factory is used (the exception is logged by the caller).
- [ ] No new setting, property or switch that disables the protection.
- [ ] The new tests do not use the network or `Thread.sleep`, and use `@TempDir` for files.
- [ ] `getCompilationErrors` for `com.servoy.extensions` is clean, and the affected test classes pass via `runJUnitTests` (`junitVersion: "6"`).

## 6. Out of scope
- `servoy-client` and any other repository (separate case; the ticket's "Decision 3").
- A configuration option to re-allow DOCTYPE (triage approach 3).
- Hardening other parsers (none exist in this repo, per the triage grep).
- Changing error handling, return values or the PDFServlet response for parse errors.
- Moving shared code into a new common jar or module.

## 7. Open questions
| Question | Owner | Status |
|----------|-------|--------|
| Is a copy of the helper in each plugin package acceptable, given the per-plugin jars (section 2.3)? The alternative is a new cross-jar dependency from pdf_forms to xmlreader. | Reviewer / human | closed: user confirmed a copy per plugin is fine, plus one parity test over both |
| Block DOCTYPE entirely (breaks documents with a harmless internal DTD)? | Human | revised: no, DOCTYPE is accepted but inert (section 8) |
| `PDFServlet` line 489 git blame was not run in triage. Not needed for the fix. | PM | closed |

## 8. Revision: DOCTYPE accepted but inert
The first version rejected every DOCTYPE. The user decided this could break existing solutions (XHTML, plist, SVG and older exports often start with a DOCTYPE), so the DOCTYPE is now accepted and parsed, but made inert at parser level instead of being rejected or stripped as text:
- `disallow-doctype-decl` is not set. These required features are still set and fail closed: secure processing, external general entities off, external parameter entities off, `load-external-dtd` off. XInclude stays off.
- `SecureXml.newSecureDocumentBuilder()` also installs an empty `EntityResolver`, so any external reference that is still requested resolves to empty content.
- Observed behaviour (verified against a plain factory with a temp secret file and a local HTTP counter):
  - an external general entity (`SYSTEM file:` or `http:`) is silently skipped and gives empty text, with no error, and the file or URL is never read;
  - an external DTD is not loaded, so entities defined only there stay undefined (parse error, provider returns `null`);
  - a parameter-entity reference to an external or undefined entity is a parse error (`null`);
  - internal entities are still expanded;
  - entity-expansion bombs and quadratic blowups hit the JDK limits (`jdk.xml.entityExpansionLimit`, total node limit) and give a parse error (`null`) quickly.
