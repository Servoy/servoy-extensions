/*
 This file belongs to the Servoy development and deployment environment, Copyright (C) 1997-2010 Servoy BV

 This program is free software; you can redistribute it and/or modify it under
 the terms of the GNU Affero General Public License as published by the Free
 Software Foundation; either version 3 of the License, or (at your option) any
 later version.

 This program is distributed in the hope that it will be useful, but WITHOUT
 ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or FITNESS
 FOR A PARTICULAR PURPOSE. See the GNU Affero General Public License for more details.

 You should have received a copy of the GNU Affero General Public License along
 with this program; if not, see http://www.gnu.org/licenses or write to the Free
 Software Foundation,Inc., 51 Franklin Street, Fifth Floor, Boston, MA 02110-1301
 */
package com.servoy.extensions.plugins.xmlreader;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;

import com.servoy.extensions.plugins.file.JSFile;

public class XmlReaderProviderTest
{
	private static final String BOOKS = "<books><book price=\"44.95\"><title>Core Java 1.5</title><nrPages>1487</nrPages></book>" +
		"<book price=\"59.95\"><title>Developing with Servoy</title><nrPages>492</nrPages></book></books>";

	private final XmlReaderProvider provider = new XmlReaderProvider();

	@TempDir
	Path tempDir;

	private File writeXml(String xml) throws Exception
	{
		Path file = tempDir.resolve("books.xml");
		Files.writeString(file, xml, StandardCharsets.UTF_8);
		return file.toFile();
	}

	private static void assertBooks(XmlNode[] nodes)
	{
		assertEquals(1, nodes.length);
		assertEquals("books", nodes[0].js_getName());
		XmlNode[] books = nodes[0].js_getChildNodes();
		assertEquals(2, books.length);
		assertEquals("44.95", books[0].js_getAttributeValue("price"));
		assertEquals("Core Java 1.5", books[0].js_getChildNodes()[0].js_getTextValue());
		assertEquals("492", books[1].js_getChildNodes()[1].js_getTextValue());
	}

	@Test
	public void returnedTypesIsXmlNode()
	{
		assertArrayEquals(new Class< ? >[] { XmlNode.class }, provider.getAllReturnedTypes());
	}

	@Test
	public void readsDocumentFromString()
	{
		assertBooks(provider.js_readXmlDocumentFromString(BOOKS));
	}

	@Test
	public void leadingAndTrailingWhitespaceInTheStringIsIgnored()
	{
		assertBooks(provider.js_readXmlDocumentFromString("\n   " + BOOKS + "  \n"));
	}

	@Test
	public void topLevelCommentIsReturnedNextToTheRootElement()
	{
		XmlNode[] nodes = provider.js_readXmlDocumentFromString("<!-- c --><root/>");

		assertEquals(2, nodes.length);
		assertEquals("UNKNOWN", nodes[0].js_getType());
		assertEquals("root", nodes[1].js_getName());
	}

	@Test
	public void invalidXmlStringReturnsNull()
	{
		assertNull(provider.js_readXmlDocumentFromString("<books><book>"));
	}

	@Test
	public void nullStringReturnsNull()
	{
		assertNull(provider.js_readXmlDocumentFromString(null));
	}

	@Test
	public void readsDocumentFromFile() throws Exception
	{
		assertBooks(provider.js_readXmlDocumentFromFile(writeXml(BOOKS)));
	}

	@Test
	public void readsDocumentFromPathString() throws Exception
	{
		assertBooks(provider.js_readXmlDocumentFromFile(writeXml(BOOKS).getAbsolutePath()));
	}

	@Test
	public void readsDocumentFromJSFile() throws Exception
	{
		assertBooks(provider.js_readXmlDocumentFromFile(new JSFile(writeXml(BOOKS), null)));
	}

	@Test
	public void deprecatedReadXmlDocumentReadsFiles() throws Exception
	{
		assertBooks(provider.js_readXmlDocument(writeXml(BOOKS)));
	}

	@Test
	public void unsupportedArgumentReturnsNull()
	{
		assertNull(provider.js_readXmlDocumentFromFile(null));
		assertNull(provider.js_readXmlDocumentFromFile(Integer.valueOf(1)));
	}

	@Test
	public void missingFileReturnsNull()
	{
		assertNull(provider.js_readXmlDocumentFromFile(tempDir.resolve("missing.xml").toFile()));
	}

	@Test
	public void invalidXmlFileReturnsNull() throws Exception
	{
		assertNull(provider.js_readXmlDocumentFromFile(writeXml("not xml at all")));
	}

	// --- SVY-21859: XXE hardening ---

	private static final String SECRET = "TOP-SECRET-XXE-4711";

	private String secretFileUrl() throws Exception
	{
		Path secret = tempDir.resolve("secret.txt");
		Files.writeString(secret, SECRET, StandardCharsets.UTF_8);
		return secret.toUri().toString();
	}

	private String externalEntityDocument() throws Exception
	{
		return "<?xml version=\"1.0\"?><!DOCTYPE r [<!ENTITY x SYSTEM \"" + secretFileUrl() + "\">]><r>&x;</r>";
	}

	private static void assertRejected(XmlNode[] nodes)
	{
		assertNull(nodes);
	}

	@Test
	public void externalEntityInStringIsNotResolved() throws Exception
	{
		assertRejected(provider.js_readXmlDocumentFromString(externalEntityDocument()));
	}

