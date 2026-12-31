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
package com.servoy.extensions.plugins.pdf_forms.servlets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * SVY-22031 item 2: the pure decisions of the PDF servlet for the action id and the optional action token.
 * The servlet level behaviour (no database access for an invalid id, prepared statements, token enforcement) is in the
 * nested classes of {@link PDFServletTest}.
 */
@SuppressWarnings("nls")
public class PDFServletActionIdTest
{
	@ParameterizedTest
	@NullSource
	@ValueSource(strings = { "", " ", "0", "-1", "abc", "+5", "1e3", "2147483648", "99999999999", "7 or 1=1", "1.5", "0x10", "\u0663" })
	@DisplayName("an invalid action id is 0")
	public void anInvalidActionIdIsZero(String value)
	{
		assertEquals(0, PDFServlet.parseActionId(value), String.valueOf(value));
	}

	@ParameterizedTest
	@CsvSource({ "1,1", "7,7", "007,7", "12,12", "2147483647,2147483647" })
	@DisplayName("a plain positive decimal action id is parsed")
	public void aValidActionIdIsParsed(String value, int expected)
	{
		assertEquals(expected, PDFServlet.parseActionId(value));
	}

	@Test
	@DisplayName("surrounding blanks are trimmed before parsing")
	public void surroundingBlanksAreTrimmed()
	{
		// documented behaviour of the implementation: the value is trimmed, so "12 " is the id 12 (a valid number, nothing is concatenated into SQL)
		assertEquals(12, PDFServlet.parseActionId("12 "));
		assertEquals(7, PDFServlet.parseActionId(" 7"));
	}

	@Test
	@DisplayName("a row without a token accepts every request")
	public void aRowWithoutATokenAcceptsEverything()
	{
		assertTrue(PDFServlet.tokenMatches(null, null));
		assertTrue(PDFServlet.tokenMatches(null, "anything"));
	}

	@Test
	@DisplayName("a row with a token needs the same token")
	public void aRowWithATokenNeedsTheSameToken()
	{
		assertTrue(PDFServlet.tokenMatches("secret-token", "secret-token"));
		assertTrue(PDFServlet.tokenMatches("t\u00e9st-\u20ac", "t\u00e9st-\u20ac"));
		assertFalse(PDFServlet.tokenMatches("secret-token", null));
		assertFalse(PDFServlet.tokenMatches("secret-token", ""));
		assertFalse(PDFServlet.tokenMatches("secret-token", "Secret-token"));
		assertFalse(PDFServlet.tokenMatches("secret-token", "secret-token "));
		assertFalse(PDFServlet.tokenMatches("secret-token", "secret-toke"));
		assertFalse(PDFServlet.tokenMatches("secret-token", "secret-tokens"));
	}
}
