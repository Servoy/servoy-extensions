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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * SVY-22031 item 3: the pure decisions about the request parameter overrideTemplateLocation
 * ({@link PDFServlet#isTemplateLocationAllowed}, {@link PDFServlet#parseAllowedTemplateLocations}) and the bounded log value.
 * The servlet level refusal (HTTP 400) is in the nested classes of {@link PDFServletTest}.
 * <p>
 * The Debug.warn of a refusal cannot be observed in a unit test (the logger output is not captured). The proof that no
 * log injection is possible is therefore the direct test of the package-private seam {@link PDFServlet#boundedForLog}
 * ({@link BoundedForLog}), which is the only way the value reaches the log.
 */
@SuppressWarnings("nls")
public class PDFServletTemplateLocationTest
{
	private static final String GENERATED = "https://s.example/svc/pdf_forms/pdf_template/o.pdf?template_id=5";
	private static final String GENERIC = "https://cdn.example/t/";
	private static final String OWN = "https://s.example/svc/pdf_forms/";

	private static boolean allowed(String override, String... prefixes)
	{
		return PDFServlet.isTemplateLocationAllowed(override, GENERATED, GENERIC, OWN, List.of(prefixes));
	}

	@Nested
	@DisplayName("own targets, no listed prefix")
	class OwnTargets
	{
		@ParameterizedTest
		@ValueSource(strings = { GENERATED, GENERATED + "&rnd=123", GENERATED + "&rnd=-2147483648", GENERIC + "x.pdf", GENERIC + "sub/x.pdf",
			OWN + "pdf_template/a.pdf?template_id=9", OWN + "pdf_template/a.pdf?template_id=9&rnd=1", OWN })
		@DisplayName("accepted with an empty setting")
		public void accepted(String value)
		{
			assertTrue(allowed(value), value);
		}

		@Test
		@DisplayName("without a generic location only the generated url and the own base are accepted")
		public void withoutGenericLocation()
		{
			assertTrue(PDFServlet.isTemplateLocationAllowed(GENERATED + "&rnd=1", GENERATED, null, OWN, List.of()));
			assertFalse(PDFServlet.isTemplateLocationAllowed(GENERIC + "x.pdf", GENERATED, null, OWN, List.of()));
		}

		@Test
		@DisplayName("the generated url of another template is not the generated url but is under the own base")
		public void anotherTemplateUnderTheOwnBase()
		{
			assertTrue(allowed("https://s.example/svc/pdf_forms/pdf_template/o.pdf?template_id=6&rnd=1"));
		}

		@Test
		@DisplayName("a lookalike of the own base is refused")
		public void lookalikeOfTheOwnBase()
		{
			assertFalse(allowed("https://s.example/svc/pdf_forms2/x.pdf"));
			assertFalse(allowed("https://s.example.evil.net/svc/pdf_forms/x.pdf"));
			assertFalse(allowed("http://s.example/svc/pdf_forms/x.pdf"));
		}
	}

	@Nested
	@DisplayName("refused values")
	class Refused
	{
		@ParameterizedTest
		@ValueSource(strings = { "https://evil.example/x.pdf", "http://evil.example", "file:///etc/passwd", "FILE:///etc/passwd", "javascript:alert(1)",
			"/relative/x.pdf", "x.pdf", "//evil.example/x.pdf", "data:text/html,x" })
		@DisplayName("foreign, file:, javascript: and relative values with an empty setting")
		public void foreignValues(String value)
		{
			assertFalse(allowed(value), value);
		}

		@ParameterizedTest
		@NullAndEmptySource
		@DisplayName("null and empty")
		public void nullAndEmpty(String value)
		{
			assertFalse(allowed(value));
			assertFalse(allowed(value, "https://a.com"));
		}

		@ParameterizedTest
		@ValueSource(strings = { "https://a.com/a b", "https://a.com/a\tb", "https://a.com/a\nb", "https://a.com/a\rb", "https://a.com/a\u0000b",
			"https://a.com/a\u007fb", "https://a.com/a\u2028b", " https://a.com/x", "https://a.com/x " })
		@DisplayName("whitespace and control characters, also under a listed prefix")
		public void whitespaceAndControl(String value)
		{
			assertFalse(allowed(value, "https://a.com"), value);
			assertFalse(allowed(value), value);
		}

		@ParameterizedTest
		@ValueSource(strings = { "https://a.com\\x", "https://a.com/x\\y", "https://s.example/svc/pdf_forms/a\\b", "https://a.com/..\\x" })
		@DisplayName("backslash")
		public void backslash(String value)
		{
			assertFalse(allowed(value, "https://a.com"), value);
			assertFalse(allowed(value), value);
		}

		@ParameterizedTest
		@ValueSource(strings = { "https://a.com/a/../b", "https://a.com/..", "https://a.com/a/..", "https://a.com/./x", "https://a.com/a/./b",
			"https://a.com/a/.", "https://s.example/svc/pdf_forms/../secret", "https://s.example/svc/pdf_forms/./x",
			"https://cdn.example/t/../x" })
		@DisplayName(".. and . path segments, also under own and listed prefixes")
		public void dotSegments(String value)
		{
			assertFalse(allowed(value, "https://a.com"), value);
		}

		@ParameterizedTest
		@ValueSource(strings = { "https://a.com/%2e%2e/x", "https://a.com/%2E%2E/x", "https://a.com/a%2fb", "https://a.com/a%2Fb", "https://a.com/a%5cb",
			"https://a.com/a%5Cb", "https://a.com/%2e/x", "https://s.example/svc/pdf_forms/%2e%2e/x", "https://cdn.example/t/%2e%2e/x" })
		@DisplayName("%2e, %2f and %5c in the path, any case")
		public void encodedInPath(String value)
		{
			assertFalse(allowed(value, "https://a.com"), value);
		}
	}

	@Nested
	@DisplayName("percent encoding and dots outside the path")
	class QueryAndFragment
	{
		@ParameterizedTest
		@ValueSource(strings = { "https://a.com/x.pdf?p=%2e%2e%2f", "https://a.com/x.pdf?p=../b", "https://a.com/x.pdf?p=./b&q=%5c", "https://a.com/x.pdf#../x",
			"https://a.com/x.pdf#%2e%2e", "https://a.com/x.pdf?a=1#frag" })
		@DisplayName("are not refused under a listed prefix")
		public void listedPrefix(String value)
		{
			assertTrue(allowed(value, "https://a.com"), value);
		}

		@ParameterizedTest
		@ValueSource(strings = { OWN + "x.pdf?p=%2e%2e%2f", OWN + "x.pdf?p=../b", OWN + "x.pdf#../x", GENERATED + "&p=../b&rnd=1" })
		@DisplayName("are not refused under the own base")
		public void ownBase(String value)
		{
			assertTrue(allowed(value), value);
		}
	}

	@Nested
	@DisplayName("listed prefixes")
	class ListedPrefixes
	{
		@ParameterizedTest
		@ValueSource(strings = { "https://a.com", "https://a.com/", "https://a.com/x.pdf", "https://a.com/a/b/c.pdf", "https://a.com?x=1", "https://a.com#f",
			"HTTPS://A.COM/x.pdf", "Https://a.Com/x.pdf" })
		@DisplayName("a value on the path boundary of a host prefix is accepted, scheme and host case-insensitive")
		public void hostPrefix(String value)
		{
			assertTrue(allowed(value, "https://a.com"), value);
		}

		@ParameterizedTest
		@ValueSource(strings = { "https://a.com.evil.net", "https://a.com.evil.net/x.pdf", "https://a.com@evil.net", "https://a.com@evil.net/x.pdf",
			"https://a.comx/x.pdf", "https://a.com:8443/x.pdf", "https://a.com:8443", "http://a.com/x.pdf", "https://b.com/x.pdf", "https://sub.a.com/x.pdf",
			"https://a.co", "https://evil.net/https://a.com" })
		@DisplayName("lookalikes of a listed host are refused")
		public void lookalikes(String value)
		{
			assertFalse(allowed(value, "https://a.com"), value);
		}

		@Test
		@DisplayName("a prefix with a path")
		public void prefixWithPath()
		{
			assertTrue(allowed("https://a.com/pdf", "https://a.com/pdf"));
			assertTrue(allowed("https://a.com/pdf/x.pdf", "https://a.com/pdf"));
			assertTrue(allowed("https://A.COM/pdf/x.pdf", "https://a.com/pdf"));
			assertTrue(allowed("https://a.com/pdf?x=1", "https://a.com/pdf"));
			assertFalse(allowed("https://a.com/pdfs/x.pdf", "https://a.com/pdf"));
			assertFalse(allowed("https://a.com/pdf.evil/x.pdf", "https://a.com/pdf"));
			// the path part of the prefix is compared exactly
			assertFalse(allowed("https://a.com/PDF/x.pdf", "https://a.com/pdf"));
			assertFalse(allowed("https://a.com/", "https://a.com/pdf"));
		}

		@Test
		@DisplayName("a prefix with a trailing slash")
		public void trailingSlashPrefix()
		{
			assertTrue(allowed("https://a.com/pdf/x.pdf", "https://a.com/pdf/"));
			assertTrue(allowed("https://a.com/pdf/", "https://a.com/pdf/"));
			assertFalse(allowed("https://a.com/pdf", "https://a.com/pdf/"));
			assertFalse(allowed("https://a.com/pdfs/x.pdf", "https://a.com/pdf/"));
		}

		@Test
		@DisplayName("any of several prefixes, empty entries match nothing")
		public void severalPrefixes()
		{
			assertTrue(allowed("https://b.com/x.pdf", "", "https://a.com", "https://b.com"));
			assertFalse(allowed("https://c.com/x.pdf", "", "https://a.com", "https://b.com"));
			assertFalse(allowed("x.pdf", ""));
		}

		@Test
		@DisplayName("the own targets stay accepted when a prefix is listed")
		public void ownTargetsStayAccepted()
		{
			assertTrue(allowed(GENERATED + "&rnd=1", "https://a.com"));
			assertTrue(allowed(GENERIC + "x.pdf", "https://a.com"));
			assertTrue(allowed(OWN + "x.pdf", "https://a.com"));
			assertFalse(allowed("https://evil.example/x.pdf", "https://a.com"));
		}

		@Test
		@DisplayName("file: is accepted only when listed explicitly")
		public void fileOnlyWhenListed()
		{
			assertFalse(allowed("file:///srv/templates/a.pdf"));
			assertFalse(allowed("file:///srv/templates/a.pdf", "https://a.com"));
			assertTrue(allowed("file:///srv/templates/a.pdf", "file:///srv/templates/"));
			assertTrue(allowed("FILE:///srv/templates/a.pdf", "file:///srv/templates/"));
			assertFalse(allowed("file:///srv/other/a.pdf", "file:///srv/templates/"));
			assertFalse(allowed("file:///srv/templates/../a.pdf", "file:///srv/templates/"));
		}

		@Test
		@DisplayName("javascript: and relative values never match a listed prefix")
		public void javascriptAndRelative()
		{
			assertFalse(allowed("javascript:alert(1)", "https://a.com"));
			assertFalse(allowed("/pdf/x.pdf", "https://a.com"));
		}
	}

	@Nested
	@DisplayName("parseAllowedTemplateLocations")
	class ParseAllowed
	{
		@Test
		@DisplayName("entries are trimmed and empty entries ignored")
		public void trimmedAndEmptyIgnored()
		{
			assertEquals(List.of("https://a.com", "https://b.com/x/"), PDFServlet.parseAllowedTemplateLocations("  https://a.com , ,,https://b.com/x/ ,"));
		}

		@Test
		@DisplayName("null and empty give an empty list")
		public void nullAndEmpty()
		{
			assertTrue(PDFServlet.parseAllowedTemplateLocations(null).isEmpty());
			assertTrue(PDFServlet.parseAllowedTemplateLocations("").isEmpty());
			assertTrue(PDFServlet.parseAllowedTemplateLocations(" , ,").isEmpty());
		}

		@Test
		@DisplayName("an entry that is not an absolute url is ignored, an explicit file: entry is kept")
		public void nonAbsoluteIgnored()
		{
			assertEquals(List.of("https://a.com", "file:///srv/templates/", "FILE:///x/"),
				PDFServlet.parseAllowedTemplateLocations("relative/path,a.com,/abs/path,https://a.com,mailto:x@y.z,file:///srv/templates/,FILE:///x/"));
		}
	}

	@Nested
	@DisplayName("boundedForLog")
	class BoundedForLog
	{
		@Test
		@DisplayName("null stays null, a short value is unchanged")
		public void nullAndShort()
		{
			assertNull(PDFServlet.boundedForLog(null));
			assertEquals("", PDFServlet.boundedForLog(""));
			assertEquals("https://a.com/x.pdf?a=1", PDFServlet.boundedForLog("https://a.com/x.pdf?a=1"));
		}

		@Test
		@DisplayName("line breaks, tab and control characters are replaced by ?")
		public void controlCharactersReplaced()
		{
			assertEquals("a?b?c?d?e?f?g?h", PDFServlet.boundedForLog("a\rb\nc\td\u2028e\u2029f\u0085g\u007fh"));
			assertEquals("??x?", PDFServlet.boundedForLog("\r\nx\u0000"));
			assertEquals("??", PDFServlet.boundedForLog("\r\n"));
		}

		@Test
		@DisplayName("a value of exactly 200 characters is unchanged, 201 is cut to 200")
		public void boundary()
		{
			String exact = "x".repeat(200);
			assertEquals(exact, PDFServlet.boundedForLog(exact));
			assertEquals(exact, PDFServlet.boundedForLog(exact + "y"));
		}

		@Test
		@DisplayName("the replacement happens before the cut: a CR at 190 and at 210 of a 250 character value")
		public void replacedBeforeTheCut()
		{
			StringBuilder value = new StringBuilder("x".repeat(250));
			value.setCharAt(190, '\r');
			value.setCharAt(210, '\r');

			String bounded = PDFServlet.boundedForLog(value.toString());

			assertEquals(200, bounded.length());
			assertEquals('?', bounded.charAt(190));
			assertEquals("x".repeat(190) + "?" + "x".repeat(9), bounded);
			assertFalse(bounded.contains("\r"));
			assertFalse(bounded.contains("\n"));
		}

		@Test
		@DisplayName("a line separator that sits in the first 200 characters of a long value never reaches the log")
		public void noLineBreakSurvives()
		{
			String value = ("line\nbreak\r\u2028\u2029\u0085" + "z".repeat(300));

			String bounded = PDFServlet.boundedForLog(value);

			assertEquals(200, bounded.length());
			assertTrue(bounded.startsWith("line?break????"));
			assertTrue(bounded.chars().noneMatch(c -> c == '\n' || c == '\r' || c == 0x2028 || c == 0x2029 || c == 0x85));
		}
	}
}
