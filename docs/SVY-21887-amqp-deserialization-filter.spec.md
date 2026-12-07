# Spec: SVY-21887 — AMQP databroadcaster: allow-list ObjectInputFilter for incoming messages

## 1. Goal

`DataNotifyBroadCaster.declareAndConsume` deserializes every AMQP delivery with an unfiltered `ObjectInputStream`. Anyone who can publish to the fanout exchange can make every server in the cluster instantiate any `Serializable` class on its classpath (gadget chain = remote code execution). Add an `ObjectInputFilter` that only lets the classes through that a legitimate databroadcast can contain, drops everything else (logged, never thrown out of the consumer), and bounds depth/array/byte sizes.

**Design decision (human, spec gate): the allowlist is a hard, exact class list. There are NO wildcards anywhere** (no package prefix, no `pkg.*`, no `pkg.**`, no bare `*`), neither in the built-in list nor in the extra-allowed setting. The risk this creates is that a legitimate class that is missed makes `readObject()` fail, the broadcast is dropped, and remote caches go stale, which silently breaks the plugin cluster-wide. That risk is contained by tests and logging instead of by prefix tolerance:

- every class is allowed by its exact binary name (`Class.getName()`); the built-in list is verified against the real core classes (see 2.2, 3.1);
- allow arrays by their innermost component, never by listing array classes;
- limits are generous (they stop bombs, they do not police legitimate size);
- the round-trip tests (3.7 A) are the primary proof that no legitimate class is missed; the drift test (3.7 D) scans ALL Serializable classes of package `com.servoy.j2db.dataprocessing` plus the field-type graph and fails with a list when a Serializable class is reachable but neither allowed nor consciously excluded as "not sent";
- every reject is logged loudly at `Debug.error` (class name + body length) so a missed class is found immediately in the field;
- an escape-hatch setting can ADD exact class names without a new release;
- no log-only mode, no setting disables the filter.

## 2. Background

Facts below come from `docs/SVY-21887-triage.md` (authoritative, read it for the full inventory) and were re-checked against the core checkouts (`servoy-client/servoy_shared`, `servoy_base`) for this spec.

### 2.1 Current code

- Consumer: `com.servoy.extensions/src/com/servoy/extensions/plugins/broadcaster/DataNotifyBroadCaster.java`, `declareAndConsume(Channel, IDataNotifyService)` (~line 352). Inside `handleDelivery` (line 361): `try (ObjectInputStream ois = new ObjectInputStream(new ByteArrayInputStream(body)))`, `ois.readObject()` (line 367), then `instanceof NotifyData` / `BroadcastMessage` branches, and `catch (Exception e) { Debug.error(e); }` (line 403). Both the initial setup and the SVY-21803 channel rebuild go through `declareAndConsume`, so one installation point covers both. Autoack is on, a dropped message is not redelivered.
- Producer: plain `ObjectOutputStream` in `DataNotifyListener.serialize` and `registerMessageBroadcastConsumer`. What the producer writes is exactly what the consumer must accept.
- Settings pattern: `app.getSettings().getProperty("amqpbroadcaster.*")`; each documented in `getRequiredPropertyNames()` (~line 602). The property reader of `maxmessagesize` (`getEffectiveMaxMessageSize`, ~line 529) is the pattern to follow.
- Java 21: `java.io.ObjectInputFilter` (JEP 290) is available, no new dependency.

### 2.2 Wire classes (summary of the triage inventory)

Roots: `NotifyData` (final, fields: 4 `String`, `IDataSet pks`, `int`, `Object[] insertColumnData`, `BroadcastFilter[] broadcastFilters`) and `BroadcastMessage` (4 `String`s). Everything else is reachable from `pks`, `insertColumnData` and `broadcastFilters`:

- `pks`: `BufferedDataSet` (fields `List<Object[]> rows` = `SafeArrayList` wrapping `java.util.ArrayList`, `boolean`, `String[] columnNames`, `ColumnType[] columnTypes`), `DataSetWithIndex`. `PKDataSet` is not Serializable.
- `ColumnType` has `writeReplace()` and goes on the wire as `ReplacedObject` (fields `short t`, `Object o`, `String d`); `ReplacedObject.readResolve()` rebuilds the real object.
- Cell values: `Integer, Long, Double, BigDecimal, String, byte[], java.sql.Timestamp/Date/Time, com.servoy.j2db.util.UUID, java.util.UUID`, `float[]` (vector), JDBC array contents (`Object[]`, `String[]`, boxed arrays, primitive arrays), and the `ValueFactory` markers `NullValue`, `TableFlushValue`, `DbIdentValue`, `BlobMarkerValue`, `ArrayValue` (+ `BaseColumnType`).
- UPDATE broadcasts put `stat.getChangedColumns()` (a real `String[]`) in `insertColumnData`: a filter that only allows `Object[]` would reject every UPDATE. This is the most likely miss and has an explicit test.
- `BroadcastFilter` (fields `String`, `String`, `BroadcastFilterOperator` enum, `Object[] filterValue`).

