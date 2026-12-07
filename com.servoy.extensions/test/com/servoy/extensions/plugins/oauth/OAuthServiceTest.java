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
package com.servoy.extensions.plugins.oauth;

import static com.servoy.extensions.plugins.oauth.OAuthTestSupport.decode;
import static com.servoy.extensions.plugins.oauth.OAuthTestSupport.object;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.github.scribejava.core.builder.ServiceBuilder;
import com.github.scribejava.core.model.Verb;
import com.github.scribejava.core.oauth.AccessTokenRequestParams;

/**
 * OAuthService against a scribejava service whose transport is a {@link FakeHttpClient}: token requests, refresh,
 * expiry, signed resource requests and the response types. No network.
 */
public class OAuthServiceTest
{
	private static final String AUTH = "https://auth.example/authorize";
	private static final String TOKEN = "https://auth.example/token";

	private FakeHttpClient http;

	@BeforeEach
	public void setUp()
	{
		http = new FakeHttpClient();
	}

	private OAuthService service(String state, CustomApiBuilder api)
	{
		return new OAuthService(new ServiceBuilder("client-id").apiSecret("secret").callback("https://example.com/cb").defaultScope("read")
			.httpClient(http).build(api.build()), state);
	}

	private OAuthService service()
	{
		return service(null, new CustomApiBuilder(AUTH, TOKEN));
	}

	private OAuthService serviceWithToken(Integer expiresIn, String refreshToken) throws Exception
	{
		OAuthService service = service();
		http.token("at-1", expiresIn, refreshToken, "read");
		service.setAccessToken("the-code");
		return service;
	}

	// --- authorization url ---

	@Test
	public void authorizationUrlUsesTheStateAndAdditionalParameters()
	{
		OAuthService service = service("st4te", new CustomApiBuilder(AUTH, TOKEN));

		String plain = decode(service.getAuthorizationURL());
		String extra = decode(service.getAuthorizationURL(object("prompt", "consent")));

		assertTrue(plain.startsWith(AUTH + "?"), plain);
		assertTrue(plain.contains("state=st4te") && plain.contains("scope=read"), plain);
		assertTrue(extra.contains("prompt=consent") && extra.contains("state=st4te"), extra);
		assertEquals(plain, decode(service.getAuthorizationURL(null)));
		assertFalse(decode(service().getAuthorizationURL()).contains("state="));
		assertNotNull(service.getAuthorizatinUrlBuilder());
	}

	// --- access token ---

	@Test
	public void setAccessTokenExchangesTheCode() throws Exception
	{
		OAuthService service = serviceWithToken(Integer.valueOf(3600), "rt-1");

		assertEquals("at-1", service.getAccessToken());
		assertEquals("rt-1", service.getRefreshToken());
		assertEquals(3600, service.getAccessTokenLifetime());
		long left = service.getAccessExpiresIn();
		assertTrue(left > 3590 && left <= 3600, String.valueOf(left));
		assertFalse(service.isAccessTokenExpired());
		FakeHttpClient.Request request = http.last();
		assertEquals(Verb.POST, request.verb());
		assertEquals(TOKEN, request.url());
		assertTrue(request.body().contains("code=the-code"), request.body());
		assertTrue(request.body().contains("grant_type=authorization_code"), request.body());
		assertTrue(request.headers().get("Authorization").startsWith("Basic "), request.headers().toString());
	}

	@Test
	public void setAccessTokenWithAScope() throws Exception
	{
		OAuthService service = service();
		http.token("at-2", null, null, null);

		service.setAccessToken("c", "write");

		assertEquals("at-2", service.getAccessToken());
		assertTrue(http.last().body().contains("scope=write"), http.last().body());
	}

	@Test
	public void setAccessTokenWithPkceParameters() throws Exception
	{
		OAuthService service = service();
		http.token("at-3", Integer.valueOf(60), null, null);

		service.setAccessToken(AccessTokenRequestParams.create("c").pkceCodeVerifier("verifier-123"));

		assertEquals("at-3", service.getAccessToken());
		assertTrue(http.last().body().contains("code_verifier=verifier-123"), http.last().body());
	}

	@Test
	public void aFailingTokenRequestIsReportedWithAGenericMessage()
	{
		OAuthService service = service();
		http.fail(new IOException("connection refused")).fail(new IOException("down")).fail(new IOException("down"));

		Exception e = assertThrows(Exception.class, () -> service.setAccessToken("c"));
		assertEquals("Could not set the access token. See the log for more details", e.getMessage());
		assertThrows(Exception.class, () -> service.setAccessToken("c", "s"));
		assertThrows(Exception.class, () -> service.setAccessToken(AccessTokenRequestParams.create("c")));
		assertNull(service.getAccessToken());
	}

