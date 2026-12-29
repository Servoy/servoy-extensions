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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.AbstractList;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.AbstractExecutorService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.rabbitmq.client.Connection;
import com.rabbitmq.client.ConnectionFactory;
import com.servoy.j2db.plugins.IDataNotifyService;
import com.servoy.j2db.plugins.IServerAccess;
import com.servoy.j2db.util.DataSourceUtils;

/**
 * Broker-free unit tests for the SVY-21803 channel-level recovery and payload
 * size guard added to {@link DataNotifyBroadCaster} /
 * {@link DataNotifyListener}.
 *
 * The plugin is started through its real {@code initialize}: the
 * {@code createConnectionFactory} seam hands out a {@link FakeConnection} whose
 * first channel is a {@link FakeChannel}, and the {@code createShutdownExecutor}
 * seam returns a same-thread executor. {@code initialize} then builds the
 * channel holder and the {@link DataNotifyListener} (captured when it registers
 * with the data notify service) and installs the shutdown listener, exactly as
 * in production. Because the shutdown executor runs on the calling thread,
 * firing the fake channel's {@code ShutdownListener} runs the whole rebuild
 * synchronously, so every assertion is deterministic with no timing waits.
 *
 * Covers spec §5 acceptance criteria 1-10.
 */
@SuppressWarnings("nls")
public class DataNotifyBroadCasterRecoveryTest {
	private final Properties settings = new Properties();
	private DataNotifyBroadCaster plugin;
	/** When set, the rebuild tasks are kept in deferredRebuilds instead of being run at once. */
	private boolean deferRebuilds;
	private final List<Runnable> deferredRebuilds = new ArrayList<>();
	private final List<Long> pauses = new ArrayList<>();
	private FakeConnection connection;
	private FakeChannel channel;
	private DataNotifyListener listener;
	private RecordingDataNotifyService dataNotifyService;

	@BeforeEach
	void setUp() throws Exception {
		// a generous 1 MB frame max -> ~1 MB-minus-margin effective limit for most
		// tests
		connection = new FakeConnection(1024 * 1024);
		channel = new FakeChannel();
		connection.enqueueChannel(channel);
		dataNotifyService = new RecordingDataNotifyService();

		IServerAccess app = new FakeServerAccess(settings) {
			@Override
			public IDataNotifyService getDataNotifyService() {
				return dataNotifyService;
			}
		};
		plugin = new DataNotifyBroadCaster() {
			@Override
			ConnectionFactory createConnectionFactory() {
				return new ConnectionFactory() {
					@Override
					public Connection newConnection() throws IOException {
						return connection;
					}
				};
			}

			@Override
			ExecutorService createShutdownExecutor(int poolSize) {
				// run the rebuild synchronously on the calling thread so tests are
				// deterministic
				return new SameThreadExecutorService() {
					@Override
					public void execute(Runnable command) {
						if (deferRebuilds) deferredRebuilds.add(command);
						else super.execute(command);
					}
				};
			}

			@Override
			void pauseBeforeRetry(long millis) {
				pauses.add(Long.valueOf(millis));
			}
		};
		settings.setProperty("amqpbroadcaster.hostname", "rabbit.example");
		plugin.initialize(app);

		listener = dataNotifyService.registered;
		assertNotNull(listener, "initialize must register the data notify listener");
		// count only the channels a rebuild creates, not the initial one
		connection.createChannelCount = 0;
	}

	@AfterEach
	void tearDown() throws Exception {
		// stops the shared executor that initialize() created
		plugin.unload();
	}

	// ---------------------------------------------------------------------------------------------
	// §5.1 channel rebuild on a broker-initiated close
	// ---------------------------------------------------------------------------------------------

