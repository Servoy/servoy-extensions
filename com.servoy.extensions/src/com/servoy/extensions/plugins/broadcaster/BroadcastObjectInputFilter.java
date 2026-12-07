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

import java.io.ObjectInputFilter;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.Set;

import com.servoy.j2db.util.Debug;

/**
 * Allow-list {@link ObjectInputFilter} for the objects received from the AMQP databroadcast exchange (SVY-21887).
 * <p>
 * The list is an EXACT list of binary class names (as returned by {@link Class#getName()}); there is no prefix, package or
 * wildcard matching anywhere, neither in the built-in list nor in the extra-allowed setting. Arrays are judged by their
 * innermost component type after unwrapping all dimensions; arrays of primitives are always allowed. The result is only
 * ever {@link ObjectInputFilter.Status#ALLOWED} or {@link ObjectInputFilter.Status#REJECTED}, never UNDECIDED, so the
 * JVM wide jdk.serialFilter is never consulted.
 * <p>
 * Cross-check against the core classes (servoy_shared, servoy_base), verified for this implementation:
 * <ul>
 * <li>ValueFactory has exactly the Serializable nested classes NullValue, TableFlushValue, DbIdentValue, BlobMarkerValue, ArrayValue.</li>
 * <li>BroadcastFilter has the nested enum BroadcastFilterOperator.</li>
 * <li>ColumnType (extends BaseColumnType) is written as ReplacedObject (writeReplace).</li>
 * <li>Custom serialization hooks among the allowed classes: only ReplacedObject.readResolve() (accepted risk, the classes of its
 * payload are still filtered). No custom readObject/readObjectNoData was found in the other allowed core classes.</li>
 * </ul>
 * An Object[] is on the wire as an array class whose innermost component is java.lang.Object; that is allowed only as an
 * array component (java.lang.Object itself is not in the exact list, see {@link #isAllowed(String)}).
 * <p>
 * Limits are derived from the body length of the delivery, so they only stop bombs and never legitimate sizes.
 */
@SuppressWarnings("nls")
final class BroadcastObjectInputFilter implements ObjectInputFilter
{
	/** Maximum object graph depth; a real databroadcast is about 6-8 deep. */
	static final int MAX_DEPTH = 50;

	/** Minimum value for the maximum number of references. */
	static final long MIN_MAX_REFERENCES = 10_000;

	/** Multiplier of the body length for the maximum number of references. */
	static final long REFERENCES_PER_BODY_BYTE = 10;

	/** The exact binary class names that are allowed (no wildcards). */
	static final Set<String> BUILT_IN_ALLOWED;

	static
	{
		Set<String> s = new LinkedHashSet<>();
		// root messages
		s.add("com.servoy.extensions.plugins.broadcaster.NotifyData");
		s.add("com.servoy.extensions.plugins.broadcaster.BroadcastMessage");
		// data sets and filters
		s.add("com.servoy.j2db.dataprocessing.BufferedDataSet");
		s.add("com.servoy.j2db.dataprocessing.DataSetWithIndex");
		s.add("com.servoy.j2db.dataprocessing.BroadcastFilter");
		s.add("com.servoy.j2db.dataprocessing.BroadcastFilter$BroadcastFilterOperator");
		// value markers
		s.add("com.servoy.j2db.dataprocessing.ValueFactory$NullValue");
		s.add("com.servoy.j2db.dataprocessing.ValueFactory$TableFlushValue");
		s.add("com.servoy.j2db.dataprocessing.ValueFactory$DbIdentValue");
		s.add("com.servoy.j2db.dataprocessing.ValueFactory$BlobMarkerValue");
		s.add("com.servoy.j2db.dataprocessing.ValueFactory$ArrayValue");
		// column types (on the wire as ReplacedObject)
		s.add("com.servoy.j2db.query.ColumnType");
		s.add("com.servoy.base.query.BaseColumnType");
		s.add("com.servoy.j2db.util.SafeArrayList");
		s.add("com.servoy.j2db.util.UUID");
		s.add("com.servoy.j2db.util.serialize.ReplacedObject");
		// jdk value types
		s.add("java.lang.String");
		s.add("java.lang.Number");
		s.add("java.lang.Integer");
		s.add("java.lang.Long");
		s.add("java.lang.Short");
		s.add("java.lang.Byte");
		s.add("java.lang.Double");
		s.add("java.lang.Float");
		s.add("java.lang.Boolean");
		s.add("java.lang.Character");
		s.add("java.lang.Enum");
		s.add("java.math.BigDecimal");
		s.add("java.math.BigInteger");
		s.add("java.util.Date");
		s.add("java.sql.Timestamp");
		s.add("java.sql.Date");
		s.add("java.sql.Time");
		s.add("java.util.UUID");
		s.add("java.util.ArrayList");
		BUILT_IN_ALLOWED = Collections.unmodifiableSet(s);
	}