	private static final String ERROR_WITH_DESCRIPTION = "{\"error\":\"invalid_grant\",\"error_description\":\"bad code\"}";

	private void assertReportedError(Exception e, String expected, String secret)
	{
		assertEquals(Exception.class, e.getClass(), "not the scribejava type");
		assertEquals(expected, e.getMessage());
		assertFalse(e.getMessage().contains(secret), e.getMessage());
	}

	@Test
	public void anOAuthErrorResponseIsReportedWithCodeAndDescription()
	{
		OAuthService service = service();
		String expected = "Could not set the access token: invalid_grant - bad code";
		http.respond(400, "application/json", ERROR_WITH_DESCRIPTION).respond(400, "application/json", ERROR_WITH_DESCRIPTION)
			.respond(400, "application/json", ERROR_WITH_DESCRIPTION).respond(400, "application/json", ERROR_WITH_DESCRIPTION);

		assertReportedError(assertThrows(Exception.class, () -> service.setAccessToken("secret-code-1")), expected, "secret-code-1");
		assertReportedError(assertThrows(Exception.class, () -> service.setAccessToken("secret-code-2", "write")), expected, "secret-code-2");
		assertReportedError(assertThrows(Exception.class, () -> service.setAccessToken(AccessTokenRequestParams.create("secret-code-3"))), expected,
			"secret-code-3");
		assertReportedError(assertThrows(Exception.class, service::setAccessTokenClientCredentialsGrant), expected, "secret");
		assertNull(service.getAccessToken());
		assertEquals(4, http.requests.size());
	}

	@Test
	public void anOAuthErrorResponseWithoutDescriptionOnlyHasTheCode()
	{
		OAuthService service = service();
		http.respond(400, "application/json", "{\"error\":\"invalid_grant\"}").respond(400, "application/json", "{\"error\":\"invalid_grant\"}")
			.respond(400, "application/json", "{\"error\":\"invalid_grant\"}").respond(400, "application/json", "{\"error\":\"invalid_grant\"}");
		String expected = "Could not set the access token: invalid_grant";

		assertReportedError(assertThrows(Exception.class, () -> service.setAccessToken("secret-code-1")), expected, "secret-code-1");
		assertReportedError(assertThrows(Exception.class, () -> service.setAccessToken("secret-code-2", "write")), expected, "secret-code-2");
		assertReportedError(assertThrows(Exception.class, () -> service.setAccessToken(AccessTokenRequestParams.create("secret-code-3"))), expected,
			"secret-code-3");
		assertReportedError(assertThrows(Exception.class, service::setAccessTokenClientCredentialsGrant), expected, "secret");
		assertNull(service.getAccessToken());
	}

	@Test
	public void clientCredentialsGrant() throws Exception
	{
		OAuthService service = service();
		http.token("machine", Integer.valueOf(10), null, null);

		service.setAccessTokenClientCredentialsGrant();

		assertEquals("machine", service.getAccessToken());
		assertTrue(http.last().body().contains("grant_type=client_credentials"), http.last().body());

		http.fail(new IOException("down"));
		Exception e = assertThrows(Exception.class, service::setAccessTokenClientCredentialsGrant);
		assertEquals("Could not set the client credentials access token. See the log for more details", e.getMessage());
	}

	@Test
	public void implicitGrantTokenIsParsedFromTheRedirectData()
	{
		OAuthService service = service();

		service.setToken("{\"access_token\":\"implicit\",\"token_type\":\"bearer\"}");

		assertEquals("implicit", service.getAccessToken());
		assertTrue(http.requests.isEmpty());
	}

	@Test
	public void anUnparsableImplicitTokenIsOnlyLogged()
	{
		OAuthService service = service();

		service.setToken("not json");

		assertNull(service.getAccessToken());
	}

	// --- without a token ---

	@Test
	public void tokenInformationNeedsAnAccessToken()
	{
		OAuthService service = service();

		assertThrows(Exception.class, service::getRefreshToken);
		assertThrows(Exception.class, service::refreshToken);
		assertThrows(Exception.class, service::getAccessExpiresIn);
		assertThrows(Exception.class, service::getAccessTokenLifetime);
		assertFalse(service.isAccessTokenExpired());
		assertThrows(RuntimeException.class, () -> service.executeGetRequest("https://api.example/me"));
	}