	@Test
	public void brokerInitiatedChannelCloseRebuildsChannelReDeclaresTopologyAndReConsumes() throws Exception {
		FakeChannel rebuilt = new FakeChannel();
		connection.enqueueChannel(rebuilt);

		channel.fireShutdown(shutdown(false));

		assertEquals(1, connection.createChannelCount,
				"a fresh channel must be created from the still-open connection");
		assertEquals(1, rebuilt.declaredExchanges.size(), "the fanout exchange must be re-declared on the new channel");
		assertEquals("databroadcast", rebuilt.declaredExchanges.get(0));
		assertEquals(1, rebuilt.boundQueues.size(), "the queue must be re-declared/bound on the new channel");
		assertEquals(1, rebuilt.consumers.size(), "the consumer must be re-registered on the new channel");
		assertFalse(rebuilt.shutdownListeners.isEmpty(),
				"a fresh shutdown listener must be installed on the new channel");

		// a publish after the rebuild lands on the NEW channel, not the dead one: the holder points at the rebuilt
		// channel
		listener.notifyDataChange("srv", "tab", null, 1, null, null);
		assertEquals(0, channel.publishCount(), "nothing should be published on the dead channel after rebuild");
		assertEquals(1, rebuilt.publishCount(), "the publish must land on the rebuilt channel");
	}

	// ---------------------------------------------------------------------------------------------
	// §5.2 failedList drains on channel recovery, in order
	// ---------------------------------------------------------------------------------------------

	@Test
	public void failedListDrainsInOrderOnChannelRecovery() throws Exception {
		// close the channel first so publishes queue into the failedList
		// the channel is closed without a shutdown signal, so no rebuild starts yet
		channel.close();

		// holder channel is now closed; queue three ordered notifies
		listener.notifyDataChange("srv", "t", dataset(1), 1, null, null);
		listener.notifyDataChange("srv", "t", dataset(2), 1, null, null);
		listener.notifyDataChange("srv", "t", dataset(3), 1, null, null);
		assertEquals(3, failedListSize(), "all three must be queued while the channel is closed");

		FakeChannel rebuilt = new FakeChannel();
		connection.enqueueChannel(rebuilt);
		// a second shutdown drives the actual rebuild + drain
		rebuildNow();

		assertEquals(3, rebuilt.publishCount(), "the whole failedList must drain onto the rebuilt channel");
		assertEquals(0, failedListSize(), "the failedList must be emptied after draining");
		assertTrue(rebuilt.publishes.stream().allMatch(p -> p.size() <= effectiveLimit()),
				"all drained bodies must be within the limit");
		// FIFO: the three notifies must drain in the order they were queued (pk 1, 2,
		// 3)
		for (int i = 0; i < 3; i++) {
			NotifyData drained = deserialize(rebuilt.publishes.get(i).body);
			assertNotNull(drained);
			assertEquals(Integer.valueOf(i + 1), drained.pks.getRow(0)[0], "drained entries must preserve FIFO order");
		}
	}

	// ---------------------------------------------------------------------------------------------
	// §5.3 no rebuild on application-initiated close
	// ---------------------------------------------------------------------------------------------

	@Test
	public void applicationInitiatedCloseDoesNotRebuild() throws Exception {
		FakeChannel rebuilt = new FakeChannel();
		connection.enqueueChannel(rebuilt);

		channel.fireShutdown(shutdown(true));

		assertEquals(0, connection.createChannelCount, "an application-initiated close must not create a new channel");
		// the holder still points at the original (now closed) channel: a publish is queued, not sent on another one
		listener.notifyDataChange("srv", "tab", dataset(1), 1, null, null);
		assertEquals(0, rebuilt.publishCount(), "nothing may be published on a channel that was not swapped in");
		assertEquals(1, failedListSize(), "the publish must be queued for the closed original channel");
	}

	// ---------------------------------------------------------------------------------------------
	// §5.4 no rebuild when the connection is also closed
	// ---------------------------------------------------------------------------------------------

	@Test
	public void channelCloseWhileConnectionClosedDoesNotRebuild() throws Exception {
		FakeChannel rebuilt = new FakeChannel();
		connection.enqueueChannel(rebuilt);
		connection.setOpen(false);

		channel.fireShutdown(shutdown(false));

		assertEquals(0, connection.createChannelCount,
				"no rebuild when the connection itself is closing - the connection recovery path owns that");
		listener.notifyDataChange("srv", "tab", dataset(1), 1, null, null);
		assertEquals(0, rebuilt.publishCount(), "nothing may be published on a channel that was not swapped in");
		assertEquals(1, failedListSize(), "the publish must be queued while the connection is closed");
	}

