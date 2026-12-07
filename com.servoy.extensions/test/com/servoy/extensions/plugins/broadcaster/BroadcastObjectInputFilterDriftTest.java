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
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.Serializable;
import java.lang.reflect.Field;
import java.lang.reflect.GenericArrayType;
import java.lang.reflect.Modifier;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.lang.reflect.WildcardType;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Predicate;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;

import com.servoy.extensions.plugins.broadcaster.BroadcastFilterTestSupport.RecordingFilter;
import com.servoy.j2db.dataprocessing.BroadcastFilter;
import com.servoy.j2db.dataprocessing.BufferedDataSet;
import com.servoy.j2db.dataprocessing.DataSetWithIndex;
import com.servoy.j2db.dataprocessing.ValueFactory;

/**
 * SVY-21887, spec 3.7 D: the drift guard of the exact allow list of {@link BroadcastObjectInputFilter}. The round trip
 * tests are the primary proof; this test is the safety net that makes every omission a conscious decision: a Serializable
 * class that could be sent (it is in package com.servoy.j2db.dataprocessing, or reachable through the declared field types
 * of the message classes) must be on the exact allow list or in {@link #NOT_SENT} (with a reason). There is no third state.
 * <p>
 * Algorithm (reflective, no runtime capture): (1) every class of package com.servoy.j2db.dataprocessing (nested classes
 * included, found by scanning the code source of BufferedDataSet, directory or jar); (2) the field type graph from NotifyData,
 * BroadcastMessage, BufferedDataSet, DataSetWithIndex, BroadcastFilter and the Serializable nested classes of ValueFactory
 * (non static, non transient fields, arrays unwrapped, generic type arguments resolved, recursion into com.servoy.* types and
 * the super classes of every reached class, because the stream also contains the super class descriptors); (3) every
 * Serializable, non interface class of both sets must be allowed or documented.
 * <p>
 * The check itself ({@link #findViolations}) is a pure function of its inputs, so the meta tests below prove that it really
 * fails when a class is missing from the allow list, missing from NOT_SENT, or only reachable through a field/array/generic/
 * super class.
 * <p>
 * Limitations: the scan sees every Serializable class of the dataprocessing package plus types reachable by declared field
 * types. It cannot see runtime classes that are placed into Object fields from outside that package (cell values such as
 * Timestamp); that is why BroadcastObjectInputFilterRoundTripTest enumerates all value families and why the escape hatch
 * setting exists. Anonymous classes are not checked. Serializable interfaces are not checked (only their implementors can be
 * on the wire).
 * <p>
 * Cross-check result of spec 2.3 recorded here: BufferedDataSet and DataSetWithIndex are the only ISerializableDataSet
 * implementors (asserted below by the scan), ValueFactory has exactly five Serializable nested classes (asserted below),
 * the only readResolve among the allowed classes is ReplacedObject.readResolve. No class was found that is missing from
 * the allow list of the spec table.
 */
@SuppressWarnings("nls")
public class BroadcastObjectInputFilterDriftTest
{
	private static final String PACKAGE = "com.servoy.j2db.dataprocessing";

	/**
	 * Serializable classes of the dataprocessing package that are deliberately NEVER broadcast: class name to reason. Every
	 * class here is rejected by the filter. New entries need a conscious decision and a reason.
	 */
	static final Map<String, String> NOT_SENT = notSent();

	/**
	 * Wide JDK types that are only reachable through a generic/array declaration and are intentionally not allowed: the
	 * declared type is wide, the runtime class is on the allow list (e.g. rows is declared List, the runtime class is
	 * SafeArrayList/ArrayList).
	 */
	static final Map<String, String> JDK_DECLARED_ONLY = jdkDeclaredOnly();

