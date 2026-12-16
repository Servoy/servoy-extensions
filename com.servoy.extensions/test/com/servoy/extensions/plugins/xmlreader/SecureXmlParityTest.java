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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.w3c.dom.Document;
import org.xml.sax.SAXParseException;

/**
 * SecureXml exists as an identical copy in the xmlreader and the pdf_forms plugin (separate jars). The same cases run against
 * both copies (the classes are package-private: each package has a small SecureXmlTestAccess in the test folder) so that the
 * copies can't drift apart.
 */
public class SecureXmlParityTest
{
	private static final String XMLREADER = "com.servoy.extensions.plugins.xmlreader.SecureXml";
	private static final String PDF_FORMS = "com.servoy.extensions.plugins.pdf_forms.servlets.SecureXml";
	private static final String SECRET = "TOP-SECRET-PARITY-4711";

	// the features the helper must set (and that make it fail closed); disallow-doctype-decl is deliberately not set, a DOCTYPE is accepted but inert
	private static final String[] FEATURES = { XMLConstants.FEATURE_SECURE_PROCESSING,
		"http://xml.org/sax/features/external-general-entities", "http://xml.org/sax/features/external-parameter-entities",
		"http://apache.org/xml/features/nonvalidating/load-external-dtd" };

	@TempDir
	Path tempDir;

	/**
	 * JAXP factory that delegates to the real default factory but refuses one feature (or all when {@link #failOn} is null).
	 * Picked up through the javax.xml.parsers.DocumentBuilderFactory system property. Must be public with a public no-arg constructor.
	 */
	public static class FailingFactory extends DocumentBuilderFactory
	{
		static volatile String failOn;

		private final DocumentBuilderFactory delegate = DocumentBuilderFactory.newDefaultInstance();

		public FailingFactory()
		{
		}

		@Override
		public DocumentBuilder newDocumentBuilder() throws ParserConfigurationException
		{
			return delegate.newDocumentBuilder();
		}

		@Override
		public void setAttribute(String name, Object value)
		{
			delegate.setAttribute(name, value);
		}

		@Override
		public Object getAttribute(String name)
		{
			return delegate.getAttribute(name);
		}

		@Override
		public void setFeature(String name, boolean value) throws ParserConfigurationException
		{
			if (failOn == null || failOn.equals(name)) throw new ParserConfigurationException("refused " + name);
			delegate.setFeature(name, value);
		}

		@Override
		public boolean getFeature(String name) throws ParserConfigurationException
		{
			return delegate.getFeature(name);
		}

		@Override
		public void setXIncludeAware(boolean state)
		{
			delegate.setXIncludeAware(state);
		}

		@Override
		public boolean isXIncludeAware()
		{
			return delegate.isXIncludeAware();
		}

		@Override
		public void setExpandEntityReferences(boolean expandEntityReferences)
		{
			delegate.setExpandEntityReferences(expandEntityReferences);
		}

		@Override
		public boolean isExpandEntityReferences()
		{
			return delegate.isExpandEntityReferences();
		}
	}

	private static final String FACTORY_PROPERTY = "javax.xml.parsers.DocumentBuilderFactory";
	private String previousFactory;

	private void installFailingFactory(String feature)
	{
		previousFactory = System.getProperty(FACTORY_PROPERTY);
		FailingFactory.failOn = feature;
		System.setProperty(FACTORY_PROPERTY, FailingFactory.class.getName());
	}

	@AfterEach
	public void restoreFactory()
	{
		FailingFactory.failOn = null;
		if (previousFactory == null) System.clearProperty(FACTORY_PROPERTY);
		else System.setProperty(FACTORY_PROPERTY, previousFactory);
		previousFactory = null;
	}

	static java.util.stream.Stream<org.junit.jupiter.params.provider.Arguments> copiesAndFeatures()
	{
		java.util.List<org.junit.jupiter.params.provider.Arguments> args = new java.util.ArrayList<>();
		for (String className : new String[] { XMLREADER, PDF_FORMS })
		{
			for (String feature : FEATURES)
			{
				args.add(org.junit.jupiter.params.provider.Arguments.of(className, feature));
			}
		}
		return args.stream();
	}

