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

import static com.servoy.extensions.plugins.broadcaster.BroadcastFilterTestSupport.chain;
import static com.servoy.extensions.plugins.broadcaster.BroadcastFilterTestSupport.deserialize;
import static com.servoy.extensions.plugins.broadcaster.BroadcastFilterTestSupport.serialize;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.InvalidClassException;
import java.io.ObjectInputFilter;
import java.io.ObjectInputFilter.Status;
import java.io.ObjectInputStream;
import java.io.StreamCorruptedException;
import java.lang.reflect.Array;
import java.net.URI;
import java.nio.ByteBuffer;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedList;
import java.util.List;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import com.servoy.extensions.plugins.broadcaster.BroadcastFilterTestSupport.Gadget;
import com.servoy.extensions.plugins.broadcaster.BroadcastFilterTestSupport.StubFilterInfo;
import com.servoy.j2db.dataprocessing.BroadcastFilter;

/**
 * SVY-21887, spec 3.7 B: everything that is not on the exact allow list is rejected, the limits stop bombs, and a
 * rejected class is never instantiated (the gadget counts its readObject calls).
 */
@SuppressWarnings("nls")
public class BroadcastObjectInputFilterRejectionTest
{
	/** The exact allow list of spec 3.1, written out here on purpose: a change of the production list must be a conscious change of this test. */
	static final Set<String> EXPECTED_BUILT_IN = new TreeSet<>(Arrays.asList( //
		"com.servoy.extensions.plugins.broadcaster.NotifyData", "com.servoy.extensions.plugins.broadcaster.BroadcastMessage",
		"com.servoy.j2db.dataprocessing.BufferedDataSet", "com.servoy.j2db.dataprocessing.DataSetWithIndex", "com.servoy.j2db.dataprocessing.BroadcastFilter",
		"com.servoy.j2db.dataprocessing.BroadcastFilter$BroadcastFilterOperator", "com.servoy.j2db.dataprocessing.ValueFactory$NullValue",
		"com.servoy.j2db.dataprocessing.ValueFactory$TableFlushValue", "com.servoy.j2db.dataprocessing.ValueFactory$DbIdentValue",
		"com.servoy.j2db.dataprocessing.ValueFactory$BlobMarkerValue", "com.servoy.j2db.dataprocessing.ValueFactory$ArrayValue", "com.servoy.j2db.query.ColumnType",
		"com.servoy.base.query.BaseColumnType", "com.servoy.j2db.util.SafeArrayList", "com.servoy.j2db.util.UUID", "com.servoy.j2db.util.serialize.ReplacedObject",
		"java.lang.String", "java.lang.Number", "java.lang.Integer", "java.lang.Long", "java.lang.Short", "java.lang.Byte", "java.lang.Double", "java.lang.Float",
		"java.lang.Boolean", "java.lang.Character", "java.lang.Enum", "java.math.BigDecimal", "java.math.BigInteger", "java.util.Date", "java.sql.Timestamp",
		"java.sql.Date", "java.sql.Time", "java.util.UUID", "java.util.ArrayList"));

	@BeforeEach
	public void resetGadget()
	{
		Gadget.READ_OBJECT_CALLS.set(0);
	}

	private static BroadcastObjectInputFilter filter(int bodyLength)
	{
		return new BroadcastObjectInputFilter(bodyLength, null);
	}

	private static InvalidClassException assertRejected(byte[] body)
	{
		InvalidClassException ex = assertThrows(InvalidClassException.class, () -> deserialize(body));
		assertTrue(ex.getMessage().contains("REJECTED"), "message: " + ex.getMessage());
		return ex;
	}

	private static void assertRejectedClass(byte[] body, String expectedName)
	{
		BroadcastObjectInputFilter filter = new BroadcastObjectInputFilter(body.length, null);
		assertThrows(InvalidClassException.class, () -> BroadcastFilterTestSupport.read(body, filter));
		assertNotNull(filter.getRejectedClassName());
		assertTrue(filter.getRejectedClassName().contains(expectedName), "rejected name: " + filter.getRejectedClassName());
	}

	private static NotifyData notifyWithCell(Object cell)
	{
		return new NotifyData("other", "crm", "orders", null, 2, new Object[] { "ok", cell }, null);
	}

	// B.1
	@Test
	public void hashMapAsRootIsRejected() throws Exception
	{
		byte[] body = serialize(new HashMap<String, String>());

		assertRejected(body);
		assertRejectedClass(body, "java.util.HashMap");
	}