	private final long maxArray;
	private final long maxBytes;
	private final long maxReferences;
	private final Set<String> extraAllowed;
	private volatile String rejectedClassName;

	BroadcastObjectInputFilter(int bodyLength, Collection<String> extraAllowed)
	{
		this.maxArray = bodyLength;
		this.maxBytes = bodyLength;
		this.maxReferences = Math.max(MIN_MAX_REFERENCES, REFERENCES_PER_BODY_BYTE * bodyLength);
		this.extraAllowed = extraAllowed == null ? Collections.emptySet() : new HashSet<>(extraAllowed);
	}

	@Override
	public Status checkInput(FilterInfo info)
	{
		try
		{
			// limits first: the JDK also calls with serialClass() == null (back references)
			if (info.depth() > MAX_DEPTH) return reject("<depth " + info.depth() + " exceeds " + MAX_DEPTH + ">");
			if (info.references() > maxReferences) return reject("<references " + info.references() + " exceeds " + maxReferences + ">");
			if (info.streamBytes() > maxBytes) return reject("<stream bytes " + info.streamBytes() + " exceeds " + maxBytes + ">");
			if (info.arrayLength() >= 0 && info.arrayLength() > maxArray) return reject("<array length " + info.arrayLength() + " exceeds " + maxArray + ">");

			Class< ? > c = info.serialClass();
			if (c == null) return Status.ALLOWED;

			boolean array = false;
			while (c.isArray())
			{
				array = true;
				c = c.getComponentType();
			}
			if (c.isPrimitive()) return Status.ALLOWED;
			// Object[] is an array of Object; java.lang.Object is only accepted as an array component
			if (array && c == Object.class) return Status.ALLOWED;
			if (isAllowed(c.getName())) return Status.ALLOWED;
			return reject(info.serialClass().getTypeName());
		}
		catch (Throwable t)
		{
			// fail closed
			Debug.error("Unexpected error in the databroadcast deserialization filter, rejecting", t);
			return reject("<filter error>");
		}
	}

	private Status reject(String name)
	{
		if (rejectedClassName == null) rejectedClassName = name;
		return Status.REJECTED;
	}

	/**
	 * @return the name of the first class (or limit) that was rejected by this filter, or null when nothing was rejected.
	 */
	String getRejectedClassName()
	{
		return rejectedClassName;
	}

	/**
	 * Exact name lookup (no prefix or wildcard logic) in the built-in list and in the extra allowed names.
	 */
	boolean isAllowed(String className)
	{
		return className != null && (BUILT_IN_ALLOWED.contains(className) || extraAllowed.contains(className));
	}

	/**
	 * Parses the comma separated list of exact class names of the extra allowed setting.
	 */
	static Set<String> parseExtraAllowed(String setting)
	{
		return parseExtraAllowed(setting, null);
	}

	/**
	 * Parses the comma separated list of exact class names of the extra allowed setting. Entries are trimmed, empty entries
	 * are ignored, entries containing a '*' are dropped and added to ignored (when not null).
	 */
	static Set<String> parseExtraAllowed(String setting, Collection<String> ignored)
	{
		Set<String> result = new LinkedHashSet<>();
		if (setting == null) return result;
		for (String entry : setting.split(","))
		{
			String name = entry.trim();
			if (name.isEmpty()) continue;
			if (name.indexOf('*') >= 0)
			{
				if (ignored != null) ignored.add(name);
				continue;
			}
			result.add(name);
		}
		return result;
	}
}
