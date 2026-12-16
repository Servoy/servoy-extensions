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
package com.servoy.extensions.plugins.broadcaster;

import static com.servoy.extensions.plugins.broadcaster.BroadcastFilterTestSupport.serialize;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Properties;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.rabbitmq.client.Connection;
import com.rabbitmq.client.ConnectionFactory;
import com.servoy.extensions.plugins.broadcaster.BroadcastFilterTestSupport.ExtraType;
import com.servoy.extensions.plugins.broadcaster.BroadcastFilterTestSupport.Gadget;
import com.servoy.j2db.dataprocessing.BroadcastFilter;
import com.servoy.j2db.dataprocessing.BufferedDataSet;
import com.servoy.j2db.dataprocessing.IDataSet;
import com.servoy.j2db.plugins.IDataNotifyListener;
import com.servoy.j2db.plugins.IDataNotifyService;
import com.servoy.j2db.plugins.IServerAccess;

/**
 * SVY-21887, spec 3.7 E: the consumer installed by DataNotifyBroadCaster.declareAndConsume, driven through the real
 * initialize() / rebuildChannel() paths with the broker-free fakes. A rejected payload is dropped (the handler does not
 * throw, the channel stays open, nothing is delivered), a following valid message is still delivered, and the setting
 * amqpbroadcaster.deserializationfilter.extraallowed reaches the filter of every delivery.
 */
@SuppressWarnings("nls")
public class BroadcastObjectInputFilterConsumerTest
{
	private final Properties settings = new Properties();
	private RecordingService service;
	private FakeConnection connection;
	private FakeChannel channel;
	private DataNotifyBroadCaster plugin;

	@BeforeEach
	public void setUp()
	{
		service = new RecordingService();
		connection = new FakeConnection(1024 * 1024);
		channel = new FakeChannel();
		connection.enqueueChannel(channel);
		Gadget.READ_OBJECT_CALLS.set(0);
		IServerAccess access = new FakeServerAccess(settings)
		{
			@Override
			public IDataNotifyService getDataNotifyService()
			{
				return service;
			}
		};
		// a local, not the field: the anonymous subclass inherits the package-private field "connection" of the plugin, which would hide this one
		FakeConnection handedOut = connection;
		plugin = new DataNotifyBroadCaster()
		{
			@Override
			ConnectionFactory createConnectionFactory()
			{
				return new ConnectionFactory()
				{
					@Override
					public Connection newConnection() throws IOException
					{
						return handedOut;
					}
				};
			}
		};
		settings.setProperty("amqpbroadcaster.hostname", "rabbit.example");
		this.access = access;
	}

	private IServerAccess access;

	@AfterEach
	public void tearDown() throws Exception
	{
		plugin.unload();
	}

	private void start() throws Exception
	{
		plugin.initialize(access);
		assertEquals(1, channel.consumers.size(), "the consumer must be registered");
	}

	private void deliver(FakeChannel on, Object o) throws IOException
	{
		on.consumers.get(on.consumers.size() - 1).handleDelivery("tag", null, null, serialize(o));
	}

	private static NotifyData flush(String dataSource)
	{
		return new NotifyData("other-server", dataSource, (BroadcastFilter[])null);
	}

	@Test
	public void aRejectedPayloadIsDroppedWithoutThrowingAndTheNextMessageIsStillDelivered() throws Exception
	{
		start();

		// HashMap is not on the allow list: dropped, no exception out of handleDelivery
		deliver(channel, new HashMap<String, String>());
		assertTrue(service.flushed.isEmpty());
		assertTrue(service.changes.isEmpty());
		assertTrue(channel.isOpen(), "a throw out of the consumer would make the client close the channel");
		assertTrue(connection.isOpen());

		// the consumer keeps running
		deliver(channel, flush("db:/crm/orders"));
		assertEquals(List.of("db:/crm/orders"), service.flushed);
	}

	@Test
	public void aGadgetInAValidNotifyDataDropsTheWholeMessageAndIsNeverInstantiated() throws Exception
	{
		start();

		deliver(channel, new NotifyData("other-server", "crm", "orders", null, 2, new Object[] { "x", new Gadget("boom") }, null));

		assertEquals(0, Gadget.READ_OBJECT_CALLS.get(), "the gadget must never be deserialized");
		assertTrue(service.changes.isEmpty(), "a message with a rejected class is dropped as a whole");
		assertTrue(channel.isOpen());
		deliver(channel, flush("db:/crm/customers"));
		assertEquals(List.of("db:/crm/customers"), service.flushed);
	}

	@Test
	public void aLegitimateUpdateWithAStringArrayOfChangedColumnsIsDelivered() throws Exception
	{
		start();
		BufferedDataSet pks = new BufferedDataSet();
		pks.addRow(new Object[] { Integer.valueOf(7) });

		deliver(channel, new NotifyData("other-server", "crm", "orders", pks, 1, new String[] { "name", "price" }, null));

		assertEquals(1, service.changes.size());
		assertEquals("orders", service.changes.get(0).table);
		assertArrayEquals(new Object[] { "name", "price" }, service.changes.get(0).insertColumnData);
		assertEquals(1, service.changes.get(0).pks.getRowCount());
	}

