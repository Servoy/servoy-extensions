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

import static com.servoy.extensions.plugins.broadcaster.BroadcastFilterTestSupport.deserialize;
import static com.servoy.extensions.plugins.broadcaster.BroadcastFilterTestSupport.roundTrip;
import static com.servoy.extensions.plugins.broadcaster.BroadcastFilterTestSupport.serialize;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.sql.Time;
import java.sql.Timestamp;
import java.sql.Types;
import java.util.Arrays;
import java.util.Date;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import com.servoy.base.query.BaseColumnType;
import com.servoy.j2db.dataprocessing.BroadcastFilter;
import com.servoy.j2db.dataprocessing.BroadcastFilter.BroadcastFilterOperator;
import com.servoy.j2db.dataprocessing.BufferedDataSet;
import com.servoy.j2db.dataprocessing.BufferedDataSetInternal;
import com.servoy.j2db.dataprocessing.DataSetWithIndex;
import com.servoy.j2db.dataprocessing.IDataSet;
import com.servoy.j2db.dataprocessing.ValueFactory;
import com.servoy.j2db.query.ColumnType;
import com.servoy.j2db.util.UUID;

/**
 * SVY-21887, spec 3.7 A: the primary proof that the exact class allow list does not miss a legitimate class. Every
 * graph here is written by a plain ObjectOutputStream (like the producer) from REAL core objects and read back through
 * a real {@link BroadcastObjectInputFilter}. Nothing is mocked: a class that is missing from the allow list makes
 * readObject fail with an InvalidClassException and so the test.
 * <p>
 * The graphs mirror what core really puts on the wire: SQLEngine.notifDataChangeInternal builds the pk set with
 * {@code new BufferedDataSet(hadMore)} + addRow (see BufferedDataSetInternal.convertPksToRightType), a flush is a
 * BufferedDataSet with a single TableFlushValue row, UPDATE puts the real String[] of changed columns in
 * insertColumnData.
 */
@SuppressWarnings("nls")
public class BroadcastObjectInputFilterRoundTripTest
{
	private static final String ORIGIN = "other-server";

	// ---------------------------------------------------------------------------------------------
	// graph factories (package-private, reused by the drift test)
	// ---------------------------------------------------------------------------------------------

	/** One cell of every value family of spec 3.7 A.2. */
	static Object[] allValueFamilyCells()
	{
		return new Object[] { Integer.valueOf(1), Long.valueOf(2L), Double.valueOf(3.5), Short.valueOf((short)4), Byte.valueOf((byte)5),
			Float.valueOf(6.5f), Boolean.TRUE, Character.valueOf('c'), new BigDecimal("123456789.123456789"), new BigInteger("123456789012345678901234567890"),
			"a string", new byte[] { 1, 2, 3 }, new Date(1_700_000_000_000L), new Timestamp(1_700_000_000_123L), new java.sql.Date(1_700_000_000_000L),
			new Time(1_700_000_000_000L), java.util.UUID.fromString("123e4567-e89b-12d3-a456-426614174000"), UUID.fromString("123e4567-e89b-12d3-a456-426614174001"),
			new float[] { 1.5f, 2.5f }, new int[] { 1, 2 }, new long[] { 3L, 4L }, new double[] { 5.5, 6.5 }, new Integer[] { Integer.valueOf(7), null },
			new String[] { "x", "y" }, new Object[] { "nested", new Object[] { Integer.valueOf(8), "deeper" } }, new String[][] { { "a", "b" }, { "c" } } };
	}

	/** One cell of every ValueFactory marker, ArrayValue with a ColumnType and one with a BaseColumnType. */
	static Object[] markerCells()
	{
		ValueFactory.DbIdentValue dbIdent = ValueFactory.createDbIdentValue();
		dbIdent.setPkValue(Long.valueOf(42L));
		return new Object[] { ValueFactory.createNullValue(Types.VARCHAR), ValueFactory.createBlobMarkerValue(), dbIdent, ValueFactory.createTableFlushValue(),
			ValueFactory.createArrayValue(new Object[] { "a", "b" }, ColumnType.getInstance(Types.ARRAY, 10, 0, Types.VARCHAR)),
			ValueFactory.createArrayValue(new Object[] { Integer.valueOf(1), Integer.valueOf(2) }, new BaseColumnType(Types.ARRAY, 5, 0, Types.INTEGER)) };
	}

	/** Pk data set, built like SQLEngine/convertPksToRightType does. */
	static BufferedDataSet pkDataSet(boolean hadMore, Object[]... rows)
	{
		BufferedDataSet pks = new BufferedDataSet(hadMore);
		for (Object[] row : rows)
		{
			pks.addRow(row);
		}
		return pks;
	}

