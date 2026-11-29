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

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.ScheduledExecutorService;
import java.util.stream.Stream;

import org.apache.commons.fileupload2.core.DiskFileItem;
import org.apache.commons.pool2.BaseKeyedPooledObjectFactory;
import org.apache.commons.pool2.PooledObject;
import org.apache.commons.pool2.impl.DefaultPooledObject;
import org.apache.commons.pool2.impl.GenericKeyedObjectPool;
import org.jabsorb.serializer.UnmarshallException;
import org.json.JSONObject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mozilla.javascript.Function;

import com.servoy.extensions.plugins.rest_ws.RestWSClientPlugin;
import com.servoy.extensions.plugins.rest_ws.RestWSPlugin;
import com.servoy.extensions.plugins.rest_ws.servlets.RestWSServlet.WebServiceException;
import com.servoy.j2db.IApplication;
import com.servoy.j2db.IFormManager;
import com.servoy.j2db.persistence.Solution;
import com.servoy.j2db.plugins.ClientPluginAccessProvider;
import com.servoy.j2db.plugins.IClientPlugin;
import com.servoy.j2db.plugins.IPluginManager;
import com.servoy.j2db.plugins.IServerAccess;
import com.servoy.j2db.scripting.GlobalScope;
import com.servoy.j2db.scripting.IExecutingEnviroment;
import com.servoy.j2db.scripting.JSMap;
import com.servoy.j2db.scripting.ScopesScope;
import com.servoy.j2db.server.shared.IHeadlessClient;
import com.servoy.j2db.util.serialize.JSONSerializerWrapper;

import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.ServletOutputStream;
import jakarta.servlet.WriteListener;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * SVY-21895: the request body of POST, PUT and PATCH is read, buffered and decoded only after checkAuthorization succeeded, and
 * request/part charsets are checked against an allowlist (415 for anything else).
 * <p>
 * Same end to end setup as {@link RestWSServletTest} (mocked headless client, real servlet), plus recording seams: the servlet
 * subclass records checkAuthorization/decodeContent/decode, the plugin hands out a serializer that records fromJSON (and returns a
 * marker object instead of deserializing), the request input stream counts every access and read, and the client plugin records
 * every setRequestResponseContents call. All recorders delegate to the production code, the decisions stay in RestWSServlet.
 */
@SuppressWarnings("nls")
public class RestWSServletAuthBeforeBodyTest
{
	private static final String PATH = "/rest_ws/sol/api";
	private static final String JSON_BODY = "{}";
	private static final String WWW_AUTHENTICATE = "WWW-Authenticate";

	private final Properties settings = new Properties();
	private IServerAccess serverAccess;
	private CountingPlugin plugin;
	private CountingServlet servlet;
	private final CountingSerializer serializer = new CountingSerializer();
	/** what the (recording) serializer returns instead of a real deserialized object */
	private final Object decodedJson = new Object();

	private IHeadlessClient client;
	private ClientPluginAccessProvider access;
	private GlobalScope scope;
	private RecordingClientPlugin clientPlugin;
	private GenericKeyedObjectPool<String, IHeadlessClient> pool;

	private HttpServletRequest request;
	private HttpServletResponse response;
	private final ByteArrayOutputStream responseBody = new ByteArrayOutputStream();
	private final StringWriter responseWriter = new StringWriter();
	private final Map<String, String> requestHeaders = new HashMap<>();
	private final Map<String, String[]> parameters = new LinkedHashMap<>();

	/** ordered record of everything relevant that happened during a request */
	private final List<String> events = new ArrayList<>();
	/** number of client plugin contents seen by the ws_* script function, per function name */
	private final Map<String, Integer> contentsSeenByScript = new HashMap<>();
	private int inputStreamRequests;
	private int inputStreamReads;

	@TempDir
	Path tmp;

	// --- recording seams (all delegate to the production code) ---

	private final class CountingSerializer extends JSONSerializerWrapper
	{
		final List<Object> fromJsonInputs = new ArrayList<>();

		CountingSerializer()
		{
			super(false);
		}

		@Override
		public Object fromJSON(String data)
		{
			events.add("fromJSON");
			fromJsonInputs.add(data);
			return decodedJson;
		}

		@Override
		public Object fromJSON(JSONObject json)
		{
			events.add("fromJSON");
			fromJsonInputs.add(json);
			return decodedJson;
		}
	}

	private final class CountingPlugin extends RestWSPlugin
	{
		int serializerRequests;