	@Test
	public void channelCloseWhileUnloadingDoesNotRebuild() throws Exception {
		FakeChannel rebuilt = new FakeChannel();
		connection.enqueueChannel(rebuilt);
		plugin.unload();
		// unload closed the fake connection too; keep it open so that only the unloading plugin can stop the rebuild
		connection.setOpen(true);

		channel.fireShutdown(shutdown(false));

		assertEquals(0, connection.createChannelCount, "no rebuild while the plugin is unloading");
	}

	// ---------------------------------------------------------------------------------------------
	// §5.5 single-flight + bounded attempts
	// ---------------------------------------------------------------------------------------------

	@Test
	public void overlappingShutdownsRebuildOnlyOnce() throws Exception {
		// the first rebuild is queued but has not run yet: it is in progress, so the second signal must be ignored
		deferRebuilds = true;
		FakeChannel rebuilt = new FakeChannel();
		connection.enqueueChannel(rebuilt);

		channel.fireShutdown(shutdown(false));
		channel.fireShutdown(shutdown(false));

		assertEquals(1, deferredRebuilds.size(), "a shutdown while a rebuild is already in progress must not start another");
		deferredRebuilds.get(0).run();
		assertEquals(1, connection.createChannelCount);
	}

	@Test
	public void repeatedRebuildFailuresStopAfterBoundedAttempts() throws Exception {
		// every createChannel fails; rebuildChannel must try exactly
		// MAX_REBUILD_ATTEMPTS and then give up
		connection.failCreateChannelTimes = 100;
		rebuildNow();

		assertEquals(3, connection.createChannelCount,
				"rebuild must stop after MAX_REBUILD_ATTEMPTS (3) failures, not loop forever");
		assertEquals(List.of(2000L), pauses.subList(0, 1), "a backoff is used between two attempts, never a tight loop");
		assertEquals(2, pauses.size(), "no pause after the last attempt");
	}

	// ---------------------------------------------------------------------------------------------
	// §5.6 oversize row notify -> datasource flush
	// ---------------------------------------------------------------------------------------------

	@Test
	public void oversizedRowNotifyFallsBackToDatasourceFlush() throws Exception {
		Properties settings = settings();
		settings.setProperty("amqpbroadcaster.maxmessagesize", "2048");

		com.servoy.j2db.dataprocessing.BroadcastFilter[] filters = new com.servoy.j2db.dataprocessing.BroadcastFilter[] {
				new com.servoy.j2db.dataprocessing.BroadcastFilter("tab", "col",
						com.servoy.j2db.dataprocessing.BroadcastFilter.BroadcastFilterOperator.IN,
						new Object[] { "x" }) };

		// a big insert payload well over 2048 bytes
		Object[] big = new Object[] { new byte[8192] };
		listener.notifyDataChange("srv", "tab", dataset(1), 1, big, filters);

		assertEquals(1, channel.publishCount(), "exactly one body must be published");
		FakeChannel.Publish p = channel.lastPublish();
		assertTrue(p.size() <= 2048,
				"the published body must be within the limit (a small flush, not the oversized row)");

		// the published body must be a datasource FLUSH NotifyData for the correct
		// datasource, filters preserved
		NotifyData published = deserialize(p.body);
		assertNotNull(published);
		assertEquals(DataSourceUtils.createDBTableDataSource("srv", "tab"), published.dataSource,
				"the flush must carry the db:/srv/tab datasource");
		assertNull(published.pks, "a flush carries no row data");
		assertNotNull(published.broadcastFilters, "broadcastFilters must be preserved on the flush");
		assertEquals(1, published.broadcastFilters.length);
	}

	// ---------------------------------------------------------------------------------------------
	// §5.7 in-limit notify publishes unchanged
	// ---------------------------------------------------------------------------------------------

	@Test
	public void inLimitRowNotifyPublishesRawRowDataUnchanged() throws Exception {
		Object[] small = new Object[] { "small" };
		listener.notifyDataChange("srv", "tab", dataset(42), 1, small, null);

		assertEquals(1, channel.publishCount());
		NotifyData published = deserialize(channel.lastPublish().body);
		assertNotNull(published);
		assertEquals("srv", published.server_name, "the raw row notify must be published unchanged");
		assertEquals(published.table_name, "tab");
		assertNotNull(published.pks, "the pks (raw row data) must be present");
		assertNull(published.dataSource, "an in-limit row notify must not be converted to a flush");
	}