	private static Map<String, String> notSent()
	{
		Map<String, String> m = new TreeMap<>();
		m.put(PACKAGE + ".Blob", "client side blob wrapper, never part of a data change broadcast");
		m.put(PACKAGE + ".ClientInfo", "client registration info, sent over RMI only");
		m.put(PACKAGE + ".CustomValueList", "UI value list, never broadcast");
		m.put(PACKAGE + ".DBValueList", "UI value list, never broadcast");
		m.put(PACKAGE + ".DataException", "exception type, not a payload of NotifyData");
		m.put(PACKAGE + ".DataproviderTableFilterdefinition", "table filter definition, server/client RMI only");
		m.put(PACKAGE + ".EditedRecords$EditType", "enum of the client side edited records, not broadcast");
		m.put(PACKAGE + ".FindState", "foundset find state, client side only");
		m.put(PACKAGE + ".FoundSet$MethodCallState", "foundset internal enum, not broadcast");
		m.put(PACKAGE + ".FoundSetEvent", "client side event object, not broadcast");
		m.put(PACKAGE + ".FoundSetManager$TriggerExecutionMode", "foundset manager enum, not broadcast");
		m.put(PACKAGE + ".GlobalEditEvent", "client side event object, not broadcast");
		m.put(PACKAGE + ".GlobalMethodValueList", "UI value list, never broadcast");
		m.put(PACKAGE + ".GlobalTransaction$Crud", "client side transaction enum, not broadcast");
		m.put(PACKAGE + ".IDataServer$InsertResult", "result of an insert call on the data server (RMI return value), not broadcast");
		m.put(PACKAGE + ".IndexInfo", "table index metadata, not broadcast");
		m.put(PACKAGE + ".IterableES6Iterator", "scripting iterator, never broadcast");
		m.put(PACKAGE + ".JSDataSet", "scripting data set, SQLEngine builds BufferedDataSet for pks, never a JSDataSet");
		m.put(PACKAGE + ".JSDataSet$DataModel", "scripting data set internals, never broadcast");
		m.put(PACKAGE + ".JSDataSet$FoundsetDataSet", "scripting data set internals, never broadcast");
		m.put(PACKAGE + ".LookupListModel", "UI model, never broadcast");
		m.put(PACKAGE + ".MenuFoundSet", "foundset implementation, never broadcast");
		m.put(PACKAGE + ".MetaDataUtils$TooManyRowsException", "exception type, not a payload");
		m.put(PACKAGE + ".ModificationEvent", "client side event object, not broadcast");
		m.put(PACKAGE + ".PKDataSet", "foundset side wrapper of pks (Serializable via IDataSet, contrary to the spec text); SQLEngine/RowManager broadcast a BufferedDataSet, PKDataSet is only created in PksAndRecordsHolder on the client side");
		m.put(PACKAGE + ".QueryData", "query/statement payload of the data server calls, not broadcast");
		m.put(PACKAGE + ".QueryTableFilterdefinition", "table filter definition, server/client RMI only");
		m.put(PACKAGE + ".RelatedValueList", "UI value list, never broadcast");
		m.put(PACKAGE + ".Row$ROLLBACK_MODE", "client side row enum, not broadcast");
		m.put(PACKAGE + ".RowEvent", "client side event object, not broadcast");
		m.put(PACKAGE + ".SQLStatement", "ISQLStatement family, sent to the data server for execution, the broadcast only carries the resulting pks/columns");
		m.put(PACKAGE + ".SortColumn", "client side sort definition, not broadcast");
		m.put(PACKAGE + ".TableEvent", "client side event object, not broadcast");
		m.put(PACKAGE + ".TableFilter", "table filter, server/client RMI only");
		m.put(PACKAGE + ".ThinIDataSetCopy", "RMI copy of a data set for thin clients, not a databroadcast payload");
		m.put(PACKAGE + ".ViewFoundSet", "foundset implementation, never broadcast");
		return Collections.unmodifiableMap(m);
	}

	private static Map<String, String> jdkDeclaredOnly()
	{
		Map<String, String> m = new TreeMap<>();
		// none today: the wide declared types (List rows, IDataSet pks, Object cells) are interfaces or Object, which the scan skips;
		// a Serializable JDK class reached only through a declaration would have to be listed here with a reason
		return Collections.unmodifiableMap(m);
	}