	// AC7: fail closed, a feature that can't be set must propagate and never yield an unhardened factory
	@ParameterizedTest
	@MethodSource("copiesAndFeatures")
	@ResourceLock("java.lang.System.properties")
	public void aFeatureThatCannotBeSetFailsClosed(String className, String feature) throws Exception
	{
		installFailingFactory(feature);

		assertThrows(ParserConfigurationException.class, () -> factory(className));
	}

	private static DocumentBuilderFactory factory(String copy) throws ParserConfigurationException
	{
		return XMLREADER.equals(copy) ? SecureXmlTestAccess.factory() : com.servoy.extensions.plugins.pdf_forms.servlets.SecureXmlTestAccess.factory();
	}

	private static javax.xml.parsers.DocumentBuilder builder(String copy) throws ParserConfigurationException
	{
		return XMLREADER.equals(copy) ? SecureXmlTestAccess.builder() : com.servoy.extensions.plugins.pdf_forms.servlets.SecureXmlTestAccess.builder();
	}

	private static org.xml.sax.EntityResolver emptyResolver(String copy)
	{
		return XMLREADER.equals(copy) ? SecureXmlTestAccess.emptyResolver() : com.servoy.extensions.plugins.pdf_forms.servlets.SecureXmlTestAccess.emptyResolver();
	}