	@Test
	public void hashMapNestedInAValidNotifyDataIsRejected() throws Exception
	{
		byte[] body = serialize(notifyWithCell(new HashMap<String, String>()));

		assertRejected(body);
		assertRejectedClass(body, "java.util.HashMap");
	}

	// B.2
	@Test
	public void gadgetAsRootIsRejectedAndNeverRead() throws Exception
	{
		byte[] body = serialize(new Gadget("boom"));

		assertRejected(body);
		assertRejectedClass(body, Gadget.class.getName());
		assertEquals(0, Gadget.READ_OBJECT_CALLS.get(), "the gadget must never be deserialized");
	}

	@Test
	public void gadgetNestedInACellIsRejectedAndNeverRead() throws Exception
	{
		byte[] body = serialize(notifyWithCell(new Gadget("boom")));

		assertRejected(body);
		assertEquals(0, Gadget.READ_OBJECT_CALLS.get(), "the gadget must never be deserialized");
	}

	@Test
	public void theGadgetIsReallyDeserializedWithoutAFilter() throws Exception
	{
		// guards the other gadget tests: with no filter the readObject counter does go up, so "0" means "blocked"
		byte[] body = serialize(new Gadget("boom"));

		try (ObjectInputStream ois = new ObjectInputStream(new ByteArrayInputStream(body)))
		{
			assertEquals(Gadget.class, ois.readObject().getClass());
		}
		assertEquals(1, Gadget.READ_OBJECT_CALLS.get());
	}

	// B.3
	static Stream<Arguments> rejectedArrays()
	{
		return Stream.of(Arguments.of("HashMap[]", new HashMap[] { new HashMap<String, String>() }, "java.util.HashMap"),
			Arguments.of("Gadget[]", new Gadget[] { new Gadget("a") }, Gadget.class.getName()),
			Arguments.of("Gadget[][]", new Gadget[][] { { new Gadget("a") } }, Gadget.class.getName()),
			Arguments.of("empty Gadget[]", new Gadget[0], Gadget.class.getName()),
			Arguments.of("Object[] with Gadget", new Object[] { "x", new Gadget("a") }, Gadget.class.getName()),
			Arguments.of("Object[][] with HashMap", new Object[][] { { new HashMap<String, String>() } }, "java.util.HashMap"));
	}

	@ParameterizedTest(name = "{0}")
	@MethodSource("rejectedArrays")
	public void arraysOfRejectedClassesAreRejected(String name, Object array, String rejectedName) throws Exception
	{
		byte[] body = serialize(array);

		assertRejected(body);
		assertRejectedClass(body, rejectedName);
		assertEquals(0, Gadget.READ_OBJECT_CALLS.get());
	}

	// B.4
	static Stream<Arguments> jdkClasses() throws Exception
	{
		return Stream.of(Arguments.of("LinkedList", new LinkedList<String>(List.of("a"))), Arguments.of("PriorityQueue", new PriorityQueue<Integer>(List.of(1, 2))),
			Arguments.of("URL", URI.create("http://localhost/x").toURL()), Arguments.of("Instant", Instant.ofEpochSecond(1)),
			Arguments.of("Arrays.asList", Arrays.asList("a", "b")), Arguments.of("List.of", List.of("a", "b")),
			Arguments.of("TreeSet", new TreeSet<String>(List.of("a"))), Arguments.of("StringBuilder", new StringBuilder("x")),
			Arguments.of("Object[] with Instant", new Object[] { Instant.ofEpochSecond(1) }));
	}

	@ParameterizedTest(name = "{0}")
	@MethodSource("jdkClasses")
	public void jdkClassesOutsideTheExactListAreRejected(String name, Object value) throws Exception
	{
		assertRejected(serialize(value));
		assertRejected(serialize(notifyWithCell(value)));
	}

	// B.5
	@ParameterizedTest
	@ValueSource(strings = { "Blob", "ClientInfo", "ThinIDataSetCopy", "FindState", "JSDataSet", "IndexInfo", "IDataServer$InsertResult" })
	public void otherSerializableDataprocessingClassesAreRejected(String simpleName) throws Exception
	{
		// loaded by name on purpose: the filter decides on class names, and some of these classes are not public or are nested
		Class< ? > c = Class.forName("com.servoy.j2db.dataprocessing." + simpleName, false, getClass().getClassLoader());
		assertTrue(java.io.Serializable.class.isAssignableFrom(c), simpleName + " is expected to be Serializable");
		BroadcastObjectInputFilter filter = filter(1000);

		assertEquals(Status.REJECTED, filter.checkInput(StubFilterInfo.of(c)));
		assertEquals(Status.REJECTED, filter.checkInput(StubFilterInfo.of(Array.newInstance(c, 0).getClass())));
		assertEquals(c.getTypeName(), filter.getRejectedClassName());
	}