	private static final BroadcastObjectInputFilter REAL_FILTER = new BroadcastObjectInputFilter(0, null);

	private static final Predicate<String> REAL_ALLOWED = REAL_FILTER::isAllowed;

	// ---------------------------------------------------------------------------------------------
	// step 1: package scan
	// ---------------------------------------------------------------------------------------------

	/** Binary names of all classes (nested included) directly in the package of the anchor class, from its code source (directory or jar). */
	static Set<String> scanPackage(Class< ? > anchor, String packageName) throws IOException, URISyntaxException
	{
		URL location = anchor.getProtectionDomain().getCodeSource().getLocation();
		Path root = Paths.get(location.toURI());
		String prefix = packageName.replace('.', '/');
		Set<String> names = new TreeSet<>();
		if (Files.isDirectory(root))
		{
			Path dir = root.resolve(prefix);
			try (Stream<Path> files = Files.list(dir))
			{
				files.map(f -> f.getFileName().toString()).filter(n -> n.endsWith(".class")).forEach(n -> names.add(packageName + "." + n.substring(0, n.length() - 6)));
			}
		}
		else
		{
			try (JarFile jar = new JarFile(root.toFile()))
			{
				Enumeration<JarEntry> entries = jar.entries();
				while (entries.hasMoreElements())
				{
					String entry = entries.nextElement().getName();
					if (entry.startsWith(prefix + "/") && entry.endsWith(".class") && entry.indexOf('/', prefix.length() + 1) < 0)
					{
						names.add(entry.substring(0, entry.length() - 6).replace('/', '.'));
					}
				}
			}
		}
		names.remove(packageName + ".package-info");
		names.remove(packageName + ".module-info");
		return names;
	}

	private static boolean isAnonymous(String binaryName)
	{
		String simple = binaryName.substring(binaryName.lastIndexOf('.') + 1);
		int dollar = simple.lastIndexOf('$');
		return dollar >= 0 && simple.substring(dollar + 1).chars().allMatch(Character::isDigit);
	}

	/** Loads the scanned names (not initialized); classes that cannot be loaded are reported in unloadable. */
	private static List<Class< ? >> load(Set<String> names, List<String> unloadable)
	{
		List<Class< ? >> classes = new ArrayList<>();
		for (String name : names)
		{
			if (isAnonymous(name)) continue;
			try
			{
				classes.add(Class.forName(name, false, BufferedDataSet.class.getClassLoader()));
			}
			catch (ClassNotFoundException | LinkageError e)
			{
				unloadable.add(name + " (" + e + ")");
			}
		}
		return classes;
	}

	// ---------------------------------------------------------------------------------------------
	// step 2: field type graph
	// ---------------------------------------------------------------------------------------------

	/** Reached class to the path that reached it. */
	static Map<Class< ? >, String> reachable(Collection<Class< ? >> roots, List<String> problems)
	{
		Map<Class< ? >, String> reached = new LinkedHashMap<>();
		for (Class< ? > root : roots)
		{
			visit(root, "root " + root.getSimpleName(), reached, problems);
		}
		return reached;
	}

	private static void visit(Type type, String path, Map<Class< ? >, String> reached, List<String> problems)
	{
		if (type instanceof Class< ? >)
		{
			visitClass((Class< ? >)type, path, reached, problems);
		}
		else if (type instanceof ParameterizedType)
		{
			ParameterizedType pt = (ParameterizedType)type;
			visit(pt.getRawType(), path, reached, problems);
			for (Type arg : pt.getActualTypeArguments())
			{
				visit(arg, path + "<>", reached, problems);
			}
		}
		else if (type instanceof GenericArrayType)
		{
			visit(((GenericArrayType)type).getGenericComponentType(), path + "[]", reached, problems);
		}
		else if (type instanceof WildcardType)
		{
			for (Type bound : ((WildcardType)type).getUpperBounds())
			{
				visit(bound, path, reached, problems);
			}
		}
		// type variables carry no concrete class
	}