	static BufferedDataSet typedDataSet()
	{
		BufferedDataSet set = new BufferedDataSet(new String[] { "id", "name", "created" }, new int[] { Types.INTEGER, Types.VARCHAR, Types.TIMESTAMP },
			new com.servoy.j2db.util.SafeArrayList<Object[]>(0));
		set.addRow(new Object[] { Integer.valueOf(1), "one", new Timestamp(1_700_000_000_000L) });
		set.addRow(new Object[] { Integer.valueOf(2), "two", new Timestamp(1_700_000_001_000L) });
		return set;
	}

	static BroadcastFilter[] inFilters()
	{
		return new BroadcastFilter[] { new BroadcastFilter("orders", "customer_id", BroadcastFilterOperator.IN,
			new Object[] { Integer.valueOf(1), Long.valueOf(2L), "three", new Timestamp(1_700_000_000_000L), new BigDecimal("4.5"),
				java.util.UUID.fromString("123e4567-e89b-12d3-a456-426614174000"), Boolean.TRUE }),
			new BroadcastFilter("orders", "region", BroadcastFilterOperator.IN, new Object[] { "EU", "US" }) };
	}

	/** A NotifyData that contains every wire class, used by the recording test of the drift test. */
	static NotifyData[] everythingOnTheWire()
	{
		return new NotifyData[] { new NotifyData(ORIGIN, "crm", "orders", pkDataSet(true, new Object[] { Integer.valueOf(1) }), 1, allValueFamilyCells(), inFilters()),
			new NotifyData(ORIGIN, "crm", "orders", pkDataSet(false, markerCells()), 2, markerCells(), null),
			new NotifyData(ORIGIN, "crm", "orders", typedDataSet(), 3, new String[] { "name" }, null),
			new NotifyData(ORIGIN, "crm", "orders", new DataSetWithIndex(typedDataSet(), 1), 3, null, null),
			new NotifyData(ORIGIN, "db:/crm/orders", inFilters()) };
	}

	// ---------------------------------------------------------------------------------------------
	// comparison helpers
	// ---------------------------------------------------------------------------------------------

	private static void assertDeepEquals(Object expected, Object actual)
	{
		assertTrue(Arrays.deepEquals(new Object[] { expected }, new Object[] { actual }),
			"expected " + Arrays.deepToString(new Object[] { expected }) + " but was " + Arrays.deepToString(new Object[] { actual }));
	}

	private static void assertDataSetEquals(IDataSet expected, IDataSet actual)
	{
		if (expected == null)
		{
			assertNull(actual);
			return;
		}
		assertNotNull(actual);
		assertEquals(expected.getClass(), actual.getClass());
		assertEquals(expected.getRowCount(), actual.getRowCount());
		assertEquals(expected.hadMoreRows(), actual.hadMoreRows());
		assertArrayEquals(expected.getColumnNames(), actual.getColumnNames());
		assertArrayEquals(BufferedDataSetInternal.getColumnTypeInfo(expected), BufferedDataSetInternal.getColumnTypeInfo(actual));
		for (int r = 0; r < expected.getRowCount(); r++)
		{
			assertCellsEqual(expected.getRow(r), actual.getRow(r));
		}
		if (expected instanceof DataSetWithIndex)
		{
			assertEquals(((DataSetWithIndex)expected).getRowIndex(), ((DataSetWithIndex)actual).getRowIndex());
		}
	}