	// ---------------------------------------------------------------------------------------------
	// §5.8 maxmessagesize setting honoured / frame-max derived / 0-unlimited
	// fallback
	// ---------------------------------------------------------------------------------------------

	@Test
	public void maxMessageSizeSettingIsHonouredBelowFrameMax() throws Exception {
		settings().setProperty("amqpbroadcaster.maxmessagesize", "1024");
		assertEquals(1024L, invokeEffectiveMaxMessageSize(), "the explicit setting must win");
	}

	@Test
	public void frameMaxDerivedLimitUsedWhenSettingUnset() throws Exception {
		// no setting, frameMax 1 MB -> 1 MB minus the 16 KB safety margin
		long expected = (1024 * 1024) - (16 * 1024);
		assertEquals(expected, invokeEffectiveMaxMessageSize());
	}

	@Test
	public void unlimitedFrameMaxFallsBackToSafeDefault() throws Exception {
		connection.setFrameMax(0);
		long expected = (16L * 1024 * 1024) - (16 * 1024);
		assertEquals(expected, invokeEffectiveMaxMessageSize(),
				"a 0/unlimited frame max must fall back to the 16 MB-minus-margin default");
	}

	// ---------------------------------------------------------------------------------------------
	// §5.9 oversized BroadcastMessage is skipped, not published
	// ---------------------------------------------------------------------------------------------

	@Test
	public void oversizedBroadcastMessageIsSkippedNotPublished() throws Exception {
		settings().setProperty("amqpbroadcaster.maxmessagesize", "256");
		IBroadcastMessageSender sender = plugin.registerMessageBroadcastConsumer(message -> {
			/* no-op consumer */});
		assertNotNull(sender, "a sender must be returned when the holder is set");

		StringBuilder huge = new StringBuilder();
		for (int i = 0; i < 2000; i++)
			huge.append('x');
		sender.sendMessage(new BroadcastMessage("other-origin", huge.toString(), "name", "channel"));

		assertEquals(0, channel.publishCount(),
				"an oversized BroadcastMessage must never reach basicPublish (channel stays open)");
		assertTrue(channel.isOpen(), "the channel must still be open after skipping the oversize");
	}

	@Test
	public void inLimitBroadcastMessageIsPublished() throws Exception {
		IBroadcastMessageSender sender = plugin.registerMessageBroadcastConsumer(message -> {
			/* no-op */});
		sender.sendMessage(new BroadcastMessage("other-origin", "hello", "name", "channel"));
		assertEquals(1, channel.publishCount(), "a small message must be published normally");
	}

	// ---------------------------------------------------------------------------------------------
	// §5.10 channel never killed by the guard - no oversized body ever reaches
	// basicPublish
	// ---------------------------------------------------------------------------------------------

	@Test
	public void noOversizedBodyEverReachesBasicPublishEvenOnDrain() throws Exception {
		settings().setProperty("amqpbroadcaster.maxmessagesize", "2048");

		// close the channel, queue several oversized row notifies, then rebuild and
		// drain
		channel.close();

		Object[] big = new Object[] { new byte[16384] };
		for (int i = 0; i < 5; i++)
			listener.notifyDataChange("srv", "tab", dataset(i), 1, big, null);
		assertEquals(5, failedListSize());

		FakeChannel rebuilt = new FakeChannel();
		connection.enqueueChannel(rebuilt);
		rebuildNow();

		// every queued oversized entry must have been converted to a small flush on
		// drain
		assertEquals(5, rebuilt.publishCount(), "all five must drain");
		for (FakeChannel.Publish p : rebuilt.publishes) {
			assertTrue(p.size() <= 2048,
					"no raw oversized body may ever be handed to basicPublish (guards against the churn loop)");
			NotifyData nd = deserialize(p.body);
			assertNotNull(nd);
			assertNull(nd.pks, "each drained oversized entry must be a flush, not raw row data");
			assertEquals(DataSourceUtils.createDBTableDataSource("srv", "tab"), nd.dataSource);
		}
	}

	// ---------------------------------------------------------------------------------------------
	// extra: transient publish failure on drain re-queues FIFO and is non-reentrant
	// ---------------------------------------------------------------------------------------------

