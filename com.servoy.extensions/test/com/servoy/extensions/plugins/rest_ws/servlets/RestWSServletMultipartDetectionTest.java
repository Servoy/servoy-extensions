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
package com.servoy.extensions.plugins.rest_ws.servlets;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.Test;

import jakarta.servlet.http.HttpServletRequest;

/**
 * Reproduces the Servoy 2026.3.2 regression where every POST handled by the
 * rest_ws plugin failed with
 * {@code NoSuchMethodError: JakartaServletFileUpload.isMultipartRequestMethod(String)}.
 *
 * The servlet's {@code getContents} calls a multipart detector for every POST,
 * before Content-Type is even inspected. When that detector was
 * {@code JakartaServletFileUpload.isMultipartContent}, a version mismatch
 * between the plugin jar and the platform-provided commons-fileupload2 jar
 * broke every POST (JSON/XML/text included), not just file uploads.
 *
 * These tests assert on
 * {@link RestWSServlet#isMultipartContent(HttpServletRequest)}, the plugin's
 * own header-based detector, so they pin down the intended behavior:
 * non-multipart POSTs must NOT be routed into the file-upload path, and real
 * multipart POSTs must still be recognized.
 */
public class RestWSServletMultipartDetectionTest
{
	@Test
	public void jsonPostIsNotTreatedAsMultipart()
	{
		assertFalse(RestWSServlet.isMultipartContent(request("POST", "application/json")), "application/json POST must not be routed into the file-upload path");
	}

	@Test
	public void xmlPostIsNotTreatedAsMultipart()
	{
		assertFalse(RestWSServlet.isMultipartContent(request("POST", "application/xml")), "application/xml POST must not be routed into the file-upload path");
		assertFalse(RestWSServlet.isMultipartContent(request("POST", "text/xml")), "text/xml POST must not be routed into the file-upload path");
	}

	@Test
	public void textPostIsNotTreatedAsMultipart()
	{
		assertFalse(RestWSServlet.isMultipartContent(request("POST", "text/plain")), "text/plain POST must not be routed into the file-upload path");
	}

	@Test
	public void formPostIsNotTreatedAsMultipart()
	{
		assertFalse(RestWSServlet.isMultipartContent(request("POST", "application/x-www-form-urlencoded")),
			"urlencoded form POST must not be routed into the file-upload path");
	}

	@Test
	public void postWithoutContentTypeIsNotTreatedAsMultipart()
	{
		assertFalse(RestWSServlet.isMultipartContent(request("POST", null)), "POST without Content-Type must not be routed into the file-upload path");
	}

	@Test
	public void multipartPostIsStillRecognized()
	{
		assertTrue(RestWSServlet.isMultipartContent(request("POST", "multipart/form-data; boundary=----abc123")),
			"a real multipart/form-data upload must still be recognized");
		assertTrue(RestWSServlet.isMultipartContent(request("POST", "Multipart/Form-Data; boundary=xyz")),
			"multipart Content-Type detection must be case-insensitive");
	}

	@Test
	public void nonPostMethodIsNeverMultipart()
	{
		assertFalse(RestWSServlet.isMultipartContent(request("GET", "multipart/form-data; boundary=x")),
			"a GET is never a multipart upload even with a multipart Content-Type");
	}

	private static HttpServletRequest request(String method, String contentType)
	{
		HttpServletRequest request = mock(HttpServletRequest.class);
		when(request.getMethod()).thenReturn(method);
		when(request.getContentType()).thenReturn(contentType);
		return request;
	}
}