	/** Cells: value equality, and for the ValueFactory markers (no usable equals) class and content. */
	private static void assertCellsEqual(Object[] expected, Object[] actual)
	{
		if (expected == null)
		{
			assertNull(actual);
			return;
		}
		assertEquals(expected.length, actual.length);
		for (int i = 0; i < expected.length; i++)
		{
			Object e = expected[i];
			Object a = actual[i];
			if (e == null || a == null)
			{
				assertSame(e, a, "cell " + i);
			}
			else if (e instanceof ValueFactory.NullValue)
			{
				assertEquals(ValueFactory.NullValue.class, a.getClass(), "cell " + i);
				assertEquals(((ValueFactory.NullValue)e).getType(), ((ValueFactory.NullValue)a).getType());
			}
			else if (e instanceof ValueFactory.TableFlushValue)
			{
				assertEquals(ValueFactory.TableFlushValue.class, a.getClass(), "cell " + i);
			}
			else if (e instanceof ValueFactory.BlobMarkerValue)
			{
				assertEquals(ValueFactory.BlobMarkerValue.class, a.getClass(), "cell " + i);
			}
			else if (e instanceof ValueFactory.DbIdentValue)
			{
				assertEquals(ValueFactory.DbIdentValue.class, a.getClass(), "cell " + i);
				assertEquals(((ValueFactory.DbIdentValue)e).getPkValue(), ((ValueFactory.DbIdentValue)a).getPkValue());
			}
			else if (e instanceof ValueFactory.ArrayValue)
			{
				assertEquals(ValueFactory.ArrayValue.class, a.getClass(), "cell " + i);
				assertDeepEquals(((ValueFactory.ArrayValue)e).getElements(), ((ValueFactory.ArrayValue)a).getElements());
				assertEquals(((ValueFactory.ArrayValue)e).getColumnType(), ((ValueFactory.ArrayValue)a).getColumnType());
				assertEquals(((ValueFactory.ArrayValue)e).getColumnType().getClass(), ((ValueFactory.ArrayValue)a).getColumnType().getClass());
			}
			else
			{
				assertEquals(e.getClass(), a.getClass(), "cell " + i);
				assertDeepEquals(e, a);
			}
		}
	}

	private static void assertFilterEquals(BroadcastFilter[] expected, BroadcastFilter[] actual)
	{
		if (expected == null)
		{
			assertNull(actual);
			return;
		}
		assertEquals(expected.length, actual.length);
		for (int i = 0; i < expected.length; i++)
		{
			assertEquals(expected[i].getTableName(), actual[i].getTableName());
			assertEquals(expected[i].getColumnName(), actual[i].getColumnName());
			assertSame(expected[i].getFilterType(), actual[i].getFilterType());
			assertDeepEquals(expected[i].getFilterValue(), actual[i].getFilterValue());
		}
	}

	private static NotifyData roundTripNotify(NotifyData expected) throws Exception
	{
		Object read = roundTrip(expected);
		NotifyData actual = assertInstanceOf(NotifyData.class, read);
		assertEquals(expected.originServerUUID, actual.originServerUUID);
		assertEquals(expected.server_name, actual.server_name);
		assertEquals(expected.table_name, actual.table_name);
		assertEquals(expected.dataSource, actual.dataSource);
		assertEquals(expected.action, actual.action);
		assertDataSetEquals(expected.pks, actual.pks);
		if (expected.insertColumnData == null)
		{
			assertNull(actual.insertColumnData);
		}
		else
		{
			assertEquals(expected.insertColumnData.getClass(), actual.insertColumnData.getClass());
			assertCellsEqual(expected.insertColumnData, actual.insertColumnData);
		}
		assertFilterEquals(expected.broadcastFilters, actual.broadcastFilters);
		return actual;
	}

	// ---------------------------------------------------------------------------------------------
	// A.1 - A.11
	// ---------------------------------------------------------------------------------------------

	@Test
	public void updateNotifyWithAStringArrayOfChangedColumns() throws Exception
	{
		// UPDATE broadcasts put stat.getChangedColumns(), a REAL String[] (runtime class [Ljava.lang.String;), in
		// insertColumnData. A filter that only allows Object[] would reject every UPDATE: this is the most likely miss.
		String[] changedColumns = new String[] { "name", "price" };
		assertEquals(String[].class, changedColumns.getClass());
		NotifyData read = roundTripNotify(new NotifyData(ORIGIN, "crm", "orders", pkDataSet(false, new Object[] { Integer.valueOf(7) }), 1, changedColumns, null));

		assertEquals(String[].class, read.insertColumnData.getClass());
		assertArrayEquals(changedColumns, read.insertColumnData);
	}

	@Test
	public void insertNotifyWithEveryValueFamilyAsCell() throws Exception
	{
		Object[] cells = allValueFamilyCells();

		NotifyData read = roundTripNotify(new NotifyData(ORIGIN, "crm", "orders", pkDataSet(false, new Object[] { Integer.valueOf(1) }), 2, cells, null));

		assertEquals(cells.length, read.insertColumnData.length);
		assertEquals(Timestamp.class, read.insertColumnData[13].getClass());
		assertEquals(UUID.class, read.insertColumnData[17].getClass());
		assertEquals(float[].class, read.insertColumnData[18].getClass());
		assertEquals(String[][].class, read.insertColumnData[25].getClass());
	}

	@Test
	public void everyValueFamilyAlsoInsideTheRowsOfThePkDataSet() throws Exception
	{
		// cells of a data set row go through the same Object[] / SafeArrayList path as the insert column data
		roundTripNotify(new NotifyData(ORIGIN, "crm", "orders", pkDataSet(false, allValueFamilyCells()), 1, null, null));
	}