		@Override
		public JSONSerializerWrapper getJSONSerializer()
		{
			serializerRequests++;
			return serializer;
		}
	}

	private final class CountingServlet extends RestWSServlet
	{
		int authorizationChecks;
		int decodeContentCalls;
		int decodeCalls;

		CountingServlet(RestWSPlugin restWSPlugin)
		{
			super("rest_ws", restWSPlugin);
		}

		@Override
		Object checkAuthorization(HttpServletRequest req, IHeadlessClient headlessClient, String solutionName, String scope_or_form) throws Exception
		{
			authorizationChecks++;
			events.add("checkAuthorization:enter");
			Object result = super.checkAuthorization(req, headlessClient, solutionName, scope_or_form);
			events.add("checkAuthorization:passed");
			return result;
		}

		@Override
		Object decodeContent(ContentType contentType, List<DiskFileItem> contents, HttpServletRequest req) throws Exception
		{
			decodeContentCalls++;
			events.add("decodeContent");
			return super.decodeContent(contentType, contents, req);
		}

		@Override
		Object decode(ContentType contentType, DiskFileItem body, String ch) throws UnmarshallException, IOException, WebServiceException
		{
			decodeCalls++;
			events.add("decode");
			return super.decode(contentType, body, ch);
		}
	}

	private static final class RecordingClientPlugin extends RestWSClientPlugin
	{
		/** each entry: request, response, copy of the contents (or null) */
		final List<Object[]> calls = new ArrayList<>();

		@Override
		public void setRequestResponseContents(HttpServletRequest req, HttpServletResponse resp, List<DiskFileItem> contents)
		{
			calls.add(new Object[] { req, resp, contents == null ? null : new ArrayList<>(contents) });
			super.setRequestResponseContents(req, resp, contents);
		}
	}

	@BeforeEach
	public void setUp() throws Exception
	{
		settings.setProperty("rest_ws_reload_solution_after_request", "false");
		settings.setProperty("servoy.ng_web_client.temp.uploadir", tmp.resolve("uploads").toString());
		serverAccess = mock(IServerAccess.class);
		when(serverAccess.getSettings()).thenReturn(settings);
		when(serverAccess.getExecutor()).thenReturn(mock(ScheduledExecutorService.class));
		plugin = new CountingPlugin();
		plugin.initialize(serverAccess);
		servlet = new CountingServlet(plugin);

		client = mock(IHeadlessClient.class);
		access = mock(ClientPluginAccessProvider.class);
		IApplication application = mock(IApplication.class);
		IExecutingEnviroment engine = mock(IExecutingEnviroment.class);
		ScopesScope scopes = mock(ScopesScope.class);
		scope = mock(GlobalScope.class);
		IFormManager formManager = mock(IFormManager.class);
		IPluginManager pluginManager = mock(IPluginManager.class);
		clientPlugin = new RecordingClientPlugin();
		Solution solution = mock(Solution.class);

		when(Boolean.valueOf(client.isValid())).thenReturn(Boolean.TRUE);
		when(client.getPluginAccess()).thenReturn(access);
		doAnswer(inv -> {
			((Runnable)inv.getArgument(0)).run();
			return null;
		}).when(client).invokeAndWait(any());
		when(access.getApplication()).thenReturn(application);
		when(access.getFormManager()).thenReturn(formManager);
		when(access.getPluginManager()).thenReturn(pluginManager);
		when(access.getUserProperties()).thenReturn(new HashMap<>());
		when(access.getSolutionName()).thenReturn("sol");
		when(pluginManager.getPlugin(IClientPlugin.class, "rest_ws")).thenReturn(clientPlugin);
		doAnswer(inv -> {
			((Runnable)inv.getArgument(0)).run();
			return null;
		}).when(application).invokeAndWait(any());
		when(application.getSolution()).thenReturn(solution);
		when(application.getScriptEngine()).thenReturn(engine);
		when(engine.getScopesScope()).thenReturn(scopes);
		when(scopes.getGlobalScope("api")).thenReturn(scope);

		pool = new GenericKeyedObjectPool<>(new BaseKeyedPooledObjectFactory<String, IHeadlessClient>()
		{
			@Override
			public IHeadlessClient create(String key)
			{
				return client;
			}

			@Override
			public PooledObject<IHeadlessClient> wrap(IHeadlessClient value)
			{
				return new DefaultPooledObject<>(value);
			}
		});
		pool.setMaxTotalPerKey(1);
		pool.setBlockWhenExhausted(false);
		Field field = RestWSPlugin.class.getDeclaredField("clientPool");
		field.setAccessible(true);
		field.set(plugin, pool);

		request = mock(HttpServletRequest.class);
		response = mock(HttpServletResponse.class);
		when(request.getHeader(anyString())).thenAnswer(inv -> requestHeaders.get(inv.getArgument(0)));
		when(request.getParameterMap()).thenAnswer(inv -> parameters);
		when(request.getContextPath()).thenReturn("/ctx");
		when(request.getServletPath()).thenReturn("/servoy-service");
		when(request.getProtocol()).thenReturn("HTTP/1.1");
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
		when(response.getWriter()).thenReturn(new PrintWriter(responseWriter));
	}