	@ParameterizedTest
	@ValueSource(strings = { "com.servoy.j2db.util.Other", "com.servoy.j2db.dataprocessing.BufferedDataSetX", "com.servoy.j2db.dataprocessing.sub.Foo",
		"com.servoy.j2db.dataprocessingx.Foo", "com.servoy.j2db.dataprocessing.BufferedDataSet$Inner", "com.servoy.j2db.dataprocessing.", "com.servoy.j2db.*",
		"com.servoy.j2db.dataprocessing.*", "*", "", "java.util.HashMap", "java.lang.Object", "java.lang.Runtime", "java.util.List", "java.lang.string",
		"JAVA.LANG.STRING", " java.lang.String", "java.lang.String ", "java.lang.String\n" })
	public void lookAlikeNamesAreNotAllowed(String name)
	{
		assertFalse(filter(1000).isAllowed(name), "'" + name + "' must not be allowed");
	}

	@Test
	public void isAllowedHandlesNull()
	{
		assertFalse(filter(1000).isAllowed(null));
	}

	@Test
	public void theBuiltInListIsExactlyTheSpecTable()
	{
		assertEquals(EXPECTED_BUILT_IN, new TreeSet<>(BroadcastObjectInputFilter.BUILT_IN_ALLOWED));
		for (String name : BroadcastObjectInputFilter.BUILT_IN_ALLOWED)
		{
			assertFalse(name.contains("*"), name);
		}
	}

	@Test
	public void everyExactBuiltInNameIsAllowedAndEveryOneCharacterVariantIsRejected()
	{
		BroadcastObjectInputFilter filter = filter(1000);
		for (String name : EXPECTED_BUILT_IN)
		{
			assertTrue(filter.isAllowed(name), name);
			assertFalse(filter.isAllowed(name + "X"), name + "X");
			assertFalse(filter.isAllowed(name.substring(0, name.length() - 1)), name + " minus last char");
			assertFalse(filter.isAllowed(name.substring(1)), name + " minus first char");
			assertFalse(filter.isAllowed("x" + name), "x" + name);
			if (!name.toLowerCase().equals(name))
			{
				assertFalse(filter.isAllowed(name.toLowerCase()), name.toLowerCase());
			}
		}
	}

	@Test
	public void everyBuiltInClassAndEveryArrayOfItIsAllowedThroughTheRealClassCheck() throws Exception
	{
		for (String name : EXPECTED_BUILT_IN)
		{
			// loaded by name on purpose: the allow list holds class names, and this checks that each name is a real class
			Class< ? > c = Class.forName(name, false, getClass().getClassLoader());
			BroadcastObjectInputFilter filter = filter(1000);
			assertEquals(Status.ALLOWED, filter.checkInput(StubFilterInfo.of(c)), name);
			assertEquals(Status.ALLOWED, filter.checkInput(StubFilterInfo.of(Array.newInstance(c, 0).getClass())), name + "[]");
			assertEquals(Status.ALLOWED, filter.checkInput(StubFilterInfo.of(Array.newInstance(c, 0, 0).getClass())), name + "[][]");
			assertNull(filter.getRejectedClassName(), name);
		}
	}

	// B.6
	@Test
	public void aDepthBombIsRejectedByTheDepthLimit() throws Exception
	{
		byte[] body = serialize(chain(60));

		assertRejected(body);
		assertRejectedClass(body, "depth");
	}

	@Test
	public void aChainOfDepth40Passes() throws Exception
	{
		// documents the boundary: real graphs are 6-8 deep, 40 nested arrays are still fine (MAX_DEPTH is 50)
		Object[] read = (Object[])deserialize(serialize(chain(40)));

		Object current = read;
		int levels = 0;
		while (current instanceof Object[] && ((Object[])current)[0] instanceof Object[])
		{
			current = ((Object[])current)[0];
			levels++;
		}
		assertEquals(39, levels);
		assertEquals("leaf", ((Object[])current)[0]);
	}

	@Test
	public void theDepthLimitIs50ThroughTheStubFilterInfo()
	{
		BroadcastObjectInputFilter filter = filter(1000);

		assertEquals(50, BroadcastObjectInputFilter.MAX_DEPTH);
		assertEquals(Status.ALLOWED, filter.checkInput(StubFilterInfo.withDepth(String.class, 50)));
		assertEquals(Status.REJECTED, filter.checkInput(StubFilterInfo.withDepth(String.class, 51)));
	}