	private static void visitClass(Class< ? > c, String path, Map<Class< ? >, String> reached, List<String> problems)
	{
		while (c.isArray())
		{
			c = c.getComponentType();
		}
		if (c.isPrimitive() || c == Object.class || reached.containsKey(c)) return;
		reached.put(c, path);
		// the stream also contains the descriptors of the super classes of a Serializable class
		if (c.getSuperclass() != null)
		{
			visitClass(c.getSuperclass(), path + " (super class of " + c.getName() + ")", reached, problems);
		}
		// only Serializable com.servoy.* classes are inspected for their (serialized) fields: no recursion into the JDK
		if (!c.getName().startsWith("com.servoy.") || !Serializable.class.isAssignableFrom(c)) return;
		try
		{
			for (Field f : c.getDeclaredFields())
			{
				if (Modifier.isStatic(f.getModifiers()) || Modifier.isTransient(f.getModifiers())) continue;
				visit(f.getGenericType(), path + " -> " + c.getSimpleName() + "." + f.getName(), reached, problems);
			}
		}
		catch (LinkageError e)
		{
			problems.add("cannot inspect the fields of " + c.getName() + ": " + e);
		}
	}

	// ---------------------------------------------------------------------------------------------
	// step 3: the check (pure function, also used by the meta tests)
	// ---------------------------------------------------------------------------------------------

	static final String HINT = "add the exact name to the BroadcastObjectInputFilter allowlist (and a round-trip test) or add it to NOT_SENT with a reason";

	/**
	 * @return one line per Serializable, non interface class that is reachable (package scan or declared field types) but is neither accepted by allowed nor documented
	 */
	static List<String> findViolations(Collection<Class< ? >> packageClasses, Collection<Class< ? >> roots, Predicate<String> allowed, Map<String, String> notSent,
		Map<String, String> jdkDeclaredOnly)
	{
		List<String> problems = new ArrayList<>();
		Map<Class< ? >, String> candidates = new LinkedHashMap<>();
		for (Class< ? > c : packageClasses)
		{
			candidates.put(c, "package scan of " + PACKAGE);
		}
		reachable(roots, problems).forEach(candidates::putIfAbsent);
		for (Map.Entry<Class< ? >, String> e : candidates.entrySet())
		{
			Class< ? > c = e.getKey();
			if (c.isInterface() || !Serializable.class.isAssignableFrom(c)) continue;
			String name = c.getName();
			if (allowed.test(name) || notSent.containsKey(name) || jdkDeclaredOnly.containsKey(name)) continue;
			problems.add(name + " [reached: " + e.getValue() + "]");
		}
		return problems;
	}

	static List<Class< ? >> productionRoots()
	{
		List<Class< ? >> roots = new ArrayList<>(Arrays.asList(NotifyData.class, BroadcastMessage.class, BufferedDataSet.class, DataSetWithIndex.class, BroadcastFilter.class));
		for (Class< ? > nested : ValueFactory.class.getDeclaredClasses())
		{
			if (Serializable.class.isAssignableFrom(nested)) roots.add(nested);
		}
		return roots;
	}

	private static List<Class< ? >> scannedPackageClasses() throws Exception
	{
		List<String> unloadable = new ArrayList<>();
		List<Class< ? >> classes = load(scanPackage(BufferedDataSet.class, PACKAGE), unloadable);
		assertTrue(unloadable.isEmpty(), "classes of the scanned package that cannot be loaded (the scan would silently skip them): " + unloadable);
		return classes;
	}

	// ---------------------------------------------------------------------------------------------
	// the drift test itself
	// ---------------------------------------------------------------------------------------------