Confirmed in core (source under `D:\git\servoy_2026.03`, `servoy-client/servoy_shared` and `servoy_base`) when revising this spec for the exact-list decision:

- `ValueFactory` (`com.servoy.j2db.dataprocessing`) has exactly five Serializable nested classes, binary names `ValueFactory$NullValue` (field `int type`), `ValueFactory$TableFlushValue` (no fields), `ValueFactory$DbIdentValue` (final; `Object value`, `transient Row row`), `ValueFactory$BlobMarkerValue` (`transient SoftReference cachedData`), `ValueFactory$ArrayValue` (final; `Object[] elements`, `BaseColumnType columnType`). No anonymous, inner or further nested Serializable classes exist in `ValueFactory`; no class extends any of them anywhere in the checkouts.
- `BufferedDataSet` implements `ISerializableDataSet`; serialized fields exactly `List<Object[]> rows`, `boolean hadMore`, `String[] columnNames`, `ColumnType[] columnTypes`. Its only nested class is `private static class ArrayComparator implements Comparator` which is NOT Serializable and not a field, so it is not on the wire. No anonymous classes.
- `DataSetWithIndex` implements `ISerializableDataSet`; fields `int rowIndex`, `final IDataSet dataset` (in practice a `BufferedDataSet`). `PKDataSet` is not Serializable (its fields are transient or an `IDataSet` delegate; it is not an `ISerializableDataSet`).
- Human-confirmed and re-checked by a search of the whole checkout: `BufferedDataSet` and `DataSetWithIndex` are the ONLY `ISerializableDataSet` implementors, and they are in `com.servoy.j2db.dataprocessing`. No implementor exists in `server/j2db_server` or elsewhere. (Closed, see 7.)
- `BroadcastFilter` (fields `String tableName`, `BroadcastFilterOperator filterType`, `String columnName`, `Object[] filterValue`) and its nested enum `BroadcastFilter$BroadcastFilterOperator`; no other nested types.
- `SafeArrayList` (`com.servoy.j2db.util`) fields `int initialCapacity`, `final ArrayList<E> list` (so `java.util.ArrayList` appears in the stream). `ColumnType extends BaseColumnType` (`com.servoy.base.query`, fields four `int`), `ColumnType.writeReplace()` returns `new ReplacedObject(domain, getClass(), new int[]{...})`; `ReplacedObject` fields `short t`, `Object o`, `String d`.
- Other Serializable classes that exist in `com.servoy.j2db.dataprocessing` and are NOT sent in a databroadcast (not in the allowlist, must be in the drift test's documented "not sent" set, see 3.7 D): `ThinIDataSetCopy`, `FindState`, `JSDataSet`, `ClientInfo`, `Blob`, `IDataServer$InsertResult`, `IndexInfo`, plus every `ISQLStatement`/`SQLStatement`-family class that is Serializable via `ISQLStatement`. The implementer must re-derive this list by the scan; the names here are the ones found by a quick source grep and are not exhaustive.
- The only `readResolve` among the allowlisted classes is `ReplacedObject.readResolve()`; no custom `readObject` found in the checked classes.

### 2.3 Cross-check obligation (mandatory step for the implementer)

The inventory was built by reading code, not by capturing live traffic. Before finishing, the implementer MUST re-verify it against the actual core classes (`servoy_shared`, `servoy_base`, `server/j2db_server`; read-only from here, workspace project references in Eclipse) and record the result in the test class Javadoc or the PR description:

1. Re-list EVERY Serializable class in package `com.servoy.j2db.dataprocessing` (code scan, nested classes included) and every Serializable field type reachable from `NotifyData`, `BufferedDataSet`, `DataSetWithIndex`, `BroadcastFilter`, `ValueFactory.*`. Because there is no prefix tolerance, each such class must be either in the exact list of 3.1 or in the explicit "not sent" exclusion set of the drift test with a one-line reason; there is no third state. The automated drift test (3.7 D) enforces this; the manual check additionally re-confirms that `BufferedDataSet` and `DataSetWithIndex` remain the only `ISerializableDataSet` implementors (human confirmed none elsewhere, including `server/j2db_server`).
2. Re-check `SQLEngine` (`notifDataChangeInternal`, `DistributeDataChange`), `RowManager` (`changedColumns`), `ResultSetIterator`, `Column.getAsRightType`, `TableFilter` for value types not in the table of 3.1. Any additional class found is added to the allowlist and gets a round-trip test.
3. Check every class in the allowlist for a `readObject`/`readResolve`/`readObjectNoData`; note the ones found (today only `ReplacedObject.readResolve`) in the filter class Javadoc as accepted risk.

## 3. Design

### 3.1 Allowlist (the single source of truth)

All names are binary class names as returned by `Class.getName()`.

| # | Entry | Match kind | Why it is needed |
|---|-------|-----------|------------------|
| 1 | `com.servoy.extensions.plugins.broadcaster.NotifyData` | exact | root message |
| 2 | `com.servoy.extensions.plugins.broadcaster.BroadcastMessage` | exact | root message (application messages) |
| 3a | `com.servoy.j2db.dataprocessing.BufferedDataSet` | exact | `NotifyData.pks` (the only `ISerializableDataSet` implementor actually sent) |
| 3b | `com.servoy.j2db.dataprocessing.DataSetWithIndex` | exact | `ISerializableDataSet` implementor, delegates to a `BufferedDataSet` |
| 3c | `com.servoy.j2db.dataprocessing.BroadcastFilter` | exact | `NotifyData.broadcastFilters` element |
| 3d | `com.servoy.j2db.dataprocessing.BroadcastFilter$BroadcastFilterOperator` | exact | enum field `filterType` |
| 3e | `com.servoy.j2db.dataprocessing.ValueFactory$NullValue` | exact | null cells |
| 3f | `com.servoy.j2db.dataprocessing.ValueFactory$TableFlushValue` | exact | flush marker |
| 3g | `com.servoy.j2db.dataprocessing.ValueFactory$DbIdentValue` | exact | identity placeholder cell (its `Object value` field holds ordinary cell types) |
| 3h | `com.servoy.j2db.dataprocessing.ValueFactory$BlobMarkerValue` | exact | blob marker cell |
| 3i | `com.servoy.j2db.dataprocessing.ValueFactory$ArrayValue` | exact | array parameter cell (`Object[] elements`, `BaseColumnType columnType`) |
| 4 | `com.servoy.j2db.query.ColumnType` | exact | `BufferedDataSet.columnTypes`, `ArrayValue` |
| 5 | `com.servoy.base.query.BaseColumnType` | exact | `ArrayValue.columnType`, super type of `ColumnType` |
| 6 | `com.servoy.j2db.util.SafeArrayList` | exact | `BufferedDataSet.rows` |
| 7 | `com.servoy.j2db.util.UUID` | exact | UUID cell values |
| 8 | `com.servoy.j2db.util.serialize.ReplacedObject` | exact | wire form of `ColumnType` (writeReplace) |
| 9 | `java.lang.String` | exact | strings, column names |
| 10 | `java.lang.Number`, `Integer`, `Long`, `Short`, `Byte`, `Double`, `Float` (all `java.lang`) | exact | numeric cells; `Number` is the Serializable super class descriptor |
| 11 | `java.lang.Boolean`, `java.lang.Character` | exact | cells |
| 12 | `java.lang.Enum` | exact | super class descriptor of `BroadcastFilterOperator` |
| 13 | `java.math.BigDecimal`, `java.math.BigInteger` | exact | numeric cells |
| 14 | `java.util.Date`, `java.sql.Timestamp`, `java.sql.Date`, `java.sql.Time` | exact | date cells (`Timestamp` extends `java.util.Date`, so both descriptors are read) |
| 15 | `java.util.UUID` | exact | PostgreSQL UUID array elements |
| 16 | `java.util.ArrayList` | exact | inside `SafeArrayList` |
| 17 | arrays | by innermost component, see 3.2 | `String[]`, `Object[]`, `byte[]`, `float[]`, `BroadcastFilter[]`, `ColumnType[]`, `Timestamp[]`, multi-dimensional arrays ... |
| 18 | extra entries from the setting (3.5) | exact class names only | escape hatch |

The list is exact: every entry is compared with `String.equals` against `Class.getName()`. There is no prefix, package or wildcard matching in the built-in list or in the setting.

Deliberately NOT allowed (stay rejected): `java.util.HashMap/LinkedHashMap/HashSet/List` implementations other than `ArrayList`, `java.util.Arrays$ArrayList`, `java.time.*`, `java.lang.Object` as a stream class (it never appears as a descriptor), `java.net.*`, `java.lang.reflect.*`, `javax.*`, `org.*`, every `com.servoy.*` class that is not listed by exact name in rows 3a-8 (this explicitly includes the other Serializable classes of `com.servoy.j2db.dataprocessing` such as `ThinIDataSetCopy`, `FindState`, `JSDataSet`, `ClientInfo`, `Blob`, `IndexInfo`, `IDataServer$InsertResult`, any `ISQLStatement` implementation, and any future class added to that package until it is added here), and every third-party class. A new core value type therefore needs an explicit allowlist entry (or the extra-allowed setting as a stop-gap); the drift test (3.7 D) is what makes that visible at build time.

### 3.2 Filter algorithm

New package-private final class `BroadcastObjectInputFilter implements java.io.ObjectInputFilter` in `com.servoy.extensions.plugins.broadcaster` (`src/`). It is immutable and stateless after construction, constructed per delivery (cheap) or once per `DataNotifyBroadCaster` with the body length passed in per delivery; either way limits are derived from the body length of the delivery being read (see 3.3). The class has no dependency on RabbitMQ or Servoy runtime types (only class names as strings plus `Class` objects given by the JDK), so it is testable without a broker.

```
checkInput(FilterInfo info):
  // 1. limits first. The JDK calls the filter with serialClass()==null for back references,
  //    so limits must be checked before the class check, and a null class is ALLOWED after the limits.
  if info.depth()       > maxDepth    -> REJECTED
  if info.references()  > maxRefs     -> REJECTED
  if info.streamBytes() > maxBytes    -> REJECTED
  if info.arrayLength() >= 0 && info.arrayLength() > maxArray -> REJECTED
  // 2. class check
  Class<?> c = info.serialClass()
  if c == null -> ALLOWED                     // back reference / no class involved, limits already passed
  // 3. unwrap arrays through ALL dimensions
  while c.isArray(): c = c.getComponentType()
  if c.isPrimitive() -> ALLOWED               // byte[], int[], float[], long[][] ...
  // 4. class name check on the innermost component
  if isAllowed(c.getName()) -> ALLOWED
  else record the rejected name (see 3.4) and return REJECTED
```

Rules:

- The result is only ever `ALLOWED` or `REJECTED`, never `UNDECIDED` (never fall through to the JVM-wide `jdk.serialFilter`).
- `isAllowed(name)`: exact-name `Set<String>` lookup in the built-in set, then the exact-name set of extra entries of 3.5. No prefix or wildcard logic exists. Names are compared as given by `Class.getName()` (no regex, no case folding, no trimming of class-controlled input).
- The array rule is the one most likely to be written wrong: unwrap `getComponentType()` repeatedly (a `String[][]` or `ColumnType[]` must resolve to `String` / `ColumnType`), then judge the innermost type. An array of a rejected class (e.g. `HashMap[]`) is rejected because its innermost class is rejected.
- Rejected class name for logging: the innermost-unwrapped name for arrays plus the array marker is fine (e.g. `java.util.HashMap[]`); it is a class name taken from the stream, so it is logged as data, not interpreted.
- The filter's `checkInput` must never throw; any unexpected internal error returns `REJECTED` (fail closed) and is logged.

### 3.3 Limits

All derived from the delivery's `body.length` (already bounded by the broker `max_message_size`, SVY-21803), so they never reject legitimate size, only bombs. Constants named, package-private, in the filter class:

| Limit | Value | Rationale |
|-------|-------|-----------|
| `MAX_DEPTH` | 50 | real graph is ~6-8 deep (`NotifyData > BufferedDataSet > SafeArrayList > ArrayList > Object[] > Object[] > cell`, `ArrayValue` adds a few); 50 stops stack bombs |
| max array length | `body.length` | a legitimate array (incl. a `byte[]`) cannot have more elements than the message has bytes; also bounds the `ArrayList` row count |
| max stream bytes | `body.length` | the stream cannot be larger than the body; keeps the check explicit |
| max references | `max(10_000, 10L * body.length)` | a large pk set legitimately has many references; high on purpose |

Constructor: `BroadcastObjectInputFilter(int bodyLength, Collection<String> extraAllowed)`.

### 3.4 Wiring in `DataNotifyBroadCaster.declareAndConsume`

In `handleDelivery`, immediately after creating the `ObjectInputStream` and before `readObject()`:

```java
BroadcastObjectInputFilter filter = new BroadcastObjectInputFilter(body.length, extraAllowedClasses);
ois.setObjectInputFilter(filter);
```

- `extraAllowedClasses` is a field parsed once from the setting (3.5) in the same place the other `amqpbroadcaster.*` settings are read; the field must be initialised before the consumer can receive anything and also be used by the channel-rebuild path (it is, because both use `declareAndConsume`).
- Reject handling stays in the existing `catch (Exception e)`: an `InvalidClassException` (filter status REJECTED) is caught. Replace the bare `Debug.error(e)` for that case with an explicit message through `Debug.error` EVERY time (no rate limiting, no log-only mode): `"AMQP databroadcast message dropped by the deserialization filter, rejected class: <name>, body length: <n> bytes"` plus the exception. Add a catch branch (before the generic `Exception`) for `java.io.InvalidClassException` or have the filter expose `getRejectedClassName()` for the message; the body/payload is never logged. The generic `catch (Exception e)` remains for non-object bodies (SVY-21827) and everything else.
- The consumer never rethrows out of `handleDelivery` (a throw would close the channel and trigger the SVY-21803 rebuild loop, a malicious message would become a self-inflicted DoS). `Error`s other than `Exception` (e.g. `StackOverflowError` from a bomb that slipped past depth) are not caught here today; the depth limit makes this unreachable, do not widen the catch.
- Both message types (`NotifyData` and `BroadcastMessage`) go through the same filter instance type; no per-type differences.
- `registerMessageBroadcastConsumer` is a producer (`ObjectOutputStream`) only, nothing to filter there (re-verify in the implementation, the triage found the single sink in `declareAndConsume`).

### 3.5 Escape-hatch setting

- Property: `amqpbroadcaster.deserializationfilter.extraallowed`.
- Value: comma separated list of EXACT binary class names (`com.acme.Foo`, nested as `com.acme.Foo$Bar`). Surrounding whitespace is trimmed, empty entries are ignored. The entries ADD to the allowlist; they can never remove or narrow a built-in entry.
- No wildcard forms exist: no `pkg.*`, no `pkg.**`, no bare `*`. Any entry containing `*` is ignored and reported once with `Debug.error` at startup (entry text only, no payload). Invalid entries never prevent the plugin from starting; they are simply not added.
- Array rule applies to extra entries as well (an array of an extra-allowed class is allowed).
- Documented in `getRequiredPropertyNames()` with an explicit text that this extends the list of classes accepted from the broker, that the default is empty, and that it should only be set when the log shows "rejected class" for a legitimate class.
- The accepted extra entries are logged once at startup at `Debug.error`-free level (use the same level the plugin uses for startup info, `Debug.log`/`Debug.trace` per existing code) so support can see them.
- Not a log-only mode. No setting disables the filter.

### 3.6 Logging

Each reject: one `Debug.error` line (class name, body length). No payload, no stack trace flood beyond what `Debug.error(String, Throwable)` already does. No rate limit (decided).

### 3.7 Test plan

All tests: JUnit 6 (Jupiter), package `com.servoy.extensions.plugins.broadcaster`, in `com.servoy.extensions/test/com/servoy/extensions/plugins/broadcaster/`, broker-free, deterministic, no `Thread.sleep`, tabs, AGPL header, no Mockito unless unavoidable. Servoy core classes are real (workspace project references); no fakes for them (they are plain data classes).

A helper `serialize(Object)` uses a plain `ObjectOutputStream` exactly like the producer, and `deserialize(byte[], Collection<String> extra)` creates an `ObjectInputStream`, installs `new BroadcastObjectInputFilter(body.length, extra)` and calls `readObject()`. The round-trip tests assert both "no exception" and, where equals is not available, field-wise equality of the result (class and content of cells, arrays via `assertArrayEquals`/`Arrays.deepEquals`).

**A. Round-trip tests (the proof that no legitimate class is missed)** — class `BroadcastObjectInputFilterRoundTripTest`. Each must pass through the filter:

1. UPDATE-style `NotifyData`: `insertColumnData` is a real `String[]` of column names (runtime class `[Ljava.lang.String;`), `pks` a `BufferedDataSet` with one pk row. Explicit comment: this is the case a strict `Object[]`-only list would break.
2. INSERT `NotifyData` whose `insertColumnData` (`Object[]`) contains one cell of every value family: `Integer, Long, Double, Short, Byte, Float, Boolean, Character, BigDecimal, BigInteger, String, byte[], java.util.Date, java.sql.Timestamp, java.sql.Date, java.sql.Time, java.util.UUID, com.servoy.j2db.util.UUID, float[]` (vector), `int[]`, `long[]`, `double[]`, `Integer[]`, `String[]`, `Object[]` nested in `Object[]`, a two-dimensional `String[][]`.
3. Marker values as cells: `ValueFactory.NullValue` (with a type), `BlobMarkerValue`, `ArrayValue` (with elements and a `BaseColumnType`/`ColumnType`, created through the public constructors/factory methods of core), `DbIdentValue`, `TableFlushValue`.
4. `BufferedDataSet` pks: single and composite pk rows of mixed cell types; `hadMore=true`; a large one (e.g. 10 000 rows) to prove the array/reference limits do not reject legitimate size.
5. `BufferedDataSet` with `columnNames` and `columnTypes` (`ColumnType[]`), so the stream goes through `ReplacedObject` (verifies row 8 and that the deserialized types equal the originals).
6. `DataSetWithIndex` wrapping a `BufferedDataSet` as `pks`.
7. `BroadcastFilter[]` with the `IN` operator (enum) and `filterValue` arrays of mixed families (`Integer, Long, String, Timestamp, BigDecimal, UUID, Boolean`).
8. Flush `NotifyData` (`dataSource` set, `pks` null/`TableFlushValue` marker data set, `broadcastFilters` set).
9. `BroadcastMessage` with four strings.
10. A `NotifyData` with every field null/empty (null arrays, `pks` null).
11. Bare arrays of each allowed element type serialized as root object (`float[]`, `byte[]`, `Timestamp[]`, `ColumnType[]`, `BroadcastFilter[]`, `String[][][]`) to prove array unwrapping through all dimensions.

**B. Rejection tests** — class `BroadcastObjectInputFilterRejectionTest`. Each asserts `InvalidClassException` (message contains "REJECTED" or the class name) and that no instance of the rejected class was created (test-local static counter/flag in the gadget):

1. `java.util.HashMap` as root, and a `HashMap` nested in an otherwise valid `NotifyData.insertColumnData`.
2. A test-local `Serializable` gadget class (static nested in the test, static initializer / `readObject` sets a flag) as root and nested in a cell; flag must stay unset.
3. Array of a rejected class: `HashMap[]`, `Gadget[]`, `Gadget[][]`, and `Object[]` containing a `Gadget`.
4. `java.util.LinkedList`, `java.util.PriorityQueue`, `java.net.URL`, `java.time.Instant`, an `Arrays.asList` list: rejected (exact JDK list, not `java.**`).
5. Exactness (no prefix tolerance): real Serializable classes of `com.servoy.j2db.dataprocessing` that are not in the list (`Blob`, `ClientInfo`, `ThinIDataSetCopy`, `FindState`, `JSDataSet`, `IndexInfo`) are rejected; so are `com.servoy.j2db.util.Other`, and look-alike names given through a stub `FilterInfo` (hand-written, records nothing, returns the supplied class/limits), e.g. `com.servoy.j2db.dataprocessing.BufferedDataSetX`, `com.servoy.j2db.dataprocessing.sub.Foo`, `com.servoy.j2db.dataprocessingx.Foo`. Each exact built-in name of 3.1 is asserted ALLOWED, and a name differing by one character is asserted REJECTED.
6. Depth bomb: a nested `Object[]` chain of depth > 50 (built iteratively, serialized by `ObjectOutputStream`) rejected via the depth limit; and a chain of depth 40 passes (guards the "generous" constant, document the boundary).
7. Oversized array: hand-craft a stream header declaring a `byte[]`/`Object[]` with length `Integer.MAX_VALUE` but a short body (build with `ObjectOutputStream` for a small array, then patch the length bytes, or call `checkInput` with a stub `FilterInfo` where `arrayLength()` > body length). Rejected before any allocation.
8. `references()` and `streamBytes()` limits through the stub `FilterInfo`.
9. `serialClass() == null` (back reference) with limits OK is ALLOWED; with an exceeded limit is REJECTED.
10. The filter never returns `UNDECIDED`: parameterised over a set of classes (allowed and not) assert result is `ALLOWED` or `REJECTED`.
11. Random garbage / non-serialized bytes: the `ObjectInputStream` constructor fails with `StreamCorruptedException`, no filter involved (documents unchanged SVY-21827 behaviour).

**C. Escape-hatch tests** (in `BroadcastObjectInputFilterSettingTest`): exact name allows the test-local class that is rejected without the setting (and a nested `Outer$Inner` name must be listed on its own, listing `Outer` does not allow `Outer$Inner`); array of an extra class allowed; whitespace and empty entries tolerated; every entry containing `*` (`com.acme.*`, `com.acme.**`, `*`, `**`, `com.*.Foo`) is ignored, not added, and reported (the parser exposes the ignored entries so the test can assert them; the startup `Debug.error` call is made once by the caller); a `pkg.*`-style entry does NOT allow a class in that package; extras cannot remove built-ins; null/empty setting yields an empty set. Tests the parser (package-private static method, e.g. `BroadcastObjectInputFilter.parseExtraAllowed(String)`).

**D. Drift guard** — class `BroadcastObjectInputFilterDriftTest`. Goal: with an exact list and no prefix tolerance, fail the build when core adds or changes a Serializable class that could be sent but is not in the list, so omissions are always conscious. Algorithm (reflective, no runtime capture). The round-trip tests (A) remain the primary proof; this test is the safety net.

1. Package scan: find ALL classes of package `com.servoy.j2db.dataprocessing` by scanning the code source of `BufferedDataSet.class.getProtectionDomain().getCodeSource()` (directory or jar), including nested/inner classes (`Outer$Inner`; anonymous classes only for information), loading each with `Class.forName(name, false, loader)`. Keep those that are `Serializable` (this includes `IDataSet`/`ISerializableDataSet` implementors, enums and Serializable interfaces' implementors). The scan must find a sane minimum (assert it found `BufferedDataSet`, so a broken scan cannot pass silently).
2. Field-type graph: start from `NotifyData`, `BroadcastMessage`, `BufferedDataSet`, `DataSetWithIndex`, `BroadcastFilter` and every Serializable class in `ValueFactory.getDeclaredClasses()`. For each class and each non-`static`, non-`transient` declared field take `Field.getType()`, unwrap arrays to the innermost component, skip primitives, and resolve generic type arguments (`List<Object[]>`) via `Field.getGenericType()` (`ParameterizedType`). Recurse into every collected type whose name starts with `com.servoy.` and also into the superclasses of those types (e.g. `ColumnType` to `BaseColumnType`). Fields of interface or `Object` type (`IDataSet pks`, `Object o`, `Object value`) cannot name the implementation; their possible implementations are covered by step 1 (package scan) and by section A.
3. Assertion: the set S = (Serializable classes from step 1) ∪ (Serializable `com.servoy.*` classes and Serializable `java.*`/`javax.*` types reached in step 2) must satisfy: each member is either accepted by the filter (same `isAllowed` logic on `Class.getName()`, no wildcard) or is in the test's explicit `NOT_SENT` exclusion set. `NOT_SENT` is a named constant `Map<String,String>` (class name to a one-line reason) in the test, initially holding the Serializable classes of `com.servoy.j2db.dataprocessing` that are deliberately never broadcast (e.g. `ThinIDataSetCopy`, `FindState`, `JSDataSet`, `ClientInfo`, `Blob`, `IndexInfo`, `IDataServer$InsertResult`, the `ISQLStatement` family) as re-derived by the implementer from the scan. The failure message lists every class that is Serializable and reachable (package scan or declared field types) but neither allowed nor in `NOT_SENT`, with the field path that reached it where applicable, and says: "add the exact name to the BroadcastObjectInputFilter allowlist (and a round-trip test) or add it to NOT_SENT with a reason". Wide JDK types reached only through generic/array declarations that are intentionally not allowed (e.g. `java.util.List`, `java.util.Comparator`) are handled the same way: they appear only in a documented `JDK_DECLARED_ONLY` exclusion set with reasons (e.g. `rows` is declared `List` but the runtime class is `SafeArrayList`/`ArrayList`).
4. Reverse checks: every `NOT_SENT` entry must still exist and must not also be on the allowlist (no stale or contradictory exclusions); every exact allowlist name must resolve with `Class.forName(name, false, loader)` (catches renames/removals in core); every `com.servoy.*` entry of the allowlist must be Serializable.
5. Assert the serialized `ColumnType[]` really appears as `ReplacedObject` on the wire (serialize a `ColumnType`, check `ReplacedObject` is in the class descriptors read; use a recording filter that collects every `serialClass()` name) so the allowlist row 8 is justified; and print the full set of wire classes seen across all round-trip tests in a recording filter (second hand-written `ObjectInputFilter` that only records, delegating to the real one) and assert it is a subset of the allowlist table (guards the documentation).

Limitations to note in the test Javadoc: the scan covers every Serializable class of the dataprocessing package plus types reachable by declared field types; it cannot see runtime classes placed into `Object` fields outside that package (cell values such as `Timestamp`), which is why section A enumerates all value families explicitly and why the escape-hatch exists.

**E. Existing tests** (`DataNotifyBroadCasterRecoveryTest` and the SVY-21827 consumer tests) must keep passing unchanged; add one consumer-level test in the existing style (driving `handleDelivery` with the fakes): a rejected payload (`HashMap`) is logged and dropped, the handler does not throw, the channel is not closed, and a following valid `NotifyData` is still delivered to `IDataNotifyService` (proves the consumer keeps running). If the existing consumer tests make this impractical, drive the extracted logic through a package-private method instead of widening visibility.

## 4. Implementation plan

1. Re-run the cross-check of section 2.3 against core (`servoy_shared`, `servoy_base`, `j2db_server`) and finalise the allowlist table; document findings in the filter class Javadoc.
2. Create `com.servoy.extensions/src/com/servoy/extensions/plugins/broadcaster/BroadcastObjectInputFilter.java` (package-private, final, AGPL header, tabs): constants for the exact-name set (rows 1-16 of 3.1, each dataprocessing class spelled out by binary name, no prefix or wildcard logic anywhere), limits, array unwrapping, `checkInput`, `getRejectedClassName()`, `static Set<String> parseExtraAllowed(String)` (exact names only, trims, ignores empty entries, drops and reports any entry containing `*`), package-private `boolean isAllowed(String)` (used by the drift test).
3. Edit `DataNotifyBroadCaster.java`: add field for the parsed extras, read `amqpbroadcaster.deserializationfilter.extraallowed` next to the other settings, install the filter in `handleDelivery` before `readObject()`, add the explicit reject log (class name + body length, `Debug.error`, every time), keep the consumer non-throwing, add the property to `getRequiredPropertyNames()`.
4. Create the test classes of 3.7 (A, B, C, D, E) and helpers (`serialize`/`deserialize`, a hand-written `StubFilterInfo implements ObjectInputFilter.FilterInfo`, a recording filter, test-local gadget classes).
5. Update `AGENTS.md` (section 6 testing list: SVY-21887 entry with test classes and what they cover) and `.opencode/sdd/project-context-java.md` to stay in sync.
6. Verify through Eclipse MCP (not mvn): `buildWorkspace`/`getCompilationErrors` for `com.servoy.extensions` until clean, then `runJUnitTests` (project `com.servoy.extensions`, `junitVersion: "6"`, one `className` per run) for all new tests plus the existing broadcaster tests.

## 5. Acceptance criteria

- [ ] `declareAndConsume`'s consumer installs an `ObjectInputFilter` on every delivery's `ObjectInputStream` before `readObject()`; both the initial and the rebuild path use it.
- [ ] The filter returns only `ALLOWED` or `REJECTED`, never `UNDECIDED`, and never throws.
- [ ] The allowlist equals the table in 3.1 and consists of exact binary class names only; there is no prefix, package or wildcard matching anywhere. Other Serializable classes of `com.servoy.j2db.dataprocessing` (e.g. `Blob`, `ClientInfo`) and look-alike names are rejected.
- [ ] Arrays are decided by their innermost component after unwrapping all dimensions; primitive arrays always allowed; `String[]`, `float[]`, `ColumnType[]`, `BroadcastFilter[]`, `String[][]` pass; `HashMap[]` and gadget arrays are rejected.
- [ ] Limits: depth 50, max array length and max stream bytes = body length, references `max(10_000, 10 * body length)`; limits are evaluated before the class check and a `null` serial class is allowed only after the limits pass.
- [ ] A rejected message is dropped; the consumer does not throw out of `handleDelivery`; a following valid message is still processed.
- [ ] Every reject logs at `Debug.error`, every time, with the rejected class name and the body length, never the payload.
- [ ] `amqpbroadcaster.deserializationfilter.extraallowed` adds exact class names only (comma separated, trimmed, empty entries ignored), can never remove built-in ones, ignores every entry containing `*` and reports it once with `Debug.error` at startup without failing startup, and is documented in `getRequiredPropertyNames()`.
- [ ] No log-only mode, no setting that disables the filter, no change to core bundles, no wire/format change (mixed-version clusters keep working).
- [ ] Round-trip tests (3.7 A, items 1-11) pass for all listed real-shaped graphs, including the UPDATE `String[]` case, all cell value families, all `ValueFactory` markers, `BufferedDataSet` with `ColumnType[]` via `ReplacedObject`, `DataSetWithIndex`, `BroadcastFilter[]` with `IN`, flush `NotifyData`, `BroadcastMessage`, `float[]`.
- [ ] Rejection tests (3.7 B) pass: `HashMap`, test-local gadget (never instantiated), arrays of rejected classes, depth bomb, oversized array, references/stream bytes limits.
- [ ] The drift test (3.7 D) scans all Serializable classes of `com.servoy.j2db.dataprocessing` plus the field-type graph, passes, and fails with a clear class list when a Serializable class is reachable but neither on the exact allowlist nor in the documented `NOT_SENT` exclusion set.
- [ ] The cross-check of section 2.3 was executed and its result (extra classes found or "none") is recorded.
- [ ] Zero compilation errors in `com.servoy.extensions`; all new tests and the existing broadcaster tests green via `runJUnitTests` with `junitVersion: "6"`; tests are broker-free and without sleeps.

## 6. Out of scope

- Changes to core bundles (`servoy_shared`, `servoy_base`, `j2db_server`); a canonical wire-type declaration in core is a separate follow-up case.
- Replacing Java serialization by another format; changing the producer.
- A log-only / monitor mode, rate-limited reject logging, a JVM-wide `jdk.serialFilter`.
- Hardening `ReplacedObject.readResolve()` itself (documented as accepted, allowlisted risk; the `o` payload classes are still filtered).
- `http/AllowedCertTrustStrategy` `ObjectInputStream` (local file).
- Authentication/authorization of AMQP publishers (broker configuration).

## 7. Open questions

| Question | Owner | Status |
|----------|-------|--------|
| Wildcard entries in the extra-allowed setting (`pkg.*`, `pkg.**`, bare `*`)? | Human at spec gate | resolved: no wildcards at all, anywhere; entries containing `*` are ignored and reported once with `Debug.error` at startup |
| Setting name `amqpbroadcaster.deserializationfilter.extraallowed` | Human at spec gate | resolved: confirmed |
| `float[]`/primitive arrays, `java.util.UUID`, `Boolean`/`Character` allowed by default? | Human at spec gate | resolved: confirmed, stay allowed |
| Further `ISerializableDataSet` implementors outside `com.servoy.j2db.dataprocessing`? | Human | resolved: none (only `BufferedDataSet` and `DataSetWithIndex`, both in that package; also re-checked by a source search) |
| Prefix tolerance for `com.servoy.j2db.dataprocessing`? | Human at spec gate | resolved: removed, exact class list only; drift test (3.7 D) compensates |