	@AfterEach
	public void tearDown()
	{
		servlet.destroy();
		pool.close();
	}

	// --- helpers ---

	private static String wsMethod(String httpMethod)
	{
		return switch (httpMethod)
		{
			case "POST" -> "ws_create";
			case "PUT" -> "ws_update";
			case "PATCH" -> "ws_patch";
			case "GET" -> "ws_read";
			case "DELETE" -> "ws_delete";
			default -> throw new IllegalArgumentException(httpMethod);
		};
	}

	/**
	 * Defines a script function in the api scope; calling it records its name and how many contents the client plugin exposes.
	 */
	private void script(String name, Object result) throws Exception
	{
		when(scope.get(name)).thenReturn(mock(Function.class));
		when(access.executeMethod(eq("scopes.api"), eq(name), any(), eq(false))).thenAnswer(inv -> {
			events.add(name);
			List<DiskFileItem> contents = clientPlugin.getContents();
			contentsSeenByScript.put(name, Integer.valueOf(contents == null ? -1 : contents.size()));
			return result;
		});
	}

	private Object[] argsOf(String name) throws Exception
	{
		ArgumentCaptor<Object[]> args = ArgumentCaptor.forClass(Object[].class);
		verify(access).executeMethod(eq("scopes.api"), eq(name), args.capture(), eq(false));
		return args.getValue();
	}

	private void verifyNotExecuted(String name) throws Exception
	{
		verify(access, never()).executeMethod(eq("scopes.api"), eq(name), any(), anyBoolean());
	}

	private static String basic(String user, String password)
	{
		return "Basic " + Base64.getEncoder().encodeToString(bytes(user + ":" + password));
	}

	private static byte[] bytes(String s)
	{
		return s.getBytes(StandardCharsets.UTF_8);
	}

	private void call(String httpMethod, String contentType, byte[] body) throws Exception
	{
		call(httpMethod, PATH, contentType, body);
	}