	@Test
	public void theScanFindsTheKnownClassesSoABrokenScanCannotPassSilently() throws Exception
	{
		Set<String> names = scanPackage(BufferedDataSet.class, PACKAGE);

		assertTrue(names.contains(PACKAGE + ".BufferedDataSet"), "scan result: " + names);
		assertTrue(names.contains(PACKAGE + ".DataSetWithIndex"));
		assertTrue(names.contains(PACKAGE + ".BroadcastFilter$BroadcastFilterOperator"));
		assertTrue(names.contains(PACKAGE + ".ValueFactory$ArrayValue"), "nested classes must be found");
		assertTrue(names.size() > 30, "a sane minimum of classes, found " + names.size());
	}

	@Test
	public void valueFactoryHasExactlyTheFiveSerializableNestedClassesOfTheAllowList()
	{
		Set<String> serializableNested = new TreeSet<>();
		for (Class< ? > nested : ValueFactory.class.getDeclaredClasses())
		{
			if (Serializable.class.isAssignableFrom(nested)) serializableNested.add(nested.getName());
		}

		assertEquals(new TreeSet<>(Arrays.asList(PACKAGE + ".ValueFactory$NullValue", PACKAGE + ".ValueFactory$TableFlushValue", PACKAGE + ".ValueFactory$DbIdentValue",
			PACKAGE + ".ValueFactory$BlobMarkerValue", PACKAGE + ".ValueFactory$ArrayValue")), serializableNested);
	}

	@Test
	public void onlyBufferedDataSetAndDataSetWithIndexAreSerializableDataSetsInThePackage() throws Exception
	{
		Class< ? > iSerializableDataSet = Class.forName(PACKAGE + ".ISerializableDataSet", false, BufferedDataSet.class.getClassLoader());
		Set<String> implementors = scannedPackageClasses().stream().filter(c -> !c.isInterface() && iSerializableDataSet.isAssignableFrom(c)).map(Class::getName)
			.collect(Collectors.toCollection(TreeSet::new));

		assertEquals(new TreeSet<>(Arrays.asList(PACKAGE + ".BufferedDataSet", PACKAGE + ".DataSetWithIndex")), implementors);
	}

	@Test
	public void everySerializableReachableClassIsAllowedOrConsciouslyNotSent() throws Exception
	{
		List<String> violations = findViolations(scannedPackageClasses(), productionRoots(), REAL_ALLOWED, NOT_SENT, JDK_DECLARED_ONLY);

		assertTrue(violations.isEmpty(), "Serializable classes that are reachable but neither allowed nor in NOT_SENT / JDK_DECLARED_ONLY: " + violations + " -> " + HINT);
	}

	@Test
	public void noExclusionIsStaleOrContradictsTheAllowList() throws Exception
	{
		Set<Class< ? >> candidates = new LinkedHashSet<>(scannedPackageClasses());
		List<String> problems = new ArrayList<>();
		candidates.addAll(reachable(productionRoots(), problems).keySet());
		assertTrue(problems.isEmpty(), problems.toString());
		Set<String> candidateNames = candidates.stream().map(Class::getName).collect(Collectors.toSet());

		for (Map.Entry<String, String> e : NOT_SENT.entrySet())
		{
			assertNotNull(Class.forName(e.getKey(), false, BufferedDataSet.class.getClassLoader()), e.getKey());
			assertFalse(REAL_ALLOWED.test(e.getKey()), "NOT_SENT entry is also on the allow list: " + e.getKey());
			assertTrue(candidateNames.contains(e.getKey()), "stale NOT_SENT entry, no longer scanned/reachable: " + e.getKey());
			assertFalse(e.getValue().isBlank(), "NOT_SENT entry without a reason: " + e.getKey());
		}
		for (Map.Entry<String, String> e : JDK_DECLARED_ONLY.entrySet())
		{
			assertFalse(REAL_ALLOWED.test(e.getKey()), "JDK_DECLARED_ONLY entry is also on the allow list: " + e.getKey());
			assertTrue(candidateNames.contains(e.getKey()), "stale JDK_DECLARED_ONLY entry, no longer reachable: " + e.getKey());
			assertFalse(e.getValue().isBlank(), "JDK_DECLARED_ONLY entry without a reason: " + e.getKey());
		}
	}

