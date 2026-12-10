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
package com.servoy.extensions.plugins.http;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.mockito.Mockito.mock;

import java.time.Duration;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;

import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.core5.concurrent.BasicFuture;
import org.apache.hc.core5.util.Timeout;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.servoy.j2db.plugins.IClientPluginAccess;

/**
 * SVY-21951: a request whose future is never completed (the IO reactor/connection is gone, so no HC5 timeout can fire) must not
 * block the calling thread forever. The wait is bounded, the future is cancelled and the script gets an error response.
 * No network: {@link FakeAsyncClient#hang()} never completes the future; the bound is shortened through the
 * package-private {@code maxWaitMillis()} seam, so the tests do not wait.
 */
public class HttpRequestWaitTest
{
	private static final String URL = "http://api.example/hang";
	/** shortened bound used by the tests instead of the real minutes */
	private static final long SHORT_WAIT_MILLIS = 100;

	private HttpPlugin plugin;
	private FakeAsyncClient http;
	private RequestConfig.Builder config;

	@BeforeEach
	public void setUp() throws Exception
	{
		plugin = new HttpPlugin();
		plugin.initialize(mock(IClientPluginAccess.class));
		http = new FakeAsyncClient();
		config = RequestConfig.custom();
	}

	@AfterEach
	public void tearDown() throws Exception
	{
		plugin.unload();
	}

	/** A get request that only waits {@link #SHORT_WAIT_MILLIS} instead of the real bound. */
	private GetRequest quickGet()
	{
		return new GetRequest(URL, http, plugin, config, null)
		{
			@Override
			long maxWaitMillis()
			{
				return SHORT_WAIT_MILLIS;
			}
		};
	}

	@Test
	public void aRequestThatNeverCompletesReturnsAnErrorResponseInsteadOfBlocking()
	{
		http.hang();

		Response response = assertTimeoutPreemptively(Duration.ofSeconds(10), () -> quickGet().js_executeRequest());

		assertTrue(response.js_getException().startsWith("No response received for GET /hang"), response.js_getException());
		assertEquals(0, response.js_getStatusCode());
		assertEquals(1, http.exchanges.size(), "the request was really sent");
	}

	@Test
	public void theHungFutureIsCancelled()
	{
		http.hang();

		quickGet().js_executeRequest();

		assertTrue(http.lastFuture.isCancelled());
	}

	@Test
	public void awaitResultThrowsAnExecutionExceptionWithTheTimeoutAsCause()
	{
		BasicFuture<FileOrTextHttpResponse> never = new BasicFuture<>(null);

		ExecutionException e = assertThrows(ExecutionException.class,
			() -> new GetRequest(URL, http, plugin, config, null).awaitResult(never, SHORT_WAIT_MILLIS));

		assertTrue(e.getCause() instanceof java.util.concurrent.TimeoutException);
		assertTrue(e.getMessage().contains("within 0 seconds"), e.getMessage());
		assertTrue(never.isCancelled());
	}

	@Test
	public void awaitResultReturnsACompletedFutureImmediately() throws Exception
	{
		BasicFuture<FileOrTextHttpResponse> done = new BasicFuture<>(null);
		FileOrTextHttpResponse result = new FileOrTextHttpResponse(200);
		done.completed(result);

		assertEquals(result, new GetRequest(URL, http, plugin, config, null).awaitResult(done, SHORT_WAIT_MILLIS));
		assertFalse(done.isCancelled());
	}

	@Test
	public void aNormalResponseIsNotAffectedByTheBoundedWait()
	{
		http.respond(200, "text/plain", "hello".getBytes());

		Response response = quickGet().js_executeRequest();

		assertEquals(200, response.js_getStatusCode());
		assertNull(response.js_getException());
		assertEquals("hello", response.js_getResponseBody());
	}

	// --- the bound that is used when nothing is overridden ---

	@Test
	public void withoutAConfiguredTimeoutTheDefaultBoundIsTenMinutes()
	{
		assertEquals(600_000, new GetRequest(URL, http, plugin, config, null).maxWaitMillis());
	}

	@Test
	public void aConfiguredTimeoutGivesResponsePlusConnectPlusMargin()
	{
		GetRequest request = new GetRequest(URL, http, plugin, config, null);
		request.getMethod().setConfig(RequestConfig.custom().setResponseTimeout(Timeout.ofMilliseconds(5000)).setConnectTimeout(
			Timeout.ofMilliseconds(2000)).build());

		assertEquals(5000 + 2000 + BaseRequest.WAIT_MARGIN_MILLIS, request.maxWaitMillis());
	}

	@Test
	public void aZeroResponseTimeoutMeansNoConfiguredTimeoutSoTheDefaultBoundApplies()
	{
		GetRequest request = new GetRequest(URL, http, plugin, config, null);
		request.getMethod().setConfig(RequestConfig.custom().setResponseTimeout(Timeout.ofMilliseconds(0)).build());

		assertEquals(600_000, request.maxWaitMillis());
	}

	@Test
	public void aFutureTypeIsUsableThroughTheFutureInterface() throws Exception
	{
		// awaitResult takes the Future interface, so any Future implementation (not only BasicFuture) is bounded
		Future<FileOrTextHttpResponse> never = new java.util.concurrent.CompletableFuture<>();

		assertThrows(ExecutionException.class, () -> new GetRequest(URL, http, plugin, config, null).awaitResult(never, SHORT_WAIT_MILLIS));
		assertTrue(never.isCancelled());
	}
}