	// B.7
	@Test
	public void aByteArrayDeclaringIntegerMaxValueIsRejectedBeforeAnyAllocation() throws Exception
	{
		byte[] body = serialize(new byte[] { 1, 2, 3, 4 });
		// the stream ends with the int length (4) followed by the 4 data bytes
		assertEquals(4, ByteBuffer.wrap(body).getInt(body.length - 8));
		assertArrayEquals(new byte[] { 1, 2, 3, 4 }, (byte[])deserialize(body));
		ByteBuffer.wrap(body).putInt(body.length - 8, Integer.MAX_VALUE);

		assertRejected(body);
		assertRejectedClass(body, "array length");
	}

	@Test
	public void anObjectArrayDeclaringIntegerMaxValueIsRejectedBeforeAnyAllocation() throws Exception
	{
		byte[] body = serialize(new Object[4]);
		// the stream ends with the int length (4) followed by 4 null markers
		assertEquals(4, ByteBuffer.wrap(body).getInt(body.length - 8));
		assertEquals(4, ((Object[])deserialize(body)).length);
		ByteBuffer.wrap(body).putInt(body.length - 8, Integer.MAX_VALUE);

		assertRejected(body);
		assertRejectedClass(body, "array length");
	}

	@Test
	public void arrayLengthIsLimitedByTheBodyLength()
	{
		BroadcastObjectInputFilter filter = filter(1000);

		assertEquals(Status.ALLOWED, filter.checkInput(StubFilterInfo.withArrayLength(byte[].class, 1000)));
		assertEquals(Status.REJECTED, filter.checkInput(StubFilterInfo.withArrayLength(byte[].class, 1001)));
		assertEquals(Status.REJECTED, filter.checkInput(StubFilterInfo.withArrayLength(Object[].class, Integer.MAX_VALUE)));
		assertEquals(Status.ALLOWED, filter.checkInput(StubFilterInfo.withArrayLength(Object[].class, 0)));
		assertEquals(Status.ALLOWED, filter.checkInput(StubFilterInfo.of(String.class)), "no array: length -1");
	}

	// B.8
	@Test
	public void referencesLimitIsTheLargerOf10000AndTenTimesTheBody()
	{
		BroadcastObjectInputFilter small = filter(1000);
		BroadcastObjectInputFilter large = filter(5000);

		assertEquals(Status.ALLOWED, small.checkInput(StubFilterInfo.withReferences(String.class, 10_000)));
		assertEquals(Status.REJECTED, small.checkInput(StubFilterInfo.withReferences(String.class, 10_001)));
		assertEquals(Status.ALLOWED, large.checkInput(StubFilterInfo.withReferences(String.class, 50_000)));
		assertEquals(Status.REJECTED, large.checkInput(StubFilterInfo.withReferences(String.class, 50_001)));
	}

	@Test
	public void streamBytesAreLimitedByTheBodyLength()
	{
		BroadcastObjectInputFilter filter = filter(1000);

		assertEquals(Status.ALLOWED, filter.checkInput(StubFilterInfo.withStreamBytes(String.class, 1000)));
		assertEquals(Status.REJECTED, filter.checkInput(StubFilterInfo.withStreamBytes(String.class, 1001)));
		assertTrue(filter.getRejectedClassName().contains("stream bytes"), filter.getRejectedClassName());
	}

	// B.9
	@Test
	public void aNullClassIsAllowedWhenTheLimitsPass()
	{
		assertEquals(Status.ALLOWED, filter(1000).checkInput(StubFilterInfo.of(null)));
		assertEquals(Status.ALLOWED, filter(1000).checkInput(new StubFilterInfo(null, -1, 50, 10_000, 1000)));
	}

	@Test
	public void aNullClassIsRejectedWhenAnyLimitIsExceeded()
	{
		assertEquals(Status.REJECTED, filter(1000).checkInput(StubFilterInfo.withDepth(null, 51)));
		assertEquals(Status.REJECTED, filter(1000).checkInput(StubFilterInfo.withReferences(null, 10_001)));
		assertEquals(Status.REJECTED, filter(1000).checkInput(StubFilterInfo.withStreamBytes(null, 1001)));
		assertEquals(Status.REJECTED, filter(1000).checkInput(StubFilterInfo.withArrayLength(null, 1001)));
	}