	@Test
	public void everyAllowListNameResolvesAndEveryServoyEntryIsSerializable() throws Exception
	{
		for (String name : BroadcastObjectInputFilter.BUILT_IN_ALLOWED)
		{
			Class< ? > c = Class.forName(name, false, BufferedDataSet.class.getClassLoader());
			if (name.startsWith("com.servoy."))
			{
				assertTrue(Serializable.class.isAssignableFrom(c), name + " is on the allow list but not Serializable");
			}
		}
	}

	// ---------------------------------------------------------------------------------------------
	// step 5: wire classes
	// ---------------------------------------------------------------------------------------------

	@Test
	public void aColumnTypeReallyIsOnTheWireAsReplacedObject() throws Exception
	{
		byte[] body = BroadcastFilterTestSupport.serialize(com.servoy.j2db.query.ColumnType.getInstance(java.sql.Types.INTEGER, 0, 0));

		RecordingFilter recording = BroadcastFilterTestSupport.readRecording(body, null);

		// the writeReplace form is read as ReplacedObject; the JDK also runs the filter on the object that readResolve returns,
		// which is why ColumnType itself must be allowed as well (row 4 of the table)
		assertEquals(new TreeSet<>(List.of("com.servoy.j2db.query.ColumnType", "com.servoy.j2db.util.serialize.ReplacedObject")),
			recording.wireClasses.stream().filter(n -> n.startsWith("com.servoy")).collect(Collectors.toCollection(TreeSet::new)), "wire classes: " + recording.wireClasses);
	}

	@Test
	public void theWireClassesOfAllRoundTripGraphsAreASubsetOfTheAllowList() throws Exception
	{
		Set<String> wire = new TreeSet<>();
		Set<String> arrayComponents = new TreeSet<>();
		List<Object> graphs = new ArrayList<>(Arrays.asList(BroadcastObjectInputFilterRoundTripTest.everythingOnTheWire()));
		graphs.add(new BroadcastMessage("o", "m", "n", "c"));
		graphs.add(new Timestamp[] { new Timestamp(1L) });
		for (Object graph : graphs)
		{
			RecordingFilter recording = BroadcastFilterTestSupport.readRecording(BroadcastFilterTestSupport.serialize(graph), null);
			wire.addAll(recording.wireClasses);
			arrayComponents.addAll(recording.arrayComponents);
		}
		Set<String> componentsNotDocumented = new TreeSet<>(arrayComponents);
		componentsNotDocumented.removeAll(BroadcastObjectInputFilter.BUILT_IN_ALLOWED);
		// Object[] is the only array whose component is not on the list itself
		assertEquals(Set.of("java.lang.Object"), componentsNotDocumented, "array components: " + arrayComponents);

		Set<String> notDocumented = new TreeSet<>(wire);
		notDocumented.removeAll(BroadcastObjectInputFilter.BUILT_IN_ALLOWED);
		assertTrue(notDocumented.isEmpty(), "classes on the wire that are not in the allow list table: " + notDocumented);
		// java.lang.Object only ever appears as the component of Object[] (never as a stream class of its own), see the array rule
		assertFalse(wire.contains("java.lang.Object"), "java.lang.Object must only occur as an array component");
		// and the documentation is not wider than reality for the core classes: each of these really occurs on the wire
		for (String expected : List.of("com.servoy.extensions.plugins.broadcaster.NotifyData", "com.servoy.extensions.plugins.broadcaster.BroadcastMessage",
			PACKAGE + ".BufferedDataSet", PACKAGE + ".DataSetWithIndex", PACKAGE + ".BroadcastFilter", PACKAGE + ".BroadcastFilter$BroadcastFilterOperator",
			PACKAGE + ".ValueFactory$NullValue", PACKAGE + ".ValueFactory$TableFlushValue", PACKAGE + ".ValueFactory$DbIdentValue", PACKAGE + ".ValueFactory$BlobMarkerValue",
			PACKAGE + ".ValueFactory$ArrayValue", "com.servoy.base.query.BaseColumnType", "com.servoy.j2db.util.SafeArrayList", "com.servoy.j2db.util.UUID",
			"com.servoy.j2db.util.serialize.ReplacedObject", "java.util.ArrayList", "java.lang.Enum", "java.lang.Number", "java.util.Date", "java.sql.Timestamp",
			"java.sql.Date", "java.sql.Time", "java.util.UUID", "java.math.BigDecimal", "java.math.BigInteger", "java.lang.Boolean", "java.lang.Character"))
		{
			assertTrue(wire.contains(expected), expected + " is expected on the wire, wire classes: " + wire);
		}
	}