	private void call(String httpMethod, String path, String contentType, byte[] body) throws Exception
	{
		when(request.getMethod()).thenReturn(httpMethod);
		when(request.getPathInfo()).thenReturn(path);
		when(request.getRequestURI()).thenReturn("/ctx/servoy-service" + path);
		if (contentType != null)
		{
			requestHeaders.put("Content-Type", contentType);
			when(request.getContentType()).thenReturn(contentType);
		}
		byte[] content = body == null ? new byte[0] : body;
		when(Long.valueOf(request.getContentLengthLong())).thenReturn(Long.valueOf(content.length));
		when(Integer.valueOf(request.getContentLength())).thenReturn(Integer.valueOf(content.length));
		ByteArrayInputStream in = new ByteArrayInputStream(content);
		ServletInputStream stream = new ServletInputStream()
		{
			@Override
			public int read()
			{
				inputStreamReads++;
				return in.read();
			}

			@Override
			public int read(byte[] b, int off, int len)
			{
				inputStreamReads++;
				return in.read(b, off, len);
			}

			@Override
			public boolean isFinished()
			{
				return in.available() == 0;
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
		};
		// doAnswer instead of when(..) so that stubbing itself is not an invocation of getInputStream
		doAnswer(inv -> {
			inputStreamRequests++;
			events.add("getInputStream");
			return stream;
		}).when(request).getInputStream();
		servlet.service(request, response);
	}

	/**
	 * The request body was never accessed, read, buffered or decoded.
	 */
	private void assertBodyNotTouched()
	{
		assertAll("request body must not be touched",
			() -> assertEquals(0, inputStreamRequests, "getInputStream() calls"),
			() -> assertEquals(0, inputStreamReads, "reads on the request input stream"),
			() -> verify(request, never()).getInputStream(),
			() -> verify(request, never()).getReader(),
			() -> verify(request, never()).getParts(),
			// a real container reads a form-urlencoded body to answer these
			() -> verify(request, never()).getParameterMap(),
			() -> verify(request, never()).getParameter(anyString()),
			() -> verify(request, never()).getParameterNames(),
			() -> verify(request, never()).getParameterValues(anyString()),
			() -> assertEquals(0, servlet.decodeContentCalls, "decodeContent calls"),
			() -> assertEquals(0, servlet.decodeCalls, "decode calls"),
			() -> assertEquals(0, plugin.serializerRequests, "getJSONSerializer calls"),
			() -> assertEquals(List.of(), serializer.fromJsonInputs, "fromJSON calls"),
			() -> assertTrue(clientPlugin.calls.stream().allMatch(c -> c[2] == null || ((List< ? >)c[2]).isEmpty()),
				"no parsed contents handed to the client plugin"));
	}

	private static String multipart(String... parts)
	{
		StringBuilder sb = new StringBuilder();
		for (String part : parts)
		{
			sb.append("--XyZ\r\n").append(part).append("\r\n");
		}
		return sb.append("--XyZ--\r\n").toString();
	}

	private static final String MULTIPART_CONTENT_TYPE = "multipart/form-data; boundary=XyZ";
	private static final String FIELD_PART = "Content-Disposition: form-data; name=\"field\"\r\n\r\nvalue";
	private static final String JSON_PART = "Content-Disposition: form-data; name=\"json\"\r\nContent-Type: application/json\r\n\r\n" + JSON_BODY;
	private static final String FILE_PART = "Content-Disposition: form-data; name=\"file\"; filename=\"a.txt\"\r\nContent-Type: text/plain\r\n\r\nAAA";

	// --- 1. failing authorization: 401/403 and the body is never touched ---

	@Nested
	@DisplayName("failing authorization never touches the request body")
	class FailingAuthorization
	{
		@ParameterizedTest(name = "{0}")
		@ValueSource(strings = { "POST", "PUT", "PATCH" })
		@DisplayName("missing credentials give 401 with WWW-Authenticate, body not read or decoded")
		void missingCredentials(String httpMethod) throws Exception
		{
			script(wsMethod(httpMethod), "ok");
			script("ws_authenticate", Boolean.TRUE);

			call(httpMethod, "application/json", bytes(JSON_BODY));

			verify(response).setStatus(HttpServletResponse.SC_UNAUTHORIZED);
			verify(response).setHeader(WWW_AUTHENTICATE, "Basic realm=\"sol\"");
			assertEquals(1, servlet.authorizationChecks);
			assertBodyNotTouched();
			verifyNotExecuted("ws_authenticate");
			verifyNotExecuted(wsMethod(httpMethod));
		}

		@ParameterizedTest(name = "{0}")
		@ValueSource(strings = { "POST", "PUT", "PATCH" })
		@DisplayName("credentials denied by ws_authenticate give 401, body not read or decoded")
		void deniedCredentials(String httpMethod) throws Exception
		{
			script(wsMethod(httpMethod), "ok");
			script("ws_authenticate", Boolean.FALSE);
			requestHeaders.put("Authorization", basic("john", "wrong"));

			call(httpMethod, "application/json", bytes(JSON_BODY));

			verify(response).setStatus(HttpServletResponse.SC_UNAUTHORIZED);
			verify(response).setHeader(WWW_AUTHENTICATE, "Basic realm=\"sol\"");
			// ws_authenticate really ran (and denied), still nothing of the body was touched
			assertArrayEquals(new Object[] { "john", "wrong" }, argsOf("ws_authenticate"));
			assertBodyNotTouched();
			verifyNotExecuted(wsMethod(httpMethod));
		}

		@ParameterizedTest(name = "{0}")
		@ValueSource(strings = { "POST", "PUT", "PATCH" })
		@DisplayName("a user outside the authorized groups gets 403 without WWW-Authenticate, body not read or decoded")
		void userOutsideAuthorizedGroups(String httpMethod) throws Exception
		{
			settings.setProperty("rest_ws_plugin_authorized_groups", "admins");
			script(wsMethod(httpMethod), "ok");
			when(serverAccess.checkPasswordForUserName("john", "secret")).thenReturn("uid-1");
			when(serverAccess.getUserGroups("uid-1")).thenReturn(new String[] { "users" });
			requestHeaders.put("Authorization", basic("john", "secret"));

			call(httpMethod, "application/json", bytes(JSON_BODY));

			verify(response).setStatus(HttpServletResponse.SC_FORBIDDEN);
			verify(response, never()).setHeader(eq(WWW_AUTHENTICATE), anyString());
			verify(serverAccess).getUserGroups("uid-1");
			assertBodyNotTouched();
			verifyNotExecuted(wsMethod(httpMethod));
		}

		@ParameterizedTest(name = "{0}")
		@ValueSource(strings = { "application/json", "application/xml", "text/plain", "application/x-www-form-urlencoded", "application/octet-stream" })
		@DisplayName("every body content type: a POST with missing credentials does not read the body")
		void everyContentType(String contentType) throws Exception
		{
			script("ws_create", "ok");
			script("ws_authenticate", Boolean.TRUE);

			call("POST", contentType, bytes(JSON_BODY));

			verify(response).setStatus(HttpServletResponse.SC_UNAUTHORIZED);
			assertBodyNotTouched();
			verifyNotExecuted("ws_create");
		}

		@ParameterizedTest(name = "{0}")
		@ValueSource(strings = { "PUT", "PATCH" })
		@DisplayName("an empty body with missing credentials gives 401 with WWW-Authenticate, not 204")
		void emptyBodyWithMissingCredentials(String httpMethod) throws Exception
		{
			script(wsMethod(httpMethod), "ok");
			script("ws_authenticate", Boolean.TRUE);

			call(httpMethod, null, null);

			verify(response).setStatus(HttpServletResponse.SC_UNAUTHORIZED);
			verify(response).setHeader(WWW_AUTHENTICATE, "Basic realm=\"sol\"");
			verify(response, never()).setStatus(HttpServletResponse.SC_NO_CONTENT);
			assertBodyNotTouched();
			verifyNotExecuted(wsMethod(httpMethod));
		}
	}

	// --- 2. successful authorization: decoded once, passed as first argument, contents handed over and cleared ---

	@ParameterizedTest(name = "{0}")
	@ValueSource(strings = { "POST", "PUT", "PATCH" })
	@DisplayName("successful authorization: body decoded exactly once, passed as first argument, contents set and cleared")
	public void successfulAuthorizationDecodesOnce(String httpMethod) throws Exception
	{
		String ws = wsMethod(httpMethod);
		script(ws, null);
		script("ws_authenticate", Boolean.TRUE);
		requestHeaders.put("Authorization", basic("john", "secret"));

		call(httpMethod, "application/json", bytes(JSON_BODY));

		verify(response, never()).setStatus(anyInt());
		assertEquals(1, servlet.authorizationChecks, "checkAuthorization calls");
		assertEquals(1, inputStreamRequests, "getInputStream calls");
		assertEquals(1, servlet.decodeContentCalls, "decodeContent calls");
		assertEquals(1, servlet.decodeCalls, "decode calls");
		assertEquals(List.of(JSON_BODY), serializer.fromJsonInputs, "fromJSON calls");

		Object[] args = argsOf(ws);
		assertEquals(1, args.length);
		assertSame(decodedJson, args[0], "the decoded body is the first argument of " + ws);

		// the parsed contents were available to the script and are cleared afterwards
		assertEquals(Integer.valueOf(1), contentsSeenByScript.get(ws));
		assertEquals(3, clientPlugin.calls.size(), "setRequestResponseContents calls");
		Object[] before = clientPlugin.calls.get(0);
		Object[] decoded = clientPlugin.calls.get(1);
		Object[] cleared = clientPlugin.calls.get(2);
		assertSame(request, before[0]);
		assertEquals(List.of(), before[2], "no contents before authorization");
		assertSame(request, decoded[0]);
		assertSame(before[1], decoded[1]);
		assertEquals(1, ((List< ? >)decoded[2]).size(), "the parsed body is handed to the client plugin");
		assertArrayEquals(new Object[] { null, null, null }, cleared);
		assertNull(clientPlugin.getContents());
	}

	@Test
	@DisplayName("a text body without charset is decoded as UTF-8 and passed as first argument")
	public void textBodyWithoutCharsetDefaultsToUtf8() throws Exception
	{
		script("ws_create", null);
		String text = "h\u00e9 \u20ac";

		call("POST", "text/plain", text.getBytes(StandardCharsets.UTF_8));

		verify(response, never()).setStatus(anyInt());
		assertEquals(1, servlet.decodeCalls, "decode calls");
		assertEquals(List.of(), serializer.fromJsonInputs, "text is not deserialized");
		assertEquals(text, argsOf("ws_create")[0]);
	}

	@ParameterizedTest(name = "{0}")
	@ValueSource(strings = { "PUT", "PATCH" })
	@DisplayName("an empty body with successful authorization gives 204 without decoding")
	public void emptyBodyWithSuccessfulAuthorization(String httpMethod) throws Exception
	{
		script(wsMethod(httpMethod), "ok");
		script("ws_authenticate", Boolean.TRUE);
		requestHeaders.put("Authorization", basic("john", "secret"));

		call(httpMethod, null, null);

		verify(response).setStatus(HttpServletResponse.SC_NO_CONTENT);
		verify(response, never()).setStatus(HttpServletResponse.SC_UNAUTHORIZED);
		assertEquals(1, servlet.authorizationChecks, "checkAuthorization calls");
		assertEquals(1, inputStreamRequests, "the (empty) body is read after authorization");
		assertEquals(0, servlet.decodeContentCalls, "decodeContent calls");
		assertEquals(0, servlet.decodeCalls, "decode calls");
		assertEquals(List.of(), serializer.fromJsonInputs, "fromJSON calls");
		verifyNotExecuted(wsMethod(httpMethod));
	}

	// --- 3. multipart ---

	@Test
	@DisplayName("multipart POST with failing authorization: request stream never read, no part decoded")
	public void multipartWithFailingAuthorization() throws Exception
	{
		settings.setProperty("rest_ws_use_jsupload_for_binary_data", "false");
		script("ws_create", "ok");
		script("ws_authenticate", Boolean.FALSE);
		requestHeaders.put("Authorization", basic("john", "wrong"));

		call("POST", MULTIPART_CONTENT_TYPE, bytes(multipart(FIELD_PART, JSON_PART)));

		verify(response).setStatus(HttpServletResponse.SC_UNAUTHORIZED);
		assertBodyNotTouched();
		verifyNotExecuted("ws_create");
	}

	@Test
	@DisplayName("multipart POST with successful authorization: every part is decoded")
	public void multipartWithSuccessfulAuthorization() throws Exception
	{
		settings.setProperty("rest_ws_use_jsupload_for_binary_data", "false");
		script("ws_create", null);
		script("ws_authenticate", Boolean.TRUE);
		requestHeaders.put("Authorization", basic("john", "secret"));

		call("POST", MULTIPART_CONTENT_TYPE, bytes(multipart(FIELD_PART, JSON_PART)));

		verify(response, never()).setStatus(anyInt());
		assertTrue(inputStreamRequests > 0 && inputStreamReads > 0, "the request stream is read after authorization");
		assertEquals(1, servlet.decodeContentCalls, "decodeContent calls");
		assertEquals(2, servlet.decodeCalls, "one decode per part");
		assertEquals(List.of(JSON_BODY), serializer.fromJsonInputs, "the json part is deserialized");
		Object[] parts = (Object[])argsOf("ws_create")[0];
		assertEquals(2, parts.length);
		assertEquals("value", ((JSMap< ? , ? >)parts[0]).get("value"));
		assertSame(decodedJson, ((JSMap< ? , ? >)parts[1]).get("value"));
		assertEquals(Integer.valueOf(2), contentsSeenByScript.get("ws_create"));
	}

	// --- 4. charset allowlist ---

	@ParameterizedTest(name = "[{0}] -> {1}")
	@CsvSource(delimiter = '|', value = { //
		"UTF-8 | UTF-8", //
		"US-ASCII | US-ASCII", //
		"ISO-8859-1 | ISO-8859-1", //
		"UTF-16 | UTF-16", //
		"UTF-16BE | UTF-16BE", //
		"UTF-16LE | UTF-16LE", //
		"windows-1252 | windows-1252", //
		"utf8 | UTF-8", //
		"utf-8 | UTF-8", //
		"Utf-8 | UTF-8", //
		"latin1 | ISO-8859-1", //
		"iso-8859-1 | ISO-8859-1", //
		"ascii | US-ASCII", //
		"cp1252 | windows-1252", //
		"WINDOWS-1252 | windows-1252", //
		"utf-16le | UTF-16LE", //
		"'\"UTF-8\"' | UTF-8", //
		"'\"latin1\"' | ISO-8859-1", //
		"'  utf-8  ' | UTF-8" })
	@DisplayName("checkCharset accepts the allowlist and its aliases and returns the canonical name")
	public void checkCharsetAccepts(String charset, String canonical) throws Exception
	{
		assertEquals(canonical, RestWSServlet.checkCharset(charset));
	}

	static Stream<String> rejectedCharsets()
	{
		return Stream.of( //
			"ISO-8859-2", // supported by the JDK, not on the allowlist
			"KOI8-R", //
			"IBM037", // EBCDIC family, given as a plain charset name
			"IBM500", //
			"cp037", //
			"UTF-32", //
			"UTF-32LE", //
			"x-unknown-charset-name", // unknown
			"UTF 8", // illegal name: space
			"UTF\u0001-8", // illegal name: control character (embedded, leading/trailing ones are trimmed)
			"UTF-\t8", //
			"", // empty
			"\"\"", // empty after removing the quotes
			"   ");
	}

	@ParameterizedTest(name = "[{0}]")
	@MethodSource("rejectedCharsets")
	@DisplayName("checkCharset rejects everything outside the allowlist with 415 and does not echo the value")
	public void checkCharsetRejects(String charset)
	{
		WebServiceException e = assertThrows(WebServiceException.class, () -> RestWSServlet.checkCharset(charset));
		assertEquals(HttpServletResponse.SC_UNSUPPORTED_MEDIA_TYPE, e.httpResponseCode);
		assertEquals("Unsupported charset", e.getMessage());
		if (!charset.isBlank())
		{
			assertFalse(e.getMessage().contains(charset.trim()), "the rejected value is not echoed");
		}
	}

	@Test
	@DisplayName("checkCharset rejects null with 415")
	public void checkCharsetRejectsNull()
	{
		WebServiceException e = assertThrows(WebServiceException.class, () -> RestWSServlet.checkCharset(null));
		assertEquals(HttpServletResponse.SC_UNSUPPORTED_MEDIA_TYPE, e.httpResponseCode);
	}

	// --- 5. disallowed charsets end to end: 415, not 500, nothing deserialized ---

	static Stream<Arguments> methodsAndDisallowedCharsets()
	{
		List<Arguments> args = new ArrayList<>();
		for (String m : new String[] { "POST", "PUT", "PATCH" })
		{
			for (String cs : new String[] { "ISO-8859-2", "UTF-32", "IBM037", "x-unknown-charset-name" })
			{
				args.add(Arguments.of(m, cs));
			}
		}
		return args.stream();
	}

	@ParameterizedTest(name = "{0} charset={1}")
	@MethodSource("methodsAndDisallowedCharsets")
	@DisplayName("a disallowed request charset gives 415, the body is not read or decoded and the value is not echoed")
	public void disallowedRequestCharset(String httpMethod, String charset) throws Exception
	{
		script(wsMethod(httpMethod), "ok");

		call(httpMethod, "application/json; charset=" + charset, bytes(JSON_BODY));

		verify(response).setStatus(HttpServletResponse.SC_UNSUPPORTED_MEDIA_TYPE);
		verify(response, never()).setStatus(HttpServletResponse.SC_INTERNAL_SERVER_ERROR);
		// header-only check before the client is even taken from the pool
		assertEquals(0, servlet.authorizationChecks, "checkAuthorization calls");
		assertBodyNotTouched();
		verifyNotExecuted(wsMethod(httpMethod));
		assertEquals("", responseWriter.toString());
		assertEquals(0, responseBody.size());
	}

	@Test
	@DisplayName("a multipart part with a disallowed charset gives 415, the part is not deserialized")
	public void multipartPartWithDisallowedCharset() throws Exception
	{
		settings.setProperty("rest_ws_use_jsupload_for_binary_data", "false");
		script("ws_create", "ok");
		String jsonPart = "Content-Disposition: form-data; name=\"json\"\r\nContent-Type: application/json; charset=ISO-8859-2\r\n\r\n" + JSON_BODY;

		call("POST", MULTIPART_CONTENT_TYPE, bytes(multipart(jsonPart)));

		verify(response).setStatus(HttpServletResponse.SC_UNSUPPORTED_MEDIA_TYPE);
		verify(response, never()).setStatus(HttpServletResponse.SC_INTERNAL_SERVER_ERROR);
		assertEquals(0, servlet.decodeCalls, "decode calls");
		assertEquals(List.of(), serializer.fromJsonInputs, "fromJSON calls");
		verifyNotExecuted("ws_create");
		assertEquals("", responseWriter.toString());
		assertEquals(0, responseBody.size());
	}

	@Test
	@DisplayName("a multipart file part with a disallowed charset gives 415 (JSUpload mode)")
	public void multipartFilePartWithDisallowedCharset() throws Exception
	{
		script("ws_create", "ok");
		String filePart = "Content-Disposition: form-data; name=\"file\"; filename=\"a.txt\"\r\nContent-Type: text/plain; charset=UTF-32\r\n\r\nAAA";

		call("POST", MULTIPART_CONTENT_TYPE, bytes(multipart(FIELD_PART, filePart)));

		verify(response).setStatus(HttpServletResponse.SC_UNSUPPORTED_MEDIA_TYPE);
		verify(response, never()).setStatus(HttpServletResponse.SC_INTERNAL_SERVER_ERROR);
		assertEquals(List.of(), serializer.fromJsonInputs, "fromJSON calls");
		verifyNotExecuted("ws_create");
		assertEquals("", responseWriter.toString());
		assertEquals(0, responseBody.size());
	}

	@Test
	@DisplayName("a multipart form field with a disallowed charset gives 415, no silent fallback (form-field branch)")
	public void multipartFormFieldWithDisallowedCharset() throws Exception
	{
		script("ws_create", "ok");
		String fieldPart = "Content-Disposition: form-data; name=\"field\"\r\nContent-Type: text/plain; charset=ISO-8859-2\r\n\r\nvalue";

		// JSUpload mode with a file part: form fields are decoded in the form-field branch only
		call("POST", MULTIPART_CONTENT_TYPE, bytes(multipart(fieldPart, FILE_PART)));

		verify(response).setStatus(HttpServletResponse.SC_UNSUPPORTED_MEDIA_TYPE);
		verify(response, never()).setStatus(HttpServletResponse.SC_INTERNAL_SERVER_ERROR);
		assertEquals(List.of(), serializer.fromJsonInputs, "fromJSON calls");
		verifyNotExecuted("ws_create");
		assertEquals("", responseWriter.toString());
		assertEquals(0, responseBody.size());
	}

	@Test
	@DisplayName("a multipart form field with an allowed charset is still accepted (form-field branch)")
	public void multipartFormFieldWithAllowedCharset() throws Exception
	{
		script("ws_create", null);
		String fieldPart = "Content-Disposition: form-data; name=\"field\"\r\nContent-Type: text/plain; charset=latin1\r\n\r\nvalue";

		call("POST", MULTIPART_CONTENT_TYPE, bytes(multipart(fieldPart, FILE_PART)));

		verify(response, never()).setStatus(anyInt());
		Object[] parts = (Object[])argsOf("ws_create")[0];
		assertEquals(1, parts.length);
		com.servoy.j2db.scripting.JSUpload upload = assertInstanceOf(com.servoy.j2db.scripting.JSUpload.class, ((JSMap< ? , ? >)parts[0]).get("value"));
		assertEquals("value", upload.getFieldValue("field"));
	}

	// --- 6. ordering ---

	@Test
	@DisplayName("authorization (including ws_authenticate) completes before the body is read and decoded")
	public void authorizationHappensBeforeAnyBodyAccess() throws Exception
	{
		script("ws_create", null);
		script("ws_authenticate", Boolean.TRUE);
		requestHeaders.put("Authorization", basic("john", "secret"));

		call("POST", "application/json", bytes(JSON_BODY));

		assertEquals(List.of( //
			"checkAuthorization:enter", //
			"ws_authenticate", //
			"checkAuthorization:passed", //
			"getInputStream", //
			"decodeContent", //
			"decode", //
			"fromJSON", //
			"ws_create"), events);
	}

	// --- regression: requests without a body ---

	@Test
	@DisplayName("GET still reaches ws_read with the path arguments, no body access")
	public void getIsUnchanged() throws Exception
	{
		script("ws_read", "x");

		call("GET", PATH + "/1", null, null);

		assertArrayEquals(new Object[] { "1" }, argsOf("ws_read"));
		assertEquals("\"x\"", responseBody.toString(StandardCharsets.UTF_8));
		verify(response, never()).setStatus(anyInt());
		assertEquals(1, servlet.authorizationChecks);
		assertEquals(0, inputStreamRequests);
		assertEquals(0, servlet.decodeContentCalls);
	}

	@Test
	@DisplayName("DELETE still reaches ws_delete with the path arguments, no body access")
	public void deleteIsUnchanged() throws Exception
	{
		script("ws_delete", Boolean.TRUE);

		call("DELETE", PATH + "/1", null, null);

		assertArrayEquals(new Object[] { "1" }, argsOf("ws_delete"));
		assertEquals(0, responseBody.size());
		verify(response, never()).setStatus(anyInt());
		assertEquals(1, servlet.authorizationChecks);
		assertEquals(0, inputStreamRequests);
		assertEquals(0, servlet.decodeContentCalls);
	}
}