	@Test
	public void transientPublishFailureOnDrainReQueuesWithoutReentering() throws Exception {
		// close, queue two small notifies
		channel.close();

		listener.notifyDataChange("srv", "tab", dataset(1), 1, new Object[] { "a" }, null);
		listener.notifyDataChange("srv", "tab", dataset(2), 1, new Object[] { "b" }, null);
		assertEquals(2, failedListSize());

		FakeChannel rebuilt = new FakeChannel();
		rebuilt.throwOnNextPublish = new java.io.IOException("transient"); // first drained publish fails
		connection.enqueueChannel(rebuilt);
		rebuildNow();

		// first entry failed -> re-queued; second entry published. One body made it,
		// one is back on the list.
		assertEquals(1, failedListSize(), "the transiently failed entry must be re-queued");
		assertEquals(1, rebuilt.publishCount(), "the other entry must have been published");
	}

	// =============================================================================================
	// helpers
	// =============================================================================================

	/**
	 * Runs a rebuild through the production path: a broker-initiated close of the original channel fires the
	 * shutdown listener that initialize() installed, which runs the rebuild on the same-thread executor.
	 */
	private void rebuildNow() {
		channel.fireShutdown(shutdown(false));
	}

	private long invokeEffectiveMaxMessageSize() {
		return plugin.getEffectiveMaxMessageSize(connection);
	}

	private long effectiveLimit() {
		return invokeEffectiveMaxMessageSize();
	}

	private Properties settings() {
		return settings;
	}

	private int failedListSize() {
		return listener.failedList.size();
	}

	private static com.servoy.j2db.dataprocessing.IDataSet dataset(int pk) {
		return new com.servoy.j2db.dataprocessing.BufferedDataSet(new String[] { "pk" },
				java.util.Collections.singletonList(new Object[] { Integer.valueOf(pk) }));
	}

	private static NotifyData deserialize(byte[] body) throws Exception {
		try (java.io.ObjectInputStream ois = new java.io.ObjectInputStream(new java.io.ByteArrayInputStream(body))) {
			return (NotifyData) ois.readObject();
		}
	}

	/**
	 * A non-application-initiated shutdown fires a rebuild; an
	 * application-initiated one does not.
	 */
	private static com.rabbitmq.client.ShutdownSignalException shutdown(boolean appInitiated) {
		return new com.rabbitmq.client.ShutdownSignalException(false, appInitiated, null, "fake-channel");
	}

	/**
	 * An ExecutorService that runs submitted tasks on the calling thread, so the
	 * rebuild is synchronous.
	 */
	private static class SameThreadExecutorService extends AbstractExecutorService {
		private volatile boolean shutdown = false;

		@Override
		public void execute(Runnable command) {
			command.run();
		}

		@Override
		public void shutdown() {
			shutdown = true;
		}

		@Override
		public List<Runnable> shutdownNow() {
			shutdown = true;
			return new AbstractList<Runnable>() {
				@Override
				public Runnable get(int index) {
					throw new IndexOutOfBoundsException();
				}

				@Override
				public int size() {
					return 0;
				}
			};
		}

		@Override
		public boolean isShutdown() {
			return shutdown;
		}

		@Override
		public boolean isTerminated() {
			return shutdown;
		}

		@Override
		public boolean awaitTermination(long timeout, TimeUnit unit) {
			return true;
		}
	}

	/**
	 * Captures the {@link DataNotifyListener} that initialize() registers, so the
	 * tests publish through it.
	 */
	private static final class RecordingDataNotifyService implements IDataNotifyService {
		DataNotifyListener registered;

		@Override
		public void registerDataNotifyListener(com.servoy.j2db.plugins.IDataNotifyListener l) {
			registered = (DataNotifyListener) l;
		}

		@Override
		public void deregisterDataNotifyListener(com.servoy.j2db.plugins.IDataNotifyListener l) {
		}

		@Override
		public String[] getUsedDataSources() {
			return new String[0];
		}

		@Override
		public void flushCachedDatabaseData(String dataSource,
				com.servoy.j2db.dataprocessing.BroadcastFilter[] clientBroadcastFilters) {
		}

		@Override
		public void notifyDataChange(String server_name, String table_name, com.servoy.j2db.dataprocessing.IDataSet pks,
				int action, Object[] insertColumnData,
				com.servoy.j2db.dataprocessing.BroadcastFilter[] broadcastFilters) {
		}
	}
}