	// ---------------------------------------------------------------------------------------------
	// meta tests: the check must really fail
	// ---------------------------------------------------------------------------------------------

	@Test
	public void aClassMissingFromTheAllowListIsReportedWithItsFieldPath() throws Exception
	{
		// SafeArrayList is only reachable through BufferedDataSet.rows (declared List<Object[]>... and the constructors), simulate it missing
		Predicate<String> withoutColumnType = n -> REAL_ALLOWED.test(n) && !n.equals("com.servoy.j2db.query.ColumnType");

		List<String> violations = findViolations(scannedPackageClasses(), productionRoots(), withoutColumnType, NOT_SENT, JDK_DECLARED_ONLY);

		assertEquals(1, violations.size(), violations.toString());
		assertTrue(violations.get(0).startsWith("com.servoy.j2db.query.ColumnType ["), violations.get(0));
		assertTrue(violations.get(0).contains("BufferedDataSet.columnTypes"), "the reaching field path must be reported: " + violations.get(0));
	}

	@Test
	public void aMissingNestedMarkerClassIsReported() throws Exception
	{
		Predicate<String> withoutArrayValue = n -> REAL_ALLOWED.test(n) && !n.equals(PACKAGE + ".ValueFactory$ArrayValue");

		List<String> violations = findViolations(scannedPackageClasses(), productionRoots(), withoutArrayValue, NOT_SENT, JDK_DECLARED_ONLY);

		assertEquals(1, violations.size(), violations.toString());
		assertTrue(violations.get(0).startsWith(PACKAGE + ".ValueFactory$ArrayValue ["), violations.get(0));
	}

	@Test
	public void aMissingSuperClassDescriptorIsReported() throws Exception
	{
		Predicate<String> withoutEnum = n -> REAL_ALLOWED.test(n) && !n.equals("java.lang.Enum");
		Predicate<String> withoutBaseColumnType = n -> REAL_ALLOWED.test(n) && !n.equals("com.servoy.base.query.BaseColumnType");

		List<String> enumViolations = findViolations(scannedPackageClasses(), productionRoots(), withoutEnum, NOT_SENT, JDK_DECLARED_ONLY);
		List<String> baseViolations = findViolations(scannedPackageClasses(), productionRoots(), withoutBaseColumnType, NOT_SENT, JDK_DECLARED_ONLY);

		assertEquals(1, enumViolations.size(), enumViolations.toString());
		assertTrue(enumViolations.get(0).contains("super class of"), enumViolations.get(0));
		assertEquals(1, baseViolations.size(), baseViolations.toString());
		assertTrue(baseViolations.get(0).startsWith("com.servoy.base.query.BaseColumnType ["), baseViolations.get(0));
	}

	@Test
	public void aClassMissingFromNotSentIsReported() throws Exception
	{
		assertFalse(NOT_SENT.isEmpty(), "NOT_SENT is expected to document the other Serializable dataprocessing classes");
		String documented = NOT_SENT.keySet().iterator().next();
		Map<String, String> withoutOne = new TreeMap<>(NOT_SENT);
		withoutOne.remove(documented);

		List<String> violations = findViolations(scannedPackageClasses(), productionRoots(), REAL_ALLOWED, withoutOne, JDK_DECLARED_ONLY);

		assertEquals(1, violations.size(), violations.toString());
		assertTrue(violations.get(0).startsWith(documented + " ["), violations.get(0));
		assertTrue(violations.get(0).contains("package scan") || violations.get(0).contains("root"), violations.get(0));
	}