	// AC7: when the secure factory can't be configured the caller fails closed (null), there is no unhardened fallback
	@Test
	@ResourceLock("java.lang.System.properties")
	public void failsClosedWhenTheParserCannotBeHardened()
	{
		String property = "javax.xml.parsers.DocumentBuilderFactory";
		String previous = System.getProperty(property);
		SecureXmlParityTest.FailingFactory.failOn = null; // fail every setFeature
		System.setProperty(property, SecureXmlParityTest.FailingFactory.class.getName());
		try
		{
			assertNull(provider.js_readXmlDocumentFromString("<r/>"));
		}
		finally
		{
			if (previous == null) System.clearProperty(property);
			else System.setProperty(property, previous);
		}
	}

	@Test
	public void externalEntityInFileIsNotResolved() throws Exception
	{
		File file = writeXml(externalEntityDocument());

		assertNull(provider.js_readXmlDocumentFromFile(file));
		assertNull(provider.js_readXmlDocumentFromFile(file.getAbsolutePath()));
		assertNull(provider.js_readXmlDocumentFromFile(new JSFile(file, null)));
		assertNull(provider.js_readXmlDocument(file));
	}

	@Test
	public void parameterEntityAndExternalDtdAreNotLoaded() throws Exception
	{
		Path dtd = tempDir.resolve("evil.dtd");
		Files.writeString(dtd, "<!ENTITY x \"" + SECRET + "\">", StandardCharsets.UTF_8);
		String external = "<!DOCTYPE r SYSTEM \"" + dtd.toUri() + "\"><r>&x;</r>";
		String parameter = "<!DOCTYPE r [<!ENTITY % p SYSTEM \"" + dtd.toUri() + "\"> %p;]><r>&x;</r>";

		assertNull(provider.js_readXmlDocumentFromString(external));
		assertNull(provider.js_readXmlDocumentFromString(parameter));
		assertNull(provider.js_readXmlDocumentFromFile(writeXml(external)));
	}

	@Test
	public void entityExpansionBombReturnsNull()
	{
		String bomb = "<?xml version=\"1.0\"?><!DOCTYPE lolz [<!ENTITY lol \"lol\">" + "<!ENTITY lol1 \"&lol;&lol;&lol;&lol;&lol;&lol;&lol;&lol;&lol;&lol;\">" +
			"<!ENTITY lol2 \"&lol1;&lol1;&lol1;&lol1;&lol1;&lol1;&lol1;&lol1;&lol1;&lol1;\">" +
			"<!ENTITY lol3 \"&lol2;&lol2;&lol2;&lol2;&lol2;&lol2;&lol2;&lol2;&lol2;&lol2;\">]><lolz>&lol3;</lolz>";

		assertNull(provider.js_readXmlDocumentFromString(bomb));
	}

	@Test
	public void anInternalDoctypeIsRejected()
	{
		assertNull(provider.js_readXmlDocumentFromString("<!DOCTYPE r><r/>"));
		assertNull(provider.js_readXmlDocumentFromString("<!DOCTYPE r [<!ENTITY a \"b\">]><r>&a;</r>"));
	}

	// --- encoding comes from the xml declaration or a BOM, not from a DOCTYPE ---

	@Test
	public void iso88591DeclarationIsHonoured() throws Exception
	{
		Path file = tempDir.resolve("latin1.xml");
		Files.write(file, "<?xml version=\"1.0\" encoding=\"ISO-8859-1\"?><r>caf\u00e9 \u00fc</r>".getBytes(StandardCharsets.ISO_8859_1));

		XmlNode[] nodes = provider.js_readXmlDocumentFromFile(file.toFile());

		assertEquals("caf\u00e9 \u00fc", nodes[0].js_getTextValue());
	}

	@Test
	public void utf8WithBomIsRead() throws Exception
	{
		Path file = tempDir.resolve("bom.xml");
		byte[] content = "<?xml version=\"1.0\" encoding=\"UTF-8\"?><r>caf\u00e9 \u20ac</r>".getBytes(StandardCharsets.UTF_8);
		byte[] withBom = new byte[content.length + 3];
		withBom[0] = (byte)0xEF;
		withBom[1] = (byte)0xBB;
		withBom[2] = (byte)0xBF;
		System.arraycopy(content, 0, withBom, 3, content.length);
		Files.write(file, withBom);

		XmlNode[] nodes = provider.js_readXmlDocumentFromFile(file.toFile());

		assertEquals("caf\u00e9 \u20ac", nodes[0].js_getTextValue());
	}

	@Test
	public void utf16IsRead() throws Exception
	{
		Path file = tempDir.resolve("utf16.xml");
		// StandardCharsets.UTF_16 writes a big endian BOM
		Files.write(file, "<?xml version=\"1.0\" encoding=\"UTF-16\"?><r>caf\u00e9 \u20ac</r>".getBytes(StandardCharsets.UTF_16));

		XmlNode[] nodes = provider.js_readXmlDocumentFromFile(file.toFile());

		assertEquals("caf\u00e9 \u20ac", nodes[0].js_getTextValue());
	}

	@Test
	public void aStringWithAnXmlDeclarationIsRead()
	{
		XmlNode[] nodes = provider.js_readXmlDocumentFromString("<?xml version=\"1.0\" encoding=\"UTF-8\"?><r>caf\u00e9</r>");

		assertEquals("caf\u00e9", nodes[0].js_getTextValue());
	}
}