	@Test
	public void expiryInformationNeedsAnExpiresIn() throws Exception
	{
		OAuthService service = serviceWithToken(null, null);

		Exception expiresIn = assertThrows(Exception.class, service::getAccessExpiresIn);
		assertEquals("The access token expire information is not available.", expiresIn.getMessage());
		assertThrows(Exception.class, service::getAccessTokenLifetime);
		assertFalse(service.isAccessTokenExpired());
	}

	// --- refresh ---

	@Test
	public void refreshTokenGetsANewAccessToken() throws Exception
	{
		OAuthService service = serviceWithToken(Integer.valueOf(3600), "rt-1");
		http.token("at-new", Integer.valueOf(3600), "rt-2", "read");

		assertEquals("at-new", service.refreshToken());

		assertEquals("at-new", service.getAccessToken());
		assertEquals("rt-2", service.getRefreshToken());
		assertTrue(http.last().body().contains("grant_type=refresh_token"), http.last().body());
		assertTrue(http.last().body().contains("refresh_token=rt-1"), http.last().body());
	}

	@Test
	public void theOldRefreshTokenIsKeptWhenTheServerDoesNotReturnANewOne() throws Exception
	{
		OAuthService service = service();
		http.token("at-new", null, null, null);

		assertEquals("at-new", service.refreshToken("rt-given", null));

		assertEquals("rt-given", service.getRefreshToken());
		assertTrue(http.last().body().contains("scope=read"), http.last().body());
	}

	@Test
	public void refreshingWithoutRefreshTokenFails() throws Exception
	{
		OAuthService service = serviceWithToken(Integer.valueOf(3600), null);

		assertThrows(Exception.class, service::refreshToken);
		assertThrows(Exception.class, () -> service.refreshToken(" ", null));
		assertThrows(Exception.class, () -> service.refreshToken(null, null));
	}

	@Test
	public void refreshUsesTheRefreshTokenOfAnEarlierRefresh() throws Exception
	{
		OAuthService service = service();
		http.token("at-1", Integer.valueOf(3600), null, null);
		service.refreshToken("rt-kept", null);

		http.token("at-2", Integer.valueOf(3600), null, null);
		assertEquals("at-2", service.refreshToken());
		assertTrue(http.last().body().contains("refresh_token=rt-kept"), http.last().body());

		// keeps working: the remembered token is sent again every time
		http.token("at-3", Integer.valueOf(3600), null, null);
		assertEquals("at-3", service.refreshToken());
		assertTrue(http.last().body().contains("refresh_token=rt-kept"), http.last().body());
		assertEquals("at-3", service.getAccessToken());
		assertEquals("rt-kept", service.getRefreshToken());
	}

	@Test
	public void refreshMessagesAreUnchanged() throws Exception
	{
		OAuthService none = service();
		Exception notSet = assertThrows(Exception.class, none::refreshToken);
		assertEquals("Could not refresh the access token, the access token was not set on the service.", notSet.getMessage());

		OAuthService noRefresh = serviceWithToken(Integer.valueOf(3600), null);
		Exception missing = assertThrows(Exception.class, noRefresh::refreshToken);
		assertEquals("Could not refresh the access token, the access token does not contain a refresh token.", missing.getMessage());
		Exception blank = assertThrows(Exception.class, () -> noRefresh.refreshToken(" ", null));
		assertEquals("Could not refresh the access token, the provided refresh token is blank.", blank.getMessage());
	}

	@Test
	public void aFailingRefreshIsReported() throws Exception
	{
		OAuthService service = service();
		http.respond(400, "application/json", "{\"error\":\"invalid_grant\"}");

		Exception e = assertThrows(Exception.class, () -> service.refreshToken("rt", "s"));
		assertTrue(e.getMessage().startsWith("Could not get a new access token"), e.getMessage());
	}

	// --- revoke ---

	@Test
	public void revokeTokenCallsTheRevokeEndpoint() throws Exception
	{
		OAuthService service = service(null, new CustomApiBuilder(AUTH, TOKEN).withRevokeTokenEndpoint("https://auth.example/revoke"));
		http.token("at-1", Integer.valueOf(3600), null, null);
		service.setAccessToken("c");
		http.respond(200, "text/plain", "");

		service.revokeToken("at-1");

		assertEquals("https://auth.example/revoke", http.last().url());
		assertTrue(http.last().body().contains("token=at-1"), http.last().body());
		assertThrows(Exception.class, service::getAccessExpiresIn);
		assertNull(service.getAccessToken());
	}

