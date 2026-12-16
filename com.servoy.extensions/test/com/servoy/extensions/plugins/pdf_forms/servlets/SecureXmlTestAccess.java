package com.servoy.extensions.plugins.pdf_forms.servlets;

import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;

import org.xml.sax.EntityResolver;

/**
 * Gives SecureXmlParityTest (in the package of the other copy of SecureXml) access to the package-private {@link SecureXml} of
 * this package, without reflection.
 */
public final class SecureXmlTestAccess
{
	private SecureXmlTestAccess()
	{
	}

	public static DocumentBuilderFactory factory() throws ParserConfigurationException
	{
		return SecureXml.newSecureDocumentBuilderFactory();
	}

	public static DocumentBuilder builder() throws ParserConfigurationException
	{
		return SecureXml.newSecureDocumentBuilder();
	}

	public static EntityResolver emptyResolver()
	{
		return SecureXml.EMPTY_RESOLVER;
	}
}