	/** Test-local stand-ins for a future wire class that nobody put on the allow list. */
	static class UnlistedBase implements Serializable
	{
		private static final long serialVersionUID = 1L;
	}

	static class UnlistedViaArray implements Serializable
	{
		private static final long serialVersionUID = 1L;
	}

	static class UnlistedViaGeneric implements Serializable
	{
		private static final long serialVersionUID = 1L;
	}

	static class UnlistedViaSuper extends UnlistedBase
	{
		private static final long serialVersionUID = 1L;
	}

	static class UnlistedViaTransientOnly implements Serializable
	{
		private static final long serialVersionUID = 1L;
	}

	static class Carrier implements Serializable
	{
		private static final long serialVersionUID = 1L;

		UnlistedViaArray[][] array;
		List<UnlistedViaGeneric> generic;
		Map<String, ? extends UnlistedViaSuper> wildcard;
		transient UnlistedViaTransientOnly transientField;
		static UnlistedViaTransientOnly staticField;
	}

	@Test
	public void aNewSerializableTypeInAFieldArrayGenericOrSuperClassIsDetected()
	{
		Predicate<String> allowedPlusCarrier = n -> REAL_ALLOWED.test(n) || n.equals(Carrier.class.getName());

		List<String> violations = findViolations(List.of(), List.of(Carrier.class), allowedPlusCarrier, NOT_SENT, JDK_DECLARED_ONLY);

		Set<String> names = violations.stream().map(v -> v.substring(0, v.indexOf(' '))).collect(Collectors.toCollection(TreeSet::new));
		assertEquals(new TreeSet<>(List.of(UnlistedViaArray.class.getName(), UnlistedViaGeneric.class.getName(), UnlistedViaSuper.class.getName(), UnlistedBase.class.getName())),
			names, violations.toString());
		assertTrue(violations.stream().anyMatch(v -> v.startsWith(UnlistedViaArray.class.getName()) && v.contains("Carrier.array")), violations.toString());
		assertTrue(violations.stream().anyMatch(v -> v.startsWith(UnlistedViaGeneric.class.getName()) && v.contains("Carrier.generic")), violations.toString());
		assertTrue(violations.stream().anyMatch(v -> v.startsWith(UnlistedBase.class.getName()) && v.contains("super class of")), violations.toString());
		assertFalse(names.contains(UnlistedViaTransientOnly.class.getName()), "transient and static fields are not serialized");
	}

	@Test
	public void documentingTheNewTypesInNotSentMakesTheViolationsDisappear()
	{
		Predicate<String> allowedPlusCarrier = n -> REAL_ALLOWED.test(n) || n.equals(Carrier.class.getName());
		Map<String, String> notSent = new TreeMap<>();
		for (Class< ? > c : List.of(UnlistedViaArray.class, UnlistedViaGeneric.class, UnlistedViaSuper.class, UnlistedBase.class))
		{
			notSent.put(c.getName(), "test");
		}

		assertTrue(findViolations(List.of(), List.of(Carrier.class), allowedPlusCarrier, notSent, JDK_DECLARED_ONLY).isEmpty());
	}

	@Test
	public void aSerializableClassOfThePackageScanThatIsNotReachableByFieldsIsStillDetected()
	{
		// a Serializable class that only exists in the package scan (no message class has a field of it)
		List<String> violations = findViolations(List.of(UnlistedBase.class), List.of(), REAL_ALLOWED, NOT_SENT, JDK_DECLARED_ONLY);

		assertEquals(1, violations.size(), violations.toString());
		assertTrue(violations.get(0).contains("package scan"), violations.get(0));
	}
}
