/*
 This file belongs to the Servoy development and deployment environment, Copyright (C) 1997-2026 Servoy BV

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
package com.servoy.extensions.plugins.pdf_forms.servlets;

import java.io.StringReader;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;

import org.xml.sax.EntityResolver;
import org.xml.sax.InputSource;

/**
 * Creates {@link DocumentBuilderFactory} / {@link DocumentBuilder} instances that are hardened against XXE, SSRF and entity expansion attacks.
 * A DOCTYPE declaration is accepted (XHTML, plist, SVG and old exports often start with one, rejecting it would break existing solutions)
 * but it is inert: the external DTD is never loaded, external general and parameter entities are never resolved, and entity expansion
 * is bounded by the secure processing limits.
 * <p>
 * NOTE: this class exists twice, once in <code>com.servoy.extensions.plugins.xmlreader</code> and once in
 * <code>com.servoy.extensions.plugins.pdf_forms.servlets</code>, because the XmlReader and pdf_forms plugins are
 * packaged as separate jars and must stay self-contained. Both copies must be kept identical (apart from the package).
 * <p>
 * Fail closed: when a feature can't be set the {@link ParserConfigurationException} propagates, an unhardened factory is never returned.
 *
 * @author jcompagner
 */
@SuppressWarnings("nls")
final class SecureXml
{
	/** Resolves every external reference that still gets asked for to empty content. */
	static final EntityResolver EMPTY_RESOLVER = (publicId, systemId) -> new InputSource(new StringReader(""));

	private SecureXml()
	{
	}

	static DocumentBuilderFactory newSecureDocumentBuilderFactory() throws ParserConfigurationException
	{
		DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
		// a DOCTYPE is allowed (not rejected), it is made inert by the features below
		factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
		factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
		factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
		// never fetch the external DTD subset (e.g. the XHTML DTD url), no network or file access caused by a DOCTYPE
		factory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
		factory.setXIncludeAware(false);
		// extra JAXP properties, not supported by every implementation
		try
		{
			factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
			factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
		}
		catch (IllegalArgumentException e)
		{
			// not supported by this implementation, the features above are what counts
		}
		return factory;
	}

	/**
	 * A secure builder; a factory can't carry an entity resolver, so it is set here: whatever external reference
	 * still gets asked for resolves to empty content.
	 */
	static DocumentBuilder newSecureDocumentBuilder() throws ParserConfigurationException
	{
		DocumentBuilder builder = newSecureDocumentBuilderFactory().newDocumentBuilder();
		builder.setEntityResolver(EMPTY_RESOLVER);
		return builder;
	}
}