	private OAuthService revocableService(String refreshToken) throws Exception
	{
		OAuthService service = service(null, new CustomApiBuilder(AUTH, TOKEN).withRevokeTokenEndpoint("https://auth.example/revoke"));
		http.token("at-1", Integer.valueOf(3600), refreshToken, "read");
		service.setAccessToken("c");
		return service;
	}

	@Test
	public void revokingTheRefreshTokenClearsItAndKeepsTheAccessToken() throws Exception
	{
		OAuthService service = revocableService("rt-1");
		http.respond(200, "text/plain", "");

		service.revokeToken("rt-1");

		assertTrue(http.last().body().contains("token=rt-1"), http.last().body());
		assertNull(service.getRefreshToken());
		assertEquals("at-1", service.getAccessToken());
		assertTrue(service.getAccessExpiresIn() > 3590);
		assertThrows(Exception.class, service::refreshToken);
	}

	@Test
	public void revokingTheRememberedRefreshTokenClearsIt() throws Exception
	{
		OAuthService service = service(null, new CustomApiBuilder(AUTH, TOKEN).withRevokeTokenEndpoint("https://auth.example/revoke"));
		http.token("at-1", Integer.valueOf(3600), null, null);
		service.refreshToken("rt-kept", null);
		assertEquals("rt-kept", service.getRefreshToken());
		http.respond(200, "text/plain", "");

		service.revokeToken("rt-kept");

		assertNull(service.getRefreshToken());
		assertEquals("at-1", service.getAccessToken());
	}

	@Test
	public void revokingTheAccessTokenKeepsTheRefreshToken() throws Exception
	{
		OAuthService service = revocableService("rt-1");
		http.respond(200, "text/plain", "");

		service.revokeToken("at-1");

		assertTrue(http.last().body().contains("token=at-1"), http.last().body());
		assertNull(service.getAccessToken());
		assertThrows(Exception.class, service::getAccessExpiresIn);
		assertFalse(service.isAccessTokenExpired());
	}

	@Test
	public void revokingAnUnknownTokenChangesNothing() throws Exception
	{
		OAuthService service = revocableService("rt-1");
		http.respond(200, "text/plain", "");

		service.revokeToken("something-else");

		assertTrue(http.last().body().contains("token=something-else"), http.last().body());
		assertEquals("at-1", service.getAccessToken());
		assertEquals("rt-1", service.getRefreshToken());
		assertTrue(service.getAccessExpiresIn() > 3590);
	}

	@Test
	public void aFailingRevokeCallChangesNothing() throws Exception
	{
		OAuthService service = revocableService("rt-1");
		http.fail(new IOException("down")).fail(new IOException("down"));

		assertThrows(Exception.class, () -> service.revokeToken("at-1"));
		assertThrows(Exception.class, () -> service.revokeToken("rt-1"));

		assertEquals("at-1", service.getAccessToken());
		assertEquals("rt-1", service.getRefreshToken());
		assertTrue(service.getAccessExpiresIn() > 3590);
	}

	// --- resource requests ---

	@Test
	public void requestsAreSignedWithTheAccessToken() throws Exception
	{
		OAuthService service = serviceWithToken(Integer.valueOf(3600), null);
		http.respond(200, "application/json; charset=UTF-8", "{\"name\":\"servoy\"}");

		OAuthResponse response = service.executeGetRequest("https://api.example/me");

		assertInstanceOf(OAuthResponseJSON.class, response);
		assertEquals("servoy", ((OAuthResponseJSON)response).getAsJSON().getString("name"));
		assertEquals(200, response.getCode());
		assertEquals("application/json; charset=UTF-8", response.getHeader("Content-Type"));
		assertEquals(1, response.getHeaders().length);
		assertEquals(Verb.GET, http.last().verb());
		assertEquals("Bearer at-1", http.last().headers().get("Authorization"));
	}

