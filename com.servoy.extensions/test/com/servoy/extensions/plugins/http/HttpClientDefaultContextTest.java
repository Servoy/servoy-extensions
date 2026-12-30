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

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.mockito.Mockito.mock;

import java.io.ByteArrayInputStream;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.io.Serializable;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.cert.CertificateException;
import java.util.Base64;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.SSLEngineResult.HandshakeStatus;
import javax.net.ssl.SSLException;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;

import com.servoy.j2db.J2DBGlobals;
import com.servoy.j2db.plugins.IClientPluginAccess;

/**
 * SVY-22031 item 5: a servoy.ks file in the user's home folder is never read. A serialized marker object whose readObject sets
 * a flag is written as the file. The old trust strategy read the file lazily while a server certificate was validated, so the test
 * runs a real in-memory TLS handshake (SSLEngine, no sockets) between the default context and a server with a self-signed
 * certificate that the default JVM trust store does not trust: the validation must fail and the marker must stay unread.
 */
@SuppressWarnings("nls")
// every test of this class changes user.home in setUp/tearDown, so the lock is on the class
@ResourceLock("java.lang.System.properties")
public class HttpClientDefaultContextTest
{
	/** Serialized into servoy.ks: reading it back would set {@link #deserialized}. */
	public static class Marker implements Serializable
	{
		private static final long serialVersionUID = 1L;
		static volatile boolean deserialized;

		private void readObject(ObjectInputStream in) throws java.io.IOException, ClassNotFoundException
		{
			in.defaultReadObject();
			deserialized = true;
		}
	}

	/** PKCS12 keystore (password "changeit", alias "t") with a self-signed RSA certificate for CN=localhost, test data only. */
	private static final String SELF_SIGNED_P12 =
		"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";

	@TempDir
	Path home;

	private String originalHome;
	private HttpPlugin plugin;
	private HttpClient client;

	@BeforeEach
	public void setUp() throws Exception
	{
		originalHome = System.getProperty("user.home");
		Marker.deserialized = false;
		Path folder = home.resolve(J2DBGlobals.CLIENT_LOCAL_DIR.replace("/", ""));
		Files.createDirectories(folder);
		try (ObjectOutputStream out = new ObjectOutputStream(Files.newOutputStream(folder.resolve("servoy.ks"))))
		{
			out.writeObject(new Marker());
		}
		// the file is really a readable serialized marker: reading it would set the flag
		try (ObjectInputStream in = new ObjectInputStream(Files.newInputStream(folder.resolve("servoy.ks"))))
		{
			assertNotNull(in.readObject());
		}
		assertTrue(Marker.deserialized);
		Marker.deserialized = false;
		System.setProperty("user.home", home.toString());
		plugin = new HttpPlugin();
		plugin.initialize(mock(IClientPluginAccess.class));
	}

	@AfterEach
	public void tearDown() throws Exception
	{
		if (client != null) client.js_close();
		// null when setUp failed before the plugin was created: do not hide that error behind a NullPointerException
		if (plugin != null) plugin.unload();
		if (originalHome == null) System.clearProperty("user.home");
		else System.setProperty("user.home", originalHome);
	}

	@Test
	public void theDefaultSslContextRejectsAnUntrustedCertificateWithoutReadingServoyKs() throws Exception
	{
		client = new HttpClient(plugin, null);
		SSLContext context = client.createDefaultSSLContext();
		SSLEngine clientEngine = context.createSSLEngine();
		clientEngine.setUseClientMode(true);
		SSLEngine serverEngine = createSelfSignedServerContext().createSSLEngine();
		serverEngine.setUseClientMode(false);

		// the client validates the self-signed certificate against the default trust store: PKIX path building fails
		SSLException failure = assertThrows(SSLException.class, () -> handshake(clientEngine, serverEngine));
		assertTrue(hasCause(failure, CertificateException.class), () -> "not a certificate validation failure: " + failure);

		assertFalse(Marker.deserialized);
	}

	private static SSLContext createSelfSignedServerContext() throws Exception
	{
		KeyStore store = KeyStore.getInstance("PKCS12");
		char[] password = "changeit".toCharArray();
		store.load(new ByteArrayInputStream(Base64.getDecoder().decode(SELF_SIGNED_P12)), password);
		KeyManagerFactory keyManagers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
		keyManagers.init(store, password);
		SSLContext server = SSLContext.getInstance("TLS");
		server.init(keyManagers.getKeyManagers(), null, null);
		return server;
	}

	/**
	 * Moves the handshake records between the two engines in memory (no sockets) until one of them throws. Fails when the handshake
	 * completes or makes no progress within a fixed number of rounds (deterministic, no timing).
	 */
	private static void handshake(SSLEngine clientEngine, SSLEngine serverEngine) throws Exception
	{
		ByteBuffer empty = ByteBuffer.allocate(0);
		ByteBuffer clientToServer = ByteBuffer.allocate(clientEngine.getSession().getPacketBufferSize());
		ByteBuffer serverToClient = ByteBuffer.allocate(serverEngine.getSession().getPacketBufferSize());
		ByteBuffer clientApplication = ByteBuffer.allocate(clientEngine.getSession().getApplicationBufferSize());
		ByteBuffer serverApplication = ByteBuffer.allocate(serverEngine.getSession().getApplicationBufferSize());
		clientEngine.beginHandshake();
		serverEngine.beginHandshake();
		for (int round = 0; round < 100; round++)
		{
			clientEngine.wrap(empty, clientToServer);
			serverEngine.wrap(empty, serverToClient);

			clientToServer.flip();
			serverEngine.unwrap(clientToServer, serverApplication);
			clientToServer.compact();
			runTasks(serverEngine);

			serverToClient.flip();
			// the client validates the server certificate here (or in its delegated task, rethrown by the next wrap/unwrap)
			clientEngine.unwrap(serverToClient, clientApplication);
			serverToClient.compact();
			runTasks(clientEngine);

			if (clientEngine.getHandshakeStatus() == HandshakeStatus.NOT_HANDSHAKING &&
				serverEngine.getHandshakeStatus() == HandshakeStatus.NOT_HANDSHAKING)
			{
				break;
			}
		}
		fail("the handshake with an untrusted certificate did not fail");
	}

	private static boolean hasCause(Throwable failure, Class< ? extends Throwable> type)
	{
		for (Throwable t = failure; t != null; t = t.getCause())
		{
			if (type.isInstance(t)) return true;
		}
		return false;
	}

	private static void runTasks(SSLEngine engine)
	{
		Runnable task;
		while ((task = engine.getDelegatedTask()) != null)
		{
			task.run();
		}
	}
}