	private static Document parse(DocumentBuilderFactory factory, String xml) throws Exception
	{
		return factory.newDocumentBuilder().parse(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)));
	}

	@ParameterizedTest
	@ValueSource(strings = { XMLREADER, PDF_FORMS })
	public void aDoctypeIsParsed(String className) throws Exception
	{
		DocumentBuilderFactory factory = factory(className);

		Document plain = parse(factory, "<!DOCTYPE r><r><a>x</a></r>");
		assertEquals("r", plain.getDocumentElement().getNodeName());
		assertEquals("x", plain.getDocumentElement().getTextContent());
		Document internal = parse(factory, "<!DOCTYPE r [<!ENTITY a \"x\">]><r>&a;</r>");
		assertEquals("x", internal.getDocumentElement().getTextContent());
		assertFalse(factory.getFeature("http://apache.org/xml/features/disallow-doctype-decl"));
	}

	// the DOCTYPE is inert: an external DTD is not loaded (its entity stays undefined / is skipped, never the secret)
	@ParameterizedTest
	@ValueSource(strings = { XMLREADER, PDF_FORMS })
	public void anExternalDtdIsNotLoaded(String className) throws Exception
	{
		Path dtd = tempDir.resolve("evil.dtd");
		Files.writeString(dtd, "<!ENTITY x \"" + SECRET + "\">", StandardCharsets.UTF_8);
		DocumentBuilderFactory factory = factory(className);

		Document document = parse(factory, "<!DOCTYPE r SYSTEM \"" + dtd.toUri() + "\"><r>a<b/></r>");

		assertEquals("r", document.getDocumentElement().getNodeName());
		assertFalse(document.getDocumentElement().getTextContent().contains(SECRET));
		// a reference to the entity of that dtd must not give the secret
		try
		{
			Document referencing = parse(factory, "<!DOCTYPE r SYSTEM \"" + dtd.toUri() + "\"><r>&x;</r>");
			assertFalse(referencing.getDocumentElement().getTextContent().contains(SECRET));
		}
		catch (SAXParseException e)
		{
			// also fine: undefined entity
		}
	}

	@ParameterizedTest
	@ValueSource(strings = { XMLREADER, PDF_FORMS })
	public void theEntityResolverOfTheBuilderReturnsEmptyContent(String className) throws Exception
	{
		assertNotNull(builder(className));
		// DocumentBuilder has no getter for its resolver, the one it is given is this constant
		org.xml.sax.EntityResolver resolver = emptyResolver(className);
		org.xml.sax.InputSource source = resolver.resolveEntity("-//X//EN", tempDir.resolve("any.dtd").toUri().toString());
		assertEquals(-1, source.getCharacterStream().read());
	}

	@ParameterizedTest
	@ValueSource(strings = { XMLREADER, PDF_FORMS })
	public void aPlainDocumentParses(String className) throws Exception
	{
		Document document = parse(factory(className), "<?xml version=\"1.0\"?><r a=\"1\"><c>text</c></r>");

		assertEquals("r", document.getDocumentElement().getNodeName());
		assertEquals("1", document.getDocumentElement().getAttribute("a"));
		assertEquals("text", document.getDocumentElement().getTextContent());
	}

	@ParameterizedTest
	@ValueSource(strings = { XMLREADER, PDF_FORMS })
	public void entityReferencesAreExpandedByDefaultAndXIncludeIsOff(String className) throws Exception
	{
		DocumentBuilderFactory factory = factory(className);

		// JDK default, internal entities behave as before (expansion is bounded by secure processing)
		assertTrue(factory.isExpandEntityReferences());
		assertFalse(factory.isXIncludeAware());
	}

	@ParameterizedTest
	@ValueSource(strings = { XMLREADER, PDF_FORMS })
	public void allHardeningFeaturesAreSet(String className) throws Exception
	{
		DocumentBuilderFactory factory = factory(className);

		assertFalse(factory.getFeature("http://apache.org/xml/features/disallow-doctype-decl"));
		assertTrue(factory.getFeature(XMLConstants.FEATURE_SECURE_PROCESSING));
		assertFalse(factory.getFeature("http://xml.org/sax/features/external-general-entities"));
		assertFalse(factory.getFeature("http://xml.org/sax/features/external-parameter-entities"));
		assertFalse(factory.getFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd"));
	}

	@ParameterizedTest
	@ValueSource(strings = { XMLREADER, PDF_FORMS })
	public void anXIncludeDirectiveIsNotProcessed(String className) throws Exception
	{
		// guards against XInclude being enabled (the JDK default is off)
		Path included = tempDir.resolve("included.xml");
		Files.writeString(included, "<secret>" + SECRET + "</secret>", StandardCharsets.UTF_8);
		String xml = "<r xmlns:xi=\"http://www.w3.org/2001/XInclude\"><xi:include href=\"" + included.toUri() + "\"/></r>";

		Document document = parse(factory(className), xml);

		assertFalse(document.getDocumentElement().getTextContent().contains(SECRET));
		assertEquals(0, document.getElementsByTagName("secret").getLength());
		// the directive is still there as a plain element
		assertEquals(1, document.getElementsByTagName("xi:include").getLength());
	}

	@ParameterizedTest
	@ValueSource(strings = { XMLREADER, PDF_FORMS })
	public void anExternalEntityIsNotResolved(String className) throws Exception
	{
		Path secret = tempDir.resolve("secret.txt");
		Files.writeString(secret, SECRET, StandardCharsets.UTF_8);
		String xml = "<!DOCTYPE r [<!ENTITY x SYSTEM \"" + secret.toUri() + "\">]><r>&x;</r>";
		DocumentBuilderFactory factory = factory(className);

		// the reference is skipped or an error, the file content is never in the tree
		try
		{
			Document document = parse(factory, xml);
			assertFalse(document.getDocumentElement().getTextContent().contains(SECRET));
		}
		catch (SAXParseException e)
		{
			assertFalse(String.valueOf(e.getMessage()).contains(SECRET));
		}
	}

	@ParameterizedTest
	@ValueSource(strings = { XMLREADER, PDF_FORMS })
	public void anUndefinedEntityWithoutDtdIsAnError(String className) throws Exception
	{
		DocumentBuilderFactory factory = factory(className);

		assertThrows(SAXParseException.class, () -> parse(factory, "<r>&nope;</r>"));
	}

	@Test
	public void bothCopiesExposeTheSameSettings() throws Exception
	{
		assertEquals(settings(factory(XMLREADER)), settings(factory(PDF_FORMS)));
	}

	private static Map<String, Boolean> settings(DocumentBuilderFactory factory) throws Exception
	{
		Map<String, Boolean> settings = new LinkedHashMap<>();
		for (String feature : FEATURES)
		{
			settings.put(feature, Boolean.valueOf(factory.getFeature(feature)));
		}
		settings.put("xinclude", Boolean.valueOf(factory.isXIncludeAware()));
		settings.put("expandEntityReferences", Boolean.valueOf(factory.isExpandEntityReferences()));
		return settings;
	}
}