	@Test
	public void createdRequestsCarryHeadersParametersAndPayload() throws Exception
	{
		OAuthService service = serviceWithToken(Integer.valueOf(3600), null);
		http.respond(201, "text/plain", "created").respond(200, "text/plain", "ok").respond(204, "text/plain", "").respond(200, "text/plain", "g");

		JSOAuthRequest put = service.createPutRequest("https://api.example/file");
		put.addHeader("X-Test", "1");
		put.addQuerystringParameter("q", "v");
		put.setPayload("ABC");
		OAuthResponse putResponse = put.execute();

		JSOAuthRequest post = service.createPostRequest("https://api.example/form");
		post.addBodyParameter("field", "value");
		post.addParameter("p", "x");
		post.addOAuthParameter("scope", "s");
		service.executeRequest(post);

		service.createDeleteRequest("https://api.example/file").execute();
		service.createGetRequest("https://api.example/g").execute();

		FakeHttpClient.Request putRequest = http.requests.get(1);
		assertEquals(Verb.PUT, putRequest.verb());
		assertEquals("https://api.example/file?q=v", putRequest.url());
		assertEquals("1", putRequest.headers().get("X-Test"));
		assertEquals("ABC", putRequest.body());
		assertEquals("created", ((OAuthResponseText)putResponse).getBody());
		FakeHttpClient.Request postRequest = http.requests.get(2);
		assertEquals(Verb.POST, postRequest.verb());
		assertTrue(postRequest.body().contains("field=value") && postRequest.body().contains("p=x"), postRequest.body());
		assertEquals(Verb.DELETE, http.requests.get(3).verb());
		assertEquals(Verb.GET, http.requests.get(4).verb());
		assertNull(service.executeRequest(null));
	}

	@Test
	public void anInvalidOAuthParameterIsRejected() throws Exception
	{
		JSOAuthRequest request = serviceWithToken(Integer.valueOf(3600), null).createGetRequest("https://api.example");
		assertThrows(IllegalArgumentException.class, () -> request.addOAuthParameter("custom", "x"));
	}

	@Test
	public void aFailingResourceRequestReturnsNull() throws Exception
	{
		OAuthService service = serviceWithToken(Integer.valueOf(3600), null);
		http.fail(new IOException("timeout"));

		assertNull(service.executeGetRequest("https://api.example/me"));
	}

	@Test
	public void anExpiredTokenIsRefreshedBeforeTheRequest() throws Exception
	{
		OAuthService service = serviceWithToken(Integer.valueOf(0), "rt-1");
		assertTrue(service.isAccessTokenExpired());
		http.token("at-fresh", Integer.valueOf(3600), null, null).respond(200, "text/plain", "data");

		OAuthResponse response = service.executeGetRequest("https://api.example/me");

		assertEquals("data", ((OAuthResponseText)response).getBody());
		assertEquals("Bearer at-fresh", http.last().headers().get("Authorization"));
	}

	@Test
	public void anExpiredTokenWithoutRefreshTokenStopsTheRequest() throws Exception
	{
		OAuthService service = serviceWithToken(Integer.valueOf(0), null);

		RuntimeException e = assertThrows(RuntimeException.class, () -> service.executeGetRequest("https://api.example/me"));
		assertEquals("Cannot execute request, access token is expired and could not refresh it", e.getMessage());
	}

	// --- openid ---

	@Test
	public void idTokenIsTheOneSetOnTheService()
	{
		OAuthService service = service();
		assertNull(service.getIdToken());

		service.setIdToken("id.jwt.token");

		assertEquals("id.jwt.token", service.getIdToken());
	}

	@Test
	public void idTokenOfAnOpenIdTokenResponseIsReturned() throws Exception
	{
		OAuthService service = service(null, new CustomApiBuilder(AUTH, TOKEN).withAccessTokenExtractor(OAuthTokenExtractors.OpenIdJson));
		http.respond(200, "application/json", "{\"access_token\":\"at\",\"token_type\":\"bearer\",\"id_token\":\"oid.jwt\"}");
		service.setAccessToken("c");

		assertEquals("oid.jwt", service.getIdToken());
		assertEquals("oid.jwt", service.getIdToken());
	}

	@Test
	public void anExplicitIdTokenWinsOverTheOneOfTheResponse() throws Exception
	{
		OAuthService service = service(null, new CustomApiBuilder(AUTH, TOKEN).withAccessTokenExtractor(OAuthTokenExtractors.OpenIdJson));
		http.respond(200, "application/json", "{\"access_token\":\"at\",\"token_type\":\"bearer\",\"id_token\":\"oid.jwt\"}");
		service.setAccessToken("c");
		service.setIdToken("explicit.jwt");

		assertEquals("explicit.jwt", service.getIdToken());
	}

	@Test
	public void aPlainAccessTokenHasNoIdToken() throws Exception
	{
		assertNull(serviceWithToken(Integer.valueOf(3600), "rt-1").getIdToken());
	}
}