	@Test
	public void valueFactoryMarkersAsInsertColumnData() throws Exception
	{
		NotifyData read = roundTripNotify(new NotifyData(ORIGIN, "crm", "orders", pkDataSet(false, new Object[] { Integer.valueOf(1) }), 2, markerCells(), null));

		assertInstanceOf(ValueFactory.NullValue.class, read.insertColumnData[0]);
		assertInstanceOf(ValueFactory.BlobMarkerValue.class, read.insertColumnData[1]);
		assertInstanceOf(ValueFactory.DbIdentValue.class, read.insertColumnData[2]);
		assertInstanceOf(ValueFactory.TableFlushValue.class, read.insertColumnData[3]);
		assertInstanceOf(ColumnType.class, ((ValueFactory.ArrayValue)read.insertColumnData[4]).getColumnType());
		// a plain BaseColumnType (no writeReplace) is on the wire as com.servoy.base.query.BaseColumnType itself
		assertEquals(BaseColumnType.class, ((ValueFactory.ArrayValue)read.insertColumnData[5]).getColumnType().getClass());
	}

	@Test
	public void valueFactoryMarkersAsPkDataSetCells() throws Exception
	{
		roundTripNotify(new NotifyData(ORIGIN, "crm", "orders", pkDataSet(false, markerCells()), 1, null, null));
	}

	@Test
	public void singleAndCompositePkRowsWithHadMore() throws Exception
	{
		BufferedDataSet pks = pkDataSet(true, new Object[] { Integer.valueOf(1) }, new Object[] { Long.valueOf(2L), "composite" },
			new Object[] { UUID.randomUUID(), new Timestamp(1_700_000_000_000L), new BigDecimal("1.50") });

		NotifyData read = roundTripNotify(new NotifyData(ORIGIN, "crm", "orders", pks, 3, null, null));

		assertTrue(read.pks.hadMoreRows());
		assertEquals(3, read.pks.getRowCount());
		assertInstanceOf(BufferedDataSet.class, read.pks);
	}

	@Test
	public void aLargePkDataSetIsNotRejectedByTheSizeLimits() throws Exception
	{
		BufferedDataSet pks = new BufferedDataSet();
		for (int i = 0; i < 10_000; i++)
		{
			pks.addRow(new Object[] { Integer.valueOf(i), "pk" + i });
		}
		NotifyData expected = new NotifyData(ORIGIN, "crm", "orders", pks, 3, null, null);

		NotifyData read = roundTripNotify(expected);

		assertEquals(10_000, read.pks.getRowCount());
		assertArrayEquals(new Object[] { Integer.valueOf(9_999), "pk9999" }, read.pks.getRow(9_999));
	}

	@Test
	public void bufferedDataSetWithColumnNamesAndColumnTypesGoesThroughReplacedObject() throws Exception
	{
		BufferedDataSet expected = typedDataSet();
		// precondition: the column types really are ColumnType instances (go on the wire as ReplacedObject)
		assertEquals(3, BufferedDataSetInternal.getColumnTypeInfo(expected).length);
		byte[] body = serialize(new NotifyData(ORIGIN, "crm", "orders", expected, 1, null, null));
		BroadcastFilterTestSupport.RecordingFilter recording = BroadcastFilterTestSupport.readRecording(body, null);
		assertTrue(recording.wireClasses.contains("com.servoy.j2db.util.serialize.ReplacedObject"), "wire classes: " + recording.wireClasses);

		NotifyData read = roundTripNotify(new NotifyData(ORIGIN, "crm", "orders", expected, 1, null, null));

		ColumnType[] types = BufferedDataSetInternal.getColumnTypeInfo(read.pks);
		ColumnType[] originalTypes = BufferedDataSetInternal.getColumnTypeInfo(expected);
		assertArrayEquals(originalTypes, types);
		assertEquals(Types.INTEGER, types[0].getSqlType());
		assertEquals(Types.VARCHAR, types[1].getSqlType());
		assertEquals(Types.TIMESTAMP, types[2].getSqlType());
		assertArrayEquals(new String[] { "id", "name", "created" }, read.pks.getColumnNames());
	}

	@Test
	public void dataSetWithIndexWrappingABufferedDataSet() throws Exception
	{
		NotifyData read = roundTripNotify(new NotifyData(ORIGIN, "crm", "orders", new DataSetWithIndex(typedDataSet(), 1), 3, null, null));

		assertInstanceOf(DataSetWithIndex.class, read.pks);
		assertEquals(1, ((DataSetWithIndex)read.pks).getRowIndex());
		assertEquals(2, read.pks.getRowCount());
	}

