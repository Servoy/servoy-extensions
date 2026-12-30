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
package com.servoy.extensions.plugins.broadcaster;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.file.Path;
import java.security.KeyStore;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import com.rabbitmq.client.Connection;
import com.rabbitmq.client.ConnectionFactory;
import com.servoy.j2db.plugins.IDataNotifyService;
import com.servoy.j2db.plugins.IServerAccess;

/**
 * SVY-22031 item 4: the warning for TLS without host name verification. The Debug.warn itself cannot be observed in a unit test
 * (the logger output is not captured), so the decision and the text are tested through the package-private seams
 * ({@code shouldWarnAboutHostnameVerification}, {@code getHostnameVerificationWarning}) and the emission through the real
 * {@code initialize()}: a plugin subclass records the arguments of the package-private {@code warnAboutHostnameVerification}
 * and a connection factory subclass records {@code enableHostnameVerification()}. No broker.
 */
@SuppressWarnings("nls")
public class DataNotifyBroadCasterHostnameVerificationTest
{
	@Nested
	@DisplayName("the decision and the text")
	class Seams
	{
		@ParameterizedTest
		@CsvSource({ "true,false,true", "true,true,false", "false,false,false", "false,true,false" })
		@DisplayName("shouldWarnAboutHostnameVerification truth table (tls, verification, warn)")
		void truthTable(boolean tls, boolean verification, boolean warn)
		{
			assertEquals(warn, DataNotifyBroadCaster.shouldWarnAboutHostnameVerification(tls, verification));
		}

		@Test
		@DisplayName("the keystore warning names the setting and says the host name is not verified")
		void keystoreText()
		{
			String text = DataNotifyBroadCaster.getHostnameVerificationWarning(true, false, true);

			assertNotNull(text);
			assertTrue(text.contains("amqpbroadcaster.hostnameverification"), text);
			assertTrue(text.contains("host name is not verified"), text);
			assertFalse(text.contains("chain is not validated"), text);
		}

		@Test
		@DisplayName("the no-keystore warning also says that the certificate chain is not validated")
		void noKeystoreText()
		{
			String text = DataNotifyBroadCaster.getHostnameVerificationWarning(true, false, false);

			assertNotNull(text);
			assertTrue(text.contains("amqpbroadcaster.hostnameverification"), text);
			assertTrue(text.contains("host name is not verified"), text);
			assertTrue(text.contains("chain is not validated"), text);
		}

		@ParameterizedTest
		@ValueSource(booleans = { true, false })
		@DisplayName("no text when verification is on or TLS is off")
		void noText(boolean withKeystore)
		{
			assertNull(DataNotifyBroadCaster.getHostnameVerificationWarning(true, true, withKeystore));
			assertNull(DataNotifyBroadCaster.getHostnameVerificationWarning(false, false, withKeystore));
			assertNull(DataNotifyBroadCaster.getHostnameVerificationWarning(false, true, withKeystore));
		}

		@Test
		@DisplayName("the setting description names the default and the recommendation")
		void settingDescription()
		{
			String description = new DataNotifyBroadCaster().getRequiredPropertyNames().get("amqpbroadcaster.hostnameverification");

			assertNotNull(description);
			assertTrue(description.contains("default false"), description);
			assertTrue(description.contains("recommended true"), description);
		}
	}

	@Nested
	@DisplayName("through initialize()")
	class ThroughInitialize
	{
		private final Properties settings = new Properties();
		private final List<boolean[]> warnings = new ArrayList<>();
		private int hostnameVerificationEnabled;
		private IServerAccess access;
		private DataNotifyBroadCaster plugin;
		private ConnectionFactory factory;

		@TempDir
		Path dir;

