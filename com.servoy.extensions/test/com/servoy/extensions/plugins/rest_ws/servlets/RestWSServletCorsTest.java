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

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.ScheduledExecutorService;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mozilla.javascript.Function;

import com.servoy.extensions.plugins.rest_ws.RestWSClientPlugin;
import com.servoy.extensions.plugins.rest_ws.RestWSPlugin;
import com.servoy.j2db.IApplication;
import com.servoy.j2db.IFormManager;
import com.servoy.j2db.persistence.Solution;
import com.servoy.j2db.plugins.ClientPluginAccessProvider;
import com.servoy.j2db.plugins.IClientPlugin;
import com.servoy.j2db.plugins.IPluginManager;
import com.servoy.j2db.plugins.IServerAccess;
import com.servoy.j2db.scripting.GlobalScope;
import com.servoy.j2db.scripting.IExecutingEnviroment;
import com.servoy.j2db.scripting.ScopesScope;
import com.servoy.j2db.server.shared.ApplicationServerRegistry;
import com.servoy.j2db.server.shared.IApplicationServerSingleton;
import com.servoy.j2db.server.shared.IHeadlessClient;

import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.ServletOutputStream;
import jakarta.servlet.WriteListener;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * SVY-22031 item 1: the CORS headers of the REST web service servlet. The pure decision {@link RestWSServlet#resolveCors} is tested
 * table-wise, the headers through the real servlet and plugin (setup as in {@link RestWSServletTest}: mocked headless client).
 */
@SuppressWarnings("nls")
public class RestWSServletCorsTest
{
	private static Set<String> allowed(String... origins)
	{
		return new LinkedHashSet<>(java.util.List.of(origins));
	}

	@Nested
	@DisplayName("resolveCors")
	class ResolveCors
	{
		@Test
		@DisplayName("a listed origin is echoed as sent, with credentials and Vary: Origin")
		void explicitOrigin()
		{
			assertArrayEquals(new String[] { "https://app.example.com", "true", "Origin" },
				RestWSServlet.resolveCors("https://app.example.com", allowed("https://app.example.com")));
		}

		@Test
		@DisplayName("the match is case-insensitive and the origin is echoed as sent")
		void caseInsensitive()
		{
			assertArrayEquals(new String[] { "HTTPS://App.Example.COM", "true", "Origin" },
				RestWSServlet.resolveCors("HTTPS://App.Example.COM", allowed("https://app.example.com")));
		}

		@Test
		@DisplayName("only * gives * without credentials and without Vary")
		void star()
		{
			assertArrayEquals(new String[] { "*", null, null }, RestWSServlet.resolveCors("https://any.example", allowed("*")));
		}

		@Test
		@DisplayName("mixed: a listed origin wins over *, another origin gets *")
		void mixed()
		{
			Set<String> both = allowed("https://app.example.com", "*");
			assertArrayEquals(new String[] { "https://app.example.com", "true", "Origin" }, RestWSServlet.resolveCors("https://app.example.com", both));
			assertArrayEquals(new String[] { "*", null, null }, RestWSServlet.resolveCors("https://other.example", both));
		}

		@Test
		@DisplayName("an origin that is not listed gets nothing when * is not listed")
		void noMatch()
		{
			assertNull(RestWSServlet.resolveCors("https://other.example", allowed("https://app.example.com")));
		}

		@Test
		@DisplayName("a request without Origin gets nothing, whatever the setting is")
		void noOrigin()
		{
			assertNull(RestWSServlet.resolveCors(null, allowed("*")));
			assertNull(RestWSServlet.resolveCors(null, allowed("https://app.example.com")));
			assertNull(RestWSServlet.resolveCors(null, allowed("https://app.example.com", "*")));
		}

		@ParameterizedTest
		@ValueSource(strings = { "https://app.example.com.evil.net", "https://evil-app.example.com", "https://sub.app.example.com", "http://app.example.com",
			"https://app.example.com:8443", "https://app.example.com/", "https://app.example.com@evil.net", "app.example.com", "" })
		@DisplayName("lookalikes, other scheme, other port and other host do not match")
		void lookalikes(String origin)
		{
			assertNull(RestWSServlet.resolveCors(origin, allowed("https://app.example.com")), origin);
		}

		@Test
		@DisplayName("the port is part of the match")
		void portIsPartOfTheMatch()
		{
			assertArrayEquals(new String[] { "https://app.example.com:8443", "true", "Origin" },
				RestWSServlet.resolveCors("https://app.example.com:8443", allowed("https://app.example.com:8443")));
			assertNull(RestWSServlet.resolveCors("https://app.example.com", allowed("https://app.example.com:8443")));
		}

		@Test
		@DisplayName("an empty list of origins allows nothing")
		void emptyEntries()
		{
			assertNull(RestWSServlet.resolveCors("https://app.example.com", allowed()));
			assertNull(RestWSServlet.resolveCors("", allowed()));
		}

		@Test
		@DisplayName("the literal origin * is not a listed origin, it only gets the * form")
		void aStarOriginIsNotAListedOrigin()
		{
			assertArrayEquals(new String[] { "*", null, null }, RestWSServlet.resolveCors("*", allowed("*")));
			assertNull(RestWSServlet.resolveCors("*", allowed("https://app.example.com")));
		}
	}

	@Nested
	@DisplayName("RestWSPlugin.getAllowedOrigins and the setting description")
	class Setting
	{
		private Set<String> origins(String value)
		{
			Properties settings = new Properties();
			if (value != null) settings.setProperty("rest_ws_allowed_origins", value);
			IServerAccess serverAccess = mock(IServerAccess.class);
			when(serverAccess.getSettings()).thenReturn(settings);
			RestWSPlugin plugin = new RestWSPlugin();
			try
			{
				plugin.initialize(serverAccess);
			}
			catch (Exception e)
			{
				throw new AssertionError(e);
			}
			return plugin.getAllowedOrigins();
		}

		@Test
		@DisplayName("unset, empty or only empty entries: the default *")
		void defaults()
		{
			assertEquals(Set.of("*"), origins(null));
			assertEquals(Set.of("*"), origins(""));
			assertEquals(Set.of("*"), origins(" , ,"));
		}

		@Test
		@DisplayName("entries are trimmed, lower-cased and empty entries ignored")
		void parsing()
		{
			assertEquals(Set.of("https://a.example", "https://b.example:8443"), origins("  HTTPS://A.example , ,https://b.example:8443,"));
		}

		@Test
		@DisplayName("the setting is documented with the default and the credentials rule")
		void documented()
		{
			String description = new RestWSPlugin().getRequiredPropertyNames().get("rest_ws_allowed_origins");
			assertTrue(description != null && description.contains("Default is *") && description.contains("Access-Control-Allow-Credentials"), description);
		}
	}

	@Nested
	@DisplayName("headers of the servlet")
	class ServletHeaders
	{
		private final Properties settings = new Properties();
		private IServerAccess serverAccess;
		private RestWSPlugin plugin;
		private RestWSServlet servlet;
		private IHeadlessClient client;
		private ClientPluginAccessProvider access;
		private GlobalScope scope;
		private HttpServletRequest request;
		private HttpServletResponse response;
		private final ByteArrayOutputStream responseBody = new ByteArrayOutputStream();
		private final Map<String, String> requestHeaders = new HashMap<>();
		private final Map<String, String[]> parameters = new LinkedHashMap<>();
		private final Map<String, String> responseHeaders = new HashMap<>();

		@TempDir
		Path tmp;

		@BeforeEach
		void setUp() throws Exception
		{
			settings.setProperty("rest_ws_reload_solution_after_request", "false");
			settings.setProperty("servoy.ng_web_client.temp.uploadir", tmp.resolve("uploads").toString());
			settings.setProperty("rest_ws_plugin_client_pool_size", "1");
			settings.setProperty("rest_ws_plugin_client_pool_exhausted_action", "fail");
			ApplicationServerRegistry.destroy();
			ApplicationServerRegistry.setApplicationServerSingleton(mock(IApplicationServerSingleton.class));
			serverAccess = mock(IServerAccess.class);
			when(serverAccess.getSettings()).thenReturn(settings);
			when(serverAccess.getExecutor()).thenReturn(mock(ScheduledExecutorService.class));
		}

		/** The plugin reads the setting once, so a test sets its value before calling this. */
		private void start() throws Exception
		{
			plugin = new RestWSPlugin()
			{
				@Override
				protected IHeadlessClient createHeadlessClient(String solutionName, String[] solOpenArgs)
				{
					return client;
				}
			};
			plugin.initialize(serverAccess);
			servlet = new RestWSServlet("rest_ws", plugin);

			client = mock(IHeadlessClient.class);
			access = mock(ClientPluginAccessProvider.class);
			IApplication application = mock(IApplication.class);
			IExecutingEnviroment engine = mock(IExecutingEnviroment.class);
			ScopesScope scopes = mock(ScopesScope.class);
			scope = mock(GlobalScope.class);
			IPluginManager pluginManager = mock(IPluginManager.class);
			Solution solution = mock(Solution.class);
			when(Boolean.valueOf(client.isValid())).thenReturn(Boolean.TRUE);
			when(client.getPluginAccess()).thenReturn(access);
			doAnswer(inv -> {
				((Runnable)inv.getArgument(0)).run();
				return null;
			}).when(client).invokeAndWait(any());
			when(access.getApplication()).thenReturn(application);
			when(access.getFormManager()).thenReturn(mock(IFormManager.class));
			when(access.getPluginManager()).thenReturn(pluginManager);
			when(access.getUserProperties()).thenReturn(new HashMap<>());
			when(access.getSolutionName()).thenReturn("sol");
			when(pluginManager.getPlugin(IClientPlugin.class, "rest_ws")).thenReturn(new RestWSClientPlugin());
			doAnswer(inv -> {
				((Runnable)inv.getArgument(0)).run();
				return null;
			}).when(application).invokeAndWait(any());
			when(application.getSolution()).thenReturn(solution);
			when(application.getScriptEngine()).thenReturn(engine);
			when(engine.getScopesScope()).thenReturn(scopes);
			when(scopes.getGlobalScope("api")).thenReturn(scope);

			request = mock(HttpServletRequest.class);
			response = mock(HttpServletResponse.class);
			when(request.getHeader(anyString())).thenAnswer(inv -> requestHeaders.get(inv.getArgument(0)));
			when(request.getParameterMap()).thenAnswer(inv -> parameters);
			when(request.getContextPath()).thenReturn("/ctx");
			when(request.getServletPath()).thenReturn("/servoy-service");
			when(request.getProtocol()).thenReturn("HTTP/1.1");
			doAnswer(inv -> {
				responseHeaders.put(inv.getArgument(0), inv.getArgument(1));
				return null;
			}).when(response).setHeader(anyString(), anyString());
			doAnswer(inv -> {
				responseHeaders.put(inv.getArgument(0), inv.getArgument(1));
				return null;
			}).when(response).addHeader(anyString(), anyString());
			when(response.getOutputStream()).thenReturn(new ServletOutputStream()
			{
				@Override
				public void write(int b)
				{
					responseBody.write(b);
				}

				@Override
				public boolean isReady()
				{
					return true;
				}

				@Override
				public void setWriteListener(WriteListener writeListener)
				{
				}
			});
			when(response.getWriter()).thenReturn(new PrintWriter(new StringWriter()));
			// ws_read answers "x" for a GET
			when(scope.get("ws_read")).thenReturn(mock(Function.class));
			when(access.executeMethod(eq("scopes.api"), eq("ws_read"), any(), eq(false))).thenReturn("x");
			when(scope.get("ws_create")).thenReturn(mock(Function.class));
		}

		@AfterEach
		void tearDown()
		{
			if (servlet != null) servlet.destroy();
			if (plugin != null) plugin.beforeShutdown();
			ApplicationServerRegistry.destroy();
		}

		private void call(String httpMethod, String path) throws Exception
		{
			when(request.getMethod()).thenReturn(httpMethod);
			when(request.getPathInfo()).thenReturn(path);
			when(request.getRequestURI()).thenReturn("/ctx/servoy-service" + path);
			ByteArrayInputStream in = new ByteArrayInputStream(new byte[0]);
			when(request.getInputStream()).thenReturn(new ServletInputStream()
			{
				@Override
				public int read()
				{
					return in.read();
				}

				@Override
				public boolean isFinished()
				{
					return true;
				}

				@Override
				public boolean isReady()
				{
					return true;
				}

				@Override
				public void setReadListener(ReadListener readListener)
				{
				}
			});
			servlet.service(request, response);
		}

		private void assertNoCorsHeaders()
		{
			assertTrue(responseHeaders.keySet().stream().noneMatch(h -> h.startsWith("Access-Control-")), responseHeaders.toString());
			assertNull(responseHeaders.get("Vary"));
		}

		@Test
		@DisplayName("default, request with Origin: * without credentials and without Vary")
		void defaultWithOrigin() throws Exception
		{
			start();
			requestHeaders.put("Origin", "https://app.example");

			call("GET", "/rest_ws/sol/api/1");

			assertEquals("*", responseHeaders.get("Access-Control-Allow-Origin"));
			assertNull(responseHeaders.get("Access-Control-Allow-Credentials"));
			assertNull(responseHeaders.get("Vary"));
			assertEquals("1728000", responseHeaders.get("Access-Control-Max-Age"));
			assertEquals("servoy.userproperties", responseHeaders.get("Access-Control-Expose-Headers"));
			assertEquals("\"x\"", responseBody.toString(StandardCharsets.UTF_8));
		}

		@Test
		@DisplayName("default, request without Origin: no Access-Control-* header at all, the request is served")
		void defaultWithoutOrigin() throws Exception
		{
			start();

			call("GET", "/rest_ws/sol/api/1");

			assertNoCorsHeaders();
			assertEquals("\"x\"", responseBody.toString(StandardCharsets.UTF_8));
		}

		@Test
		@DisplayName("a setting with origins, request without Origin: still no Access-Control-* header")
		void listedSettingWithoutOrigin() throws Exception
		{
			settings.setProperty("rest_ws_allowed_origins", "https://app.example,*");
			start();

			call("GET", "/rest_ws/sol/api/1");

			assertNoCorsHeaders();
		}

		@Test
		@DisplayName("default preflight with Access-Control-Request-Headers: Authorization")
		void defaultPreflight() throws Exception
		{
			start();
			requestHeaders.put("Origin", "https://app.example");
			requestHeaders.put("Access-Control-Request-Method", "POST");
			requestHeaders.put("Access-Control-Request-Headers", "Authorization");

			call("OPTIONS", "/rest_ws/sol/api");

			assertEquals("*", responseHeaders.get("Access-Control-Allow-Origin"));
			String allowHeaders = responseHeaders.get("Access-Control-Allow-Headers");
			assertTrue(allowHeaders != null && allowHeaders.contains("Authorization"), String.valueOf(allowHeaders));
			assertEquals("GET, DELETE, POST, PUT, OPTIONS", responseHeaders.get("Access-Control-Allow-Methods"));
			assertEquals("1728000", responseHeaders.get("Access-Control-Max-Age"));
			assertNull(responseHeaders.get("Access-Control-Allow-Credentials"));
			assertNull(responseHeaders.get("Vary"));
		}

		@Test
		@DisplayName("a preflight without Origin gets no Access-Control-* header")
		void preflightWithoutOrigin() throws Exception
		{
			start();
			requestHeaders.put("Access-Control-Request-Method", "POST");
			requestHeaders.put("Access-Control-Request-Headers", "Authorization");

			call("OPTIONS", "/rest_ws/sol/api");

			assertNoCorsHeaders();
		}

		@Test
		@DisplayName("a listed origin gets the echoed origin, credentials and Vary: Origin")
		void explicitOrigin() throws Exception
		{
			settings.setProperty("rest_ws_allowed_origins", "https://app.example");
			start();
			requestHeaders.put("Origin", "https://app.example");

			call("GET", "/rest_ws/sol/api/1");

			assertEquals("https://app.example", responseHeaders.get("Access-Control-Allow-Origin"));
			assertEquals("true", responseHeaders.get("Access-Control-Allow-Credentials"));
			assertEquals("Origin", responseHeaders.get("Vary"));
			assertEquals("\"x\"", responseBody.toString(StandardCharsets.UTF_8));
		}

		@Test
		@DisplayName("an origin that is not listed, without *: no Access-Control-* headers but the request is served")
		void notListedWithoutStar() throws Exception
		{
			settings.setProperty("rest_ws_allowed_origins", "https://app.example");
			start();
			requestHeaders.put("Origin", "https://other.example");

			call("GET", "/rest_ws/sol/api/1");

			assertNoCorsHeaders();
			assertEquals("\"x\"", responseBody.toString(StandardCharsets.UTF_8));
			ArgumentCaptor<Object[]> args = ArgumentCaptor.forClass(Object[].class);
			verify(access).executeMethod(eq("scopes.api"), eq("ws_read"), args.capture(), eq(false));
		}

		@Test
		@DisplayName("a preflight from an origin that is not listed gets no Access-Control-* headers")
		void preflightNotListed() throws Exception
		{
			settings.setProperty("rest_ws_allowed_origins", "https://app.example");
			start();
			requestHeaders.put("Origin", "https://other.example");
			requestHeaders.put("Access-Control-Request-Method", "POST");
			requestHeaders.put("Access-Control-Request-Headers", "Authorization");

			call("OPTIONS", "/rest_ws/sol/api");

			assertNoCorsHeaders();
			assertEquals("TRACE, OPTIONS, GET, HEAD, POST", responseHeaders.get("Allow"));
		}

		@Test
		@DisplayName("not listed but * listed: the * form without credentials and Vary")
		void notListedWithStar() throws Exception
		{
			settings.setProperty("rest_ws_allowed_origins", "https://app.example, *");
			start();
			requestHeaders.put("Origin", "https://other.example");

			call("GET", "/rest_ws/sol/api/1");

			assertEquals("*", responseHeaders.get("Access-Control-Allow-Origin"));
			assertNull(responseHeaders.get("Access-Control-Allow-Credentials"));
			assertNull(responseHeaders.get("Vary"));
		}

		@Test
		@DisplayName("a lookalike host suffix of a listed origin gets no Access-Control-* headers")
		void lookalikeHost() throws Exception
		{
			settings.setProperty("rest_ws_allowed_origins", "https://app.example.com");
			start();
			requestHeaders.put("Origin", "https://app.example.com.evil.net");

			call("GET", "/rest_ws/sol/api/1");

			assertNoCorsHeaders();
			verify(access, never()).executeMethod(eq("scopes.api"), eq("ws_create"), any(), eq(false));
		}
	}
}