	@Test
	public void limitsAreCheckedBeforeTheClassCheck()
	{
		// an allowed class does not get a free pass when a limit is exceeded
		assertEquals(Status.REJECTED, filter(1000).checkInput(StubFilterInfo.withDepth(String.class, 51)));
		assertEquals(Status.REJECTED, filter(1000).checkInput(StubFilterInfo.withArrayLength(byte[].class, 5000)));
	}

	// B.10
	static Stream<Arguments> classesAndStatus()
	{
		return Stream.of(Arguments.of(String.class, Status.ALLOWED), Arguments.of(String[][].class, Status.ALLOWED), Arguments.of(int[].class, Status.ALLOWED),
			Arguments.of(float[].class, Status.ALLOWED), Arguments.of(long[][].class, Status.ALLOWED), Arguments.of(Object[].class, Status.ALLOWED),
			Arguments.of(Object[][].class, Status.ALLOWED), Arguments.of(Timestamp[].class, Status.ALLOWED), Arguments.of(BroadcastFilter[].class, Status.ALLOWED),
			Arguments.of(NotifyData.class, Status.ALLOWED), Arguments.of(BroadcastMessage.class, Status.ALLOWED), Arguments.of(null, Status.ALLOWED),
			Arguments.of(HashMap.class, Status.REJECTED), Arguments.of(HashMap[].class, Status.REJECTED), Arguments.of(Gadget.class, Status.REJECTED),
			Arguments.of(Gadget[][].class, Status.REJECTED), Arguments.of(Object.class, Status.REJECTED), Arguments.of(Runnable.class, Status.REJECTED),
			Arguments.of(Instant.class, Status.REJECTED), Arguments.of(java.io.Serializable.class, Status.REJECTED));
	}

	@ParameterizedTest
	@MethodSource("classesAndStatus")
	public void theFilterNeverReturnsUndecided(Class< ? > c, Status expected)
	{
		Status status = filter(1000).checkInput(StubFilterInfo.of(c));

		assertEquals(expected, status);
		assertTrue(status == Status.ALLOWED || status == Status.REJECTED);
	}

	@Test
	public void anUnexpectedErrorInsideTheFilterFailsClosed()
	{
		ObjectInputFilter.FilterInfo throwing = new ObjectInputFilter.FilterInfo()
		{
			@Override
			public Class< ? > serialClass()
			{
				throw new IllegalStateException("broken");
			}

			@Override
			public long arrayLength()
			{
				return -1;
			}

			@Override
			public long depth()
			{
				return 1;
			}

			@Override
			public long references()
			{
				return 1;
			}

			@Override
			public long streamBytes()
			{
				return 1;
			}
		};
		BroadcastObjectInputFilter filter = filter(1000);

		assertEquals(Status.REJECTED, filter.checkInput(throwing));
		assertEquals("<filter error>", filter.getRejectedClassName());
	}

	@Test
	public void onlyTheFirstRejectIsRemembered()
	{
		BroadcastObjectInputFilter filter = filter(1000);

		filter.checkInput(StubFilterInfo.of(HashMap.class));
		filter.checkInput(StubFilterInfo.of(Gadget.class));

		assertEquals("java.util.HashMap", filter.getRejectedClassName());
	}

	/**
	 * Documents a production sensitivity found while writing these tests: BufferedDataSet(String[], List) stores the given list as
	 * is, so a producer that passes an immutable/other List implementation puts that class on the wire, and the exact allow list
	 * (only SafeArrayList and ArrayList) drops the whole message on the receiver. SQLEngine passes ArrayList, so this is not hit today.
	 */
	@ParameterizedTest
	@ValueSource(strings = { "List.of", "Arrays.asList", "Collections.singletonList" })
	public void aBufferedDataSetBuiltOnANonArrayListIsRejected(String kind) throws Exception
	{
		Object[] row = new Object[] { Integer.valueOf(1) };
		List<Object[]> rows = switch (kind)
		{
			case "List.of" -> List.<Object[]> of(row);
			case "Arrays.asList" -> Arrays.asList(new Object[][] { row });
			default -> java.util.Collections.singletonList(row);
		};
		byte[] body = serialize(new NotifyData("other", "crm", "orders", new com.servoy.j2db.dataprocessing.BufferedDataSet(new String[] { "id" }, rows), 1, null, null));

		assertRejected(body);
	}

	// B.11
	@Test
	public void garbageBytesFailAtTheStreamHeaderWithoutTheFilter()
	{
		byte[] garbage = "this is no serialized java object".getBytes();

		assertThrows(StreamCorruptedException.class, () -> new ObjectInputStream(new ByteArrayInputStream(garbage)));
		assertThrows(StreamCorruptedException.class, () -> deserialize(garbage));
	}
}