		@BeforeEach
		void setUp()
		{
			access = mock(IServerAccess.class);
			when(access.getSettings()).thenReturn(settings);
			when(access.getDataNotifyService()).thenReturn(mock(IDataNotifyService.class));
			FakeConnection connection = new FakeConnection(1024 * 1024);
			connection.enqueueChannel(new FakeChannel());
			plugin = new DataNotifyBroadCaster()
			{
				@Override
				ConnectionFactory createConnectionFactory()
				{
					factory = new ConnectionFactory()
					{
						@Override
						public Connection newConnection() throws IOException
						{
							return connection;
						}

						@Override
						public void enableHostnameVerification()
						{
							// the Rabbit client calls it itself while setting up TLS: only a call made by the plugin's initialize() counts
							// (the direct caller is the plugin, or ConnectionFactory.useSslProtocol)
							if (StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE).walk(
								frames -> frames.skip(1).findFirst().map(frame -> frame.getDeclaringClass() == DataNotifyBroadCaster.class).orElse(false)).booleanValue())
							{
								hostnameVerificationEnabled++;
							}
							super.enableHostnameVerification();
						}
					};
					return factory;
				}

				@Override
				void warnAboutHostnameVerification(boolean tlsEnabled, boolean verificationEnabled, boolean withKeystore)
				{
					warnings.add(new boolean[] { tlsEnabled, verificationEnabled, withKeystore });
					super.warnAboutHostnameVerification(tlsEnabled, verificationEnabled, withKeystore);
				}
			};
			settings.setProperty("amqpbroadcaster.hostname", "rabbit.example");
		}

		@AfterEach
		void tearDown() throws Exception
		{
			plugin.unload();
		}

		private void initialize(boolean keystore, String verification) throws Exception
		{
			if (keystore)
			{
				KeyStore store = KeyStore.getInstance("PKCS12");
				store.load(null, "storepass".toCharArray());
				Path file = dir.resolve("broker.p12");
				try (FileOutputStream out = new FileOutputStream(file.toFile()))
				{
					store.store(out, "storepass".toCharArray());
				}
				settings.setProperty("amqpbroadcaster.keystore.path", file.toString());
				settings.setProperty("amqpbroadcaster.keystore.password", "storepass");
			}
			else
			{
				settings.setProperty("amqpbroadcaster.tlsprotocols", "TLSv1.2");
			}
			if (verification != null) settings.setProperty("amqpbroadcaster.hostnameverification", verification);
			plugin.load();
			plugin.initialize(access);
			assertTrue(factory.isSSL());
		}

		@ParameterizedTest
		@CsvSource(value = { "true,NIL", "true,false", "false,NIL", "false,false" }, nullValues = "NIL")
		@DisplayName("TLS with the verification unset or false warns once and does not enable the verification")
		void warnsWithoutVerification(boolean keystore, String verification) throws Exception
		{
			initialize(keystore, verification);

			assertEquals(1, warnings.size());
			assertEquals(true, warnings.get(0)[0]);
			assertEquals(false, warnings.get(0)[1]);
			assertEquals(keystore, warnings.get(0)[2]);
			assertEquals(0, hostnameVerificationEnabled);
		}

		@ParameterizedTest
		@ValueSource(booleans = { true, false })
		@DisplayName("TLS with hostnameverification=true enables the verification, the seam is told so and no warning is due")
		void noWarningWithVerification(boolean keystore) throws Exception
		{
			initialize(keystore, "true");

			assertEquals(1, hostnameVerificationEnabled);
			assertEquals(1, warnings.size());
			assertEquals(true, warnings.get(0)[1]);
			assertNull(DataNotifyBroadCaster.getHostnameVerificationWarning(warnings.get(0)[0], warnings.get(0)[1], warnings.get(0)[2]));
		}

		@Test
		@DisplayName("without TLS nothing is enabled and nothing is warned about")
		void withoutTls() throws Exception
		{
			plugin.load();
			plugin.initialize(access);

			assertFalse(factory.isSSL());
			assertEquals(0, hostnameVerificationEnabled);
			assertTrue(warnings.isEmpty());
		}
	}
}
