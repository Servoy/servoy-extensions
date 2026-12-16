package com.servoy.extensions.plugins.rest_ws;

import org.apache.commons.pool2.impl.GenericKeyedObjectPool;

import com.servoy.j2db.server.shared.IHeadlessClient;

/**
 * Lets the tests of the servlets sub package set the client pool of a {@link RestWSPlugin}: the pool is package-private
 * (normally it is built from the settings, and that starts headless clients), and the servlet tests are in another package.
 */
public final class RestWSPluginTestAccess
{
	private RestWSPluginTestAccess()
	{
	}

	public static void setClientPool(RestWSPlugin plugin, GenericKeyedObjectPool<String, IHeadlessClient> pool)
	{
		plugin.clientPool = pool;
	}
}