	@Test
	public void broadcastFilterArrayWithInOperatorAndMixedFilterValues() throws Exception
	{
		NotifyData read = roundTripNotify(new NotifyData(ORIGIN, "crm", "orders", pkDataSet(false, new Object[] { Integer.valueOf(1) }), 1, null, inFilters()));

		assertEquals(2, read.broadcastFilters.length);
		assertSame(BroadcastFilterOperator.IN, read.broadcastFilters[0].getFilterType());
		assertEquals(7, read.broadcastFilters[0].getFilterValue().length);
	}

	@Test
	public void flushNotifyWithDataSourceAndFilters() throws Exception
	{
		NotifyData read = roundTripNotify(new NotifyData(ORIGIN, "db:/crm/orders", inFilters()));

		assertEquals("db:/crm/orders", read.dataSource);
		assertNull(read.pks);
	}

	@Test
	public void tableFlushDataSetAsPks() throws Exception
	{
		// SQLEngine.notifDataChangeInternal: a null pk set becomes a data set with a single TableFlushValue row
		BufferedDataSet pks = new BufferedDataSet();
		pks.addRow(new Object[] { ValueFactory.createTableFlushValue() });

		NotifyData read = roundTripNotify(new NotifyData(ORIGIN, "crm", "orders", pks, 0, null, inFilters()));

		assertInstanceOf(ValueFactory.TableFlushValue.class, read.pks.getRow(0)[0]);
	}

	@Test
	public void broadcastMessageWithFourStrings() throws Exception
	{
		BroadcastMessage read = assertInstanceOf(BroadcastMessage.class,
			roundTrip(new BroadcastMessage(ORIGIN, "hello world", "ann", "chat")));

		assertEquals(ORIGIN, read.originServerUUID);
		assertEquals("hello world", read.getMessage());
		assertEquals("ann", read.getName());
		assertEquals("chat", read.getChannelName());
	}

	@Test
	public void notifyDataWithEveryFieldNull() throws Exception
	{
		NotifyData read = roundTripNotify(new NotifyData(null, null, null, null, 0, null, null));

		assertNull(read.pks);
		assertNull(read.insertColumnData);
		assertNull(read.broadcastFilters);
	}

	@Test
	public void notifyDataWithEmptyArraysAndEmptyDataSet() throws Exception
	{
		NotifyData read = roundTripNotify(new NotifyData("", "", "", new BufferedDataSet(), 0, new Object[0], new BroadcastFilter[0]));

		assertEquals(0, read.pks.getRowCount());
		assertEquals(0, read.insertColumnData.length);
		assertEquals(0, read.broadcastFilters.length);
	}

	static Stream<Arguments> rootArrays()
	{
		return Stream.of(Arguments.of("float[]", new float[] { 1f, 2f }), Arguments.of("byte[]", new byte[] { 1, 2, 3 }),
			Arguments.of("Timestamp[]", new Timestamp[] { new Timestamp(1_700_000_000_000L), null }),
			Arguments.of("ColumnType[]", new ColumnType[] { ColumnType.getInstance(Types.INTEGER, 0, 0), ColumnType.getInstance(Types.VARCHAR, 50, 0) }),
			Arguments.of("BroadcastFilter[]", null),
			Arguments.of("String[][][]", new String[][][] { { { "a" }, { "b", "c" } }, { { "d" } } }),
			Arguments.of("long[][]", new long[][] { { 1L }, { 2L, 3L } }),
			Arguments.of("Object[]", new Object[] { "a", Integer.valueOf(1), new Object[] { Boolean.TRUE } }),
			Arguments.of("UUID[]", new UUID[] { UUID.randomUUID() }),
			Arguments.of("BigDecimal[]", new BigDecimal[] { BigDecimal.TEN }));
	}

	@ParameterizedTest(name = "{0}")
	@MethodSource("rootArrays")
	public void bareArraysAsRootObjectUnwrapAllDimensions(String name, Object array) throws Exception
	{
		Object expected = array != null ? array : inFilters();
		Object read = deserialize(serialize(expected));

		assertEquals(expected.getClass(), read.getClass());
		if (expected instanceof BroadcastFilter[])
		{
			assertFilterEquals((BroadcastFilter[])expected, (BroadcastFilter[])read);
		}
		else
		{
			assertDeepEquals(expected, read);
		}
	}
}
