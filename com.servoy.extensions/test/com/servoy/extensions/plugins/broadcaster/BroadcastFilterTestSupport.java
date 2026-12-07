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

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.ObjectInputFilter;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.io.Serializable;
import java.util.Collection;
import java.util.EnumSet;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Shared helpers of the SVY-21887 deserialization filter tests: producer-like serialization, filtered
 * deserialization, a hand-written {@link ObjectInputFilter.FilterInfo}, a recording filter and test-local
 * Serializable classes (a gadget that must never be instantiated, a legitimate looking extra type, nested types).
 */
@SuppressWarnings("nls")
final class BroadcastFilterTestSupport
{
	private BroadcastFilterTestSupport()
	{
	}

	/** Plain ObjectOutputStream exactly like the producer (DataNotifyListener.serialize). */
	static byte[] serialize(Object o) throws IOException
	{
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		try (ObjectOutputStream oos = new ObjectOutputStream(out))
		{
			oos.writeObject(o);
		}
		return out.toByteArray();
	}

	/** Reads like the consumer: the filter is installed with the body length and the given extra names. */
	static Object deserialize(byte[] body, Collection<String> extra) throws IOException, ClassNotFoundException
	{
		return read(body, new BroadcastObjectInputFilter(body.length, extra));
	}

	static Object deserialize(byte[] body) throws IOException, ClassNotFoundException
	{
		return deserialize(body, null);
	}

	static Object read(byte[] body, ObjectInputFilter filter) throws IOException, ClassNotFoundException
	{
		try (ObjectInputStream ois = new ObjectInputStream(new ByteArrayInputStream(body)))
		{
			ois.setObjectInputFilter(filter);
			return ois.readObject();
		}
	}

	static Object roundTrip(Object o) throws IOException, ClassNotFoundException
	{
		return deserialize(serialize(o));
	}

	/** A chain of nested Object[] with the given number of array levels, built iteratively. */
	static Object[] chain(int depth)
	{
		Object[] current = new Object[] { "leaf" };
		for (int i = 1; i < depth; i++)
		{
			current = new Object[] { current };
		}
		return current;
	}

	/** Hand-written FilterInfo, returns exactly what it was given and records nothing. */
	static final class StubFilterInfo implements ObjectInputFilter.FilterInfo
	{
		private final Class< ? > serialClass;
		private final long arrayLength;
		private final long depth;
		private final long references;
		private final long streamBytes;

		StubFilterInfo(Class< ? > serialClass, long arrayLength, long depth, long references, long streamBytes)
		{
			this.serialClass = serialClass;
			this.arrayLength = arrayLength;
			this.depth = depth;
			this.references = references;
			this.streamBytes = streamBytes;
		}

		static StubFilterInfo of(Class< ? > c)
		{
			return new StubFilterInfo(c, -1, 1, 1, 1);
		}

		static StubFilterInfo withDepth(Class< ? > c, long depth)
		{
			return new StubFilterInfo(c, -1, depth, 1, 1);
		}

		static StubFilterInfo withReferences(Class< ? > c, long references)
		{
			return new StubFilterInfo(c, -1, 1, references, 1);
		}

		static StubFilterInfo withStreamBytes(Class< ? > c, long streamBytes)
		{
			return new StubFilterInfo(c, -1, 1, 1, streamBytes);
		}

		static StubFilterInfo withArrayLength(Class< ? > c, long arrayLength)
		{
			return new StubFilterInfo(c, arrayLength, 1, 1, 1);
		}

		@Override
		public Class< ? > serialClass()
		{
			return serialClass;
		}

		@Override
		public long arrayLength()
		{
			return arrayLength;
		}

		@Override
		public long depth()
		{
			return depth;
		}

		@Override
		public long references()
		{
			return references;
		}

		@Override
		public long streamBytes()
		{
			return streamBytes;
		}
	}

	/** Hand-written filter that only records every class the stream asks about (arrays unwrapped) and delegates the decision. */
	static final class RecordingFilter implements ObjectInputFilter
	{
		private final ObjectInputFilter delegate;
		/** names of the non array classes seen in the stream (the array components are in arrayComponents) */
		final Set<String> wireClasses = new TreeSet<>();
		/** innermost component names of the array classes seen in the stream (primitives skipped), e.g. java.lang.Object for Object[] */
		final Set<String> arrayComponents = new TreeSet<>();
		final Set<Status> results = EnumSet.noneOf(Status.class);

		RecordingFilter(ObjectInputFilter delegate)
		{
			this.delegate = delegate;
		}

		@Override
		public Status checkInput(FilterInfo info)
		{
			Class< ? > c = info.serialClass();
			if (c != null)
			{
				boolean array = false;
				while (c.isArray())
				{
					array = true;
					c = c.getComponentType();
				}
				if (!c.isPrimitive()) (array ? arrayComponents : wireClasses).add(c.getName());
			}
			Status status = delegate.checkInput(info);
			results.add(status);
			return status;
		}
	}

	/** Reads the object through a RecordingFilter that delegates to the real filter. */
	static RecordingFilter readRecording(byte[] body, Collection<String> extra) throws IOException, ClassNotFoundException
	{
		RecordingFilter recording = new RecordingFilter(new BroadcastObjectInputFilter(body.length, extra));
		read(body, recording);
		return recording;
	}

	/** A gadget: when it is ever deserialized its readObject runs and the counter goes up. Must stay 0 in the rejection tests. */
	static class Gadget implements Serializable
	{
		private static final long serialVersionUID = 1L;
		static final AtomicInteger READ_OBJECT_CALLS = new AtomicInteger();

		final String payload;

		Gadget(String payload)
		{
			this.payload = payload;
		}

		private void readObject(ObjectInputStream in) throws IOException, ClassNotFoundException
		{
			READ_OBJECT_CALLS.incrementAndGet();
			in.defaultReadObject();
		}
	}

	/** A harmless Serializable data class that is only accepted when it is listed in the extra allowed setting. */
	static final class ExtraType implements Serializable
	{
		private static final long serialVersionUID = 1L;
		final String value;

		ExtraType(String value)
		{
			this.value = value;
		}

		@Override
		public boolean equals(Object obj)
		{
			return obj instanceof ExtraType && Objects.equals(value, ((ExtraType)obj).value);
		}

		@Override
		public int hashCode()
		{
			return Objects.hashCode(value);
		}
	}

	/** Outer and nested Serializable classes, to prove that listing Outer does not allow Outer$Inner. */
	static class Outer implements Serializable
	{
		private static final long serialVersionUID = 1L;

		static class Inner implements Serializable
		{
			private static final long serialVersionUID = 1L;
			final String value;

			Inner(String value)
			{
				this.value = value;
			}
		}
	}
}