	@Test
	public void aBroadcastMessageIsStillDelivered() throws Exception
	{
		List<BroadcastMessage> received = new ArrayList<>();
		start();
		plugin.registerMessageBroadcastConsumer(received::add);

		deliver(channel, new HashMap<String, String>());
		deliver(channel, new BroadcastMessage("other-server", "hi", "bob", "chat"));

		assertEquals(1, received.size());
		assertEquals("hi", received.get(0).getMessage());
	}

	@Test
	public void theExtraAllowedSettingReachesTheFilterOfTheConsumer() throws Exception
	{
		settings.setProperty("amqpbroadcaster.deserializationfilter.extraallowed", " " + ExtraType.class.getName() + " , ,com.acme.*");
		start();
		Object[] cells = new Object[] { new ExtraType("v") };

		deliver(channel, new NotifyData("other-server", "crm", "orders", null, 2, cells, null));

		assertEquals(1, service.changes.size(), "the extra allowed class must be accepted");
		assertEquals(new ExtraType("v"), service.changes.get(0).insertColumnData[0]);
	}

	@Test
	public void withoutTheSettingTheSameExtraClassIsDropped() throws Exception
	{
		start();

		deliver(channel, new NotifyData("other-server", "crm", "orders", null, 2, new Object[] { new ExtraType("v") }, null));

		assertTrue(service.changes.isEmpty());
	}

	@Test
	public void aWildcardSettingDoesNotAllowTheClassAndDoesNotPreventStartup() throws Exception
	{
		settings.setProperty("amqpbroadcaster.deserializationfilter.extraallowed", ExtraType.class.getPackageName() + ".*, *");
		start();

		deliver(channel, new NotifyData("other-server", "crm", "orders", null, 2, new Object[] { new ExtraType("v") }, null));
		deliver(channel, flush("db:/crm/orders"));

		assertTrue(service.changes.isEmpty());
		assertEquals(List.of("db:/crm/orders"), service.flushed);
	}

	@Test
	public void theRebuiltChannelConsumerUsesTheSameFilterAndTheSameExtras() throws Exception
	{
		settings.setProperty("amqpbroadcaster.deserializationfilter.extraallowed", ExtraType.class.getName());
		start();
		FakeChannel rebuilt = new FakeChannel();
		connection.enqueueChannel(rebuilt);
		plugin.rebuildChannel(service);
		assertEquals(1, rebuilt.consumers.size(), "the consumer must be re-registered on the rebuilt channel");

		deliver(rebuilt, new HashMap<String, String>());
		assertTrue(service.flushed.isEmpty());
		assertTrue(rebuilt.isOpen());
		deliver(rebuilt, new NotifyData("other-server", "crm", "orders", null, 2, new Object[] { new ExtraType("v") }, null));
		deliver(rebuilt, flush("db:/crm/orders"));

		assertEquals(1, service.changes.size());
		assertEquals(List.of("db:/crm/orders"), service.flushed);
	}

	@Test
	public void theSettingIsDocumentedInTheRequiredProperties()
	{
		String doc = plugin.getRequiredPropertyNames().get("amqpbroadcaster.deserializationfilter.extraallowed");

		assertTrue(doc != null && doc.contains("exact") && doc.contains("no wildcards") && doc.contains("default is empty") && doc.contains("rejected class"), doc);
	}

	@Test
	public void ownMessagesAreStillIgnoredAfterTheFilter() throws Exception
	{
		start();

		deliver(channel, new NotifyData(DataNotifyBroadCaster.ORIGIN_SERVER_UUID, "db:/crm/orders", (BroadcastFilter[])null));

		assertSame(0, service.flushed.size());
	}

	private static final class Change
	{
		final String table;
		final IDataSet pks;
		final Object[] insertColumnData;

		Change(String table, IDataSet pks, Object[] insertColumnData)
		{
			this.table = table;
			this.pks = pks;
			this.insertColumnData = insertColumnData;
		}
	}

	/** Records what the consumer delivers. */
	private static final class RecordingService implements IDataNotifyService
	{
		final List<String> flushed = new ArrayList<>();
		final List<Change> changes = new ArrayList<>();

		@Override
		public void registerDataNotifyListener(IDataNotifyListener l)
		{
		}

		@Override
		public void deregisterDataNotifyListener(IDataNotifyListener l)
		{
		}

		@Override
		public String[] getUsedDataSources()
		{
			return new String[0];
		}

		@Override
		public void flushCachedDatabaseData(String dataSource, BroadcastFilter[] clientBroadcastFilters)
		{
			flushed.add(dataSource);
		}

		@Override
		public void notifyDataChange(String server_name, String table_name, IDataSet pks, int action, Object[] insertColumnData,
			BroadcastFilter[] broadcastFilters)
		{
			changes.add(new Change(table_name, pks, insertColumnData));
		}
	}
}
