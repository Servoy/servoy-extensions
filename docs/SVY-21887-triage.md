# Triage Report — SVY-21887

**Subject:** AMQP databroadcaster deserializes any class from the message queue (no ObjectInputFilter)

**Verdict:** PROCEED

## Reported problem

`DataNotifyBroadCaster.declareAndConsume` (`com.servoy.extensions/src/com/servoy/extensions/plugins/broadcaster/DataNotifyBroadCaster.java`, lines 361-406) reads every delivery body with `new ObjectInputStream(new ByteArrayInputStream(body)).readObject()` and no `ObjectInputFilter`. Anyone who can publish to the fanout exchange (broker credentials, a compromised pod, a misconfigured broker) can make every Servoy server in the cluster instantiate any `Serializable` class on the server classpath. With a gadget chain on the classpath that is remote code execution on all app servers. `ObjectInputStream` also allocates before the `instanceof NotifyData` / `BroadcastMessage` checks, so the check after `readObject()` protects nothing.

Ticket-proposed solution (kept separate from the problem): an allow-list `ObjectInputFilter` for NotifyData, BroadcastMessage and the types they carry, depth/array limits, rejected messages logged and skipped (consumer must not throw), and a check of which value types the core can put in a NotifyData so no legitimate broadcast is rejected, plus unit tests with an allowed and a rejected class.

## Root-cause assessment

The problem is real and in this repo's code. It is the only deserialization sink in the broadcaster. The only other `ObjectInputStream` in the module is `http/AllowedCertTrustStrategy` (reads a local file, out of scope).

- Consumer: `DataNotifyBroadCaster.java:365` (`try (ObjectInputStream ois = ...)`), then `readObject()` at line 367. The `catch (Exception e)` at line 403 already logs and swallows everything, so an `InvalidClassException` thrown by a filter is automatically "log and drop" with no extra plumbing. The stream was moved inside the try by SVY-21827 (`bc537997`, lvostinar, 2026-11-26).
- Producer: `DataNotifyListener.serialize` (line 157) and `registerMessageBroadcastConsumer` (`DataNotifyBroadCaster.java` ~line 559) use plain `ObjectOutputStream`; no custom `writeObject`, no `writeReplace` in the plugin classes. What the producer writes is exactly what the consumer must accept.
- The consumer is wired in two places (initial setup and the channel rebuild path from SVY-21803, `declareAndConsume(newChannel, ...)` ~line 490), but both go through the single `declareAndConsume` method, so one filter installation covers both.
- Git: consumer introduced long ago (`41f1831f`/earlier), last touched by `13a28d65` (SVY-21803 refactor into `declareAndConsume`) and `bc537997`. No prior spec or decision about a filter in `docs/`. Not a regression, a long-standing hardening gap.

## Class inventory (the allowlist) — what can appear in a serialized message

Message types on the wire are only two: `NotifyData` and `BroadcastMessage`. Everything below is reachable from them. Facts were read from the core checkouts under `D:\git\servoy_2026.03` (`servoy-client/servoy_shared`, `servoy-client/servoy_base`, `server/j2db_server`).

### Root objects (this repo, `com.servoy.extensions.plugins.broadcaster`)

| Class | Fields | Notes |
|---|---|---|
| `NotifyData` (final, Serializable, `serialVersionUID=1L`) | `String originServerUUID, server_name, table_name, dataSource`; `IDataSet pks`; `int action`; `Object[] insertColumnData`; `BroadcastFilter[] broadcastFilters` | `pks` and `insertColumnData` are the only open-typed graph parts |
| `BroadcastMessage` (Serializable, no serialVersionUID) | four `String`s | pure strings; sent by `registerMessageBroadcastConsumer` sender (application-level messages, e.g. clientmanager/other plugins) |

### `pks` (type `IDataSet`) — concrete implementations that can be serialized

Only `ISerializableDataSet` implementors are Serializable. In the core there are exactly these `IDataSet` implementors: `BufferedDataSet`, `DataSetWithIndex`, `PKDataSet`, `JSDataSet`(not an IDataSet in the Java sense, it only wraps), `JSDataSet.FoundsetDataSet`.

- `com.servoy.j2db.dataprocessing.BufferedDataSet` (implements `ISerializableDataSet`). This is what the core actually puts in `pks`: `SQLEngine.notifDataChangeInternal` builds `new BufferedDataSet()` for the table-flush marker (`SQLEngine.java:2761`) and `BufferedDataSetInternal.convertPksToRightType` (`SQLEngine.java:2777`) returns a `new BufferedDataSet(hadMore)`; the SQL statement path uses `stat.getPKs()/getPKsRow(p)` which are also `BufferedDataSet` in practice (`SQLEngine.java:192, 1375`). Fields: `List<Object[]> rows` (a `com.servoy.j2db.util.SafeArrayList`, which wraps a `java.util.ArrayList`), `boolean hadMore`, `String[] columnNames`, `ColumnType[] columnTypes`.
- `com.servoy.j2db.dataprocessing.DataSetWithIndex` (ISerializableDataSet, field `IDataSet dataset` + `int rowIndex`): possible only if some caller passes one as pks; not found on the broadcast path, but it is a legitimate `IDataSet` so allow it for safety (it delegates to a `BufferedDataSet`).
- `PKDataSet` is `IDataSet` but NOT `Serializable`; it would already fail on the producer (`ObjectOutputStream` throws `NotSerializableException`, logged by `DataNotifyListener.serialize`). Not needed in the allowlist.
- Supporting types reachable from `BufferedDataSet`:
  - `com.servoy.j2db.util.SafeArrayList` (the `rows` list) and `java.util.ArrayList` inside it. `ArrayList.readObject` calls the filter with `arrayLength` for `Object[]`, so maxarray also bounds the row count.
  - `[Ljava.lang.Object;` (each row `Object[]`), `[Ljava.lang.String;` (columnNames).
  - `[Lcom.servoy.j2db.query.ColumnType;` and `com.servoy.j2db.query.ColumnType`. `ColumnType` implements `IWriteReplace`, so on the wire it is written as `com.servoy.j2db.util.serialize.ReplacedObject` (fields `short t`, `Object o` (an `int[]`), `String d`), and `ReplacedObject.readResolve()` reflectively builds the target class from a registered mapping. `BaseColumnType` (`com.servoy.base.query`) is the Serializable super type. `columnTypes` is normally null for pk sets (set only via the `ColumnType[]` constructors or `BufferedDataSetInternal.createBufferedDataSet`, used for result sets, not for pks), but allow `ColumnType`, `ReplacedObject`, `BaseColumnType` and `int[]` because a pk/data set with types is legal.

### Cell values inside `pks` rows and `insertColumnData`

`pks` rows come from `convertPksToRightType`, i.e. `Column.getAsRightType(...)` (`servoy_shared/persistence/Column.java:382-544`), which returns, by column type: `Integer`, `Long` (large), `Double`, `BigDecimal`, `String`, `byte[]` (MEDIA / binary uuid), `java.sql.Timestamp`, `java.sql.Date`, `java.sql.Time`, `NullValue`/`DbIdentValue` pass-through, and `Object[]` (array columns, each element converted again). A `com.servoy.j2db.util.UUID` is converted to `String`/`byte[]` for TEXT/MEDIA columns, but pass-through to other column types can leave a `UUID`. If the table is not found/ row size mismatches, the pks are left untouched (raw values from the client/statement, same type families).

`insertColumnData` has three producers (`SQLEngine.java:1997-2004, 2035-2076, 2092`, plus `dataNotifyListenerChange`):
1. INSERT: the prepared-statement parameters (`questiondata`), i.e. client-supplied values converted to the column type (same families as above, `byte[]` replaced by `BlobMarkerValue` when > 16 bytes for single-row inserts in `DistributeDataChange.run`, `SQLEngine.java:2874-2876`).
2. UPDATE: `stat.getChangedColumns()` which is a **`String[]`** (`SQLStatement.changedColumns`, set in `RowManager.java:1042`). It is stored as `Object[]` but the runtime class is `[Ljava.lang.String;`. A strict allowlist that only allows `[Ljava.lang.Object;` would **reject every UPDATE broadcast**. This is the single most likely miss.
3. Requery of the inserted row (`stat.getRequerySelect()` → `rowData.getRow(0)`): values straight from `ResultSetIterator` (see below).

`ResultSetIterator.java:300-455` is the authoritative list of what a DB read produces per JDBC type: `Integer`, `Long`, `Double`, `BigDecimal`, `String` (incl. CLOB/NCLOB/NString/default), `java.util.Date`→ `java.sql.Timestamp`/`java.sql.Date`/`java.sql.Time` (constructed via `new Date(...)`/`new Time(...)`/`new Timestamp(...)` depending on type), `byte[]` or `ValueFactory.BlobMarkerValue` (blobSkips), and for `Types.ARRAY` the JDBC array content `array.getArray()`: an `Object[]` of the element type or, for primitive-backed arrays, **potentially primitive arrays** (`int[]`, `long[]`, `double[]`, etc. depending on the driver), or a `java.util.List` turned into `Object[]` (lines 436-442). Driver-specific arrays can also yield `String[]`, `Integer[]`, `Long[]`, `Double[]`, `BigDecimal[]`, `Timestamp[]`, `java.sql.Date[]`, `java.util.UUID[]` (PostgreSQL), `Boolean[]`, `Short[]`, `Float[]`. Vector columns: `float[]` is a handled type in the core (`DeepCloneVisitor`, `QBVectorColumnBase.vector_score(float[])`, `Column.VECTOR_COLUMN` flag), so `float[]` can appear as a cell value.

Servoy marker types (`com.servoy.j2db.dataprocessing.ValueFactory`, all Serializable static nested classes):
- `ValueFactory$NullValue` (field `int type`) — used for null cells (`SQLEngine.java:2392, 3387, 3507`, XML import, etc.)
- `ValueFactory$TableFlushValue` (no fields) — pks flush marker (`SQLEngine.java:2762`, `JSDatabaseManager.java:3142`). Note `callClient` turns it into a datasource flush so it should not reach NotifyData.pks, but `ISQLStatement` pks may carry it; allow it, it is harmless.
- `ValueFactory$DbIdentValue` (field `Object value`, `transient Row row`) — replaced with the identity value before DDC for inserts (`SQLEngine.java:2072-2076`), but pks for non-identity paths may still carry it. Allow it.
- `ValueFactory$BlobMarkerValue` (`transient SoftReference cachedData`, so effectively empty on the wire) — the "blob marker" the ticket mentions.
- `ValueFactory$ArrayValue` (fields `Object[] elements`, `BaseColumnType columnType`) — used for array parameters (`QueryGenerator.java:3176`, `SQLEngine.java:884, 1097`); can be part of `questiondata`, i.e. of `insertColumnData`, for array/`IN` insert parameters. Allow it, together with `com.servoy.base.query.BaseColumnType` and `com.servoy.j2db.query.ColumnType` (see above).
- `com.servoy.j2db.util.UUID` (final, Serializable; fields `long`, `long`, `boolean`, `String stringRep`) — Servoy's own UUID for UUID columns.

### `broadcastFilters` (`BroadcastFilter[]`)

- `[Lcom.servoy.j2db.dataprocessing.BroadcastFilter;`, `com.servoy.j2db.dataprocessing.BroadcastFilter` (fields `String tableName, columnName`, `BroadcastFilterOperator filterType`, `Object[] filterValue`).
- `com.servoy.j2db.dataprocessing.BroadcastFilter$BroadcastFilterOperator` (enum `IN`). Enums are allowed through the same filter callback with their class; `java.lang.Enum` must therefore be allowed (see JDK basics below).
- `filterValue` is built in `TableFilter.java:151` as `toArray(dptf.getValue())` from the user's table-filter value: arbitrary `Object[]` with the same cell-value families (Integer, Long, Double, String, Timestamp, Date, BigDecimal, UUID, possibly Boolean). Wide, user-controlled in the sense of data, not types.

### JDK basics that must be in any filter (union of everything above)

Plain JDK classes: `java.lang.String`, `java.lang.Number`, `Integer`, `Long`, `Short`, `Byte`, `Double`, `Float`, `Boolean`, `Character`, `java.lang.Enum`, `java.math.BigDecimal`, `java.math.BigInteger`, `java.util.Date`, `java.sql.Timestamp`, `java.sql.Date`, `java.sql.Time`, `java.util.UUID`, `java.util.ArrayList` (inside SafeArrayList), `java.util.Arrays$ArrayList` is not needed (SafeArrayList copies). Arrays: any array whose component is one of the allowed classes or a primitive (`byte[]`, `int[]`, `long[]`, `float[]`, `double[]`, `boolean[]`, `char[]`, `short[]`, and `Object[]`, `String[]`, and arrays of the boxed types / dates / BigDecimal / UUID). Possible but not found in the broadcast path (do not allow unless a real case turns up): `java.util.HashMap/LinkedHashMap/List` types, `java.time.*`, `java.sql.Array` implementations (driver classes, never serialized because `array.getArray()` is unwrapped in `ResultSetIterator`).

### Core packages that need to be allowed (package-prefix form)

`com.servoy.j2db.dataprocessing.**` (BufferedDataSet, DataSetWithIndex, BroadcastFilter incl. nested enum, ValueFactory$* nested classes), `com.servoy.j2db.query.ColumnType`, `com.servoy.base.query.BaseColumnType`, `com.servoy.j2db.util.SafeArrayList`, `com.servoy.j2db.util.UUID`, `com.servoy.j2db.util.serialize.ReplacedObject`, `com.servoy.extensions.plugins.broadcaster.NotifyData`, `...BroadcastMessage`.

### Caveats on the inventory (what I could and could not verify)

- Verified by reading code: the NotifyData fields, `BufferedDataSet`/`DataSetWithIndex`/`PKDataSet` fields and serializability, `ValueFactory` nested classes, `BroadcastFilter`, `ColumnType`/`ReplacedObject` writeReplace mechanism, `SQLEngine` call paths into `DistributeDataChange`, `ResultSetIterator` JDBC type mapping, `Column.getAsRightType` conversions, `getChangedColumns()` being `String[]`.
- Not exhaustively verified: every client-side producer of `questiondata` for INSERTs (client code builds those from `Row` raw data in `RowManager`/`EditRecordList`; these pass through `Column.getAsRightType`, so they should be inside the families above, but `Types.ARRAY` and `VECTOR` columns return `obj` unconverted, so driver-/client-specific array types can pass). `ReplacedObject` contents beyond `ColumnType` (it is a generic carrier; only the registered `IWriteReplace` classes in the query domain can be materialized by `readResolve`, and the object payload `o` could be anything Serializable — that is why `ReplacedObject` is a risk spot, see below). No runtime capture of a real broadcast was done (no running cluster).
- Because of those unknowns, the safe approach is an inventory-plus-observe rollout (see recommendation), not a purely static inventory.

## Ticket premise check

The ticket's premise (a deserialization filter is needed) holds. Corrections / additions to its list:
- The ticket lists "BufferedDataSet / IDataSet implementations, BroadcastFilter, String, boxed primitives, arrays, java.util collections, java.sql/java.util dates, BigDecimal, UUID, byte[]". It misses: the Servoy marker values (`NullValue`, `TableFlushValue`, `DbIdentValue`, `BlobMarkerValue`, `ArrayValue`), `com.servoy.j2db.util.SafeArrayList`, `BroadcastFilterOperator` enum (needs `java.lang.Enum`), `ColumnType` via `ReplacedObject`, `com.servoy.j2db.util.UUID` (not `java.util.UUID`), and `String[]` (UPDATE broadcasts' `insertColumnData`).
- "java.util collections" is broader than needed: only `ArrayList` (inside `SafeArrayList`) is on the path. Keep collections minimal.
- "Rejected messages are logged and skipped" is already what the existing `catch (Exception e)` does; just make the log message explicit (class name, size) and keep the consumer from throwing.
- A filter set on the stream only guards `readObject()` itself. Whether an allowed class has dangerous `readObject`/`readResolve` is a separate question: `ReplacedObject.readResolve()` reflectively instantiates a class from a registered mapping and passes it the `ReplacedObject`; the class set is a fixed registry (`classMapping`), not attacker-chosen by name, but it is still a "magic" class on the allowlist. Keep it allowed (needed for `ColumnType`) and note it in the spec.

## Approaches considered

1. **Strict explicit class allowlist (exact class names, incl. array classes), reject everything else.**
   - Pros: smallest attack surface; easiest to reason about and test.
   - Cons: highest risk of breaking legit traffic. Any missed class (`String[]` for UPDATEs, a driver array element type, a nested `ValueFactory$X`, a future Servoy value type, `float[]` for vectors) means the whole broadcast is rejected, and a missed class on a hot path means cluster-wide cache staleness (the exact failure the user cannot afford). Needs maintenance each time core adds a value type.
2. **Package-prefix allowlist plus JDK basics, with depth/array/bytes limits (recommended).**
   - Pros: tolerant of new Servoy value types in `com.servoy.j2db.dataprocessing`, `com.servoy.base.query`, `com.servoy.j2db.util`, etc.; still blocks every third-party gadget library (commons-collections, Spring, groovy, rhino `NativeJavaObject`, etc. are all outside the allowed prefixes) and all of the well-known JDK gadget classes (`java.util.PriorityQueue`, `java.util.HashMap`, `java.util.PriorityQueue` with `Comparator`, `javax.management.*`, `java.rmi.*`, `java.net.URL`, `java.lang.reflect.Proxy` and so on) as long as the JDK part is an exact list, not `java.**`.
   - Cons: allows any Serializable class in those Servoy packages; if a Servoy class in an allowed package has a gadget-capable `readObject` (e.g. one that loads a class or opens a file), it becomes reachable. Mitigation: use prefix only for `com.servoy.j2db.dataprocessing.*` (single level), `com.servoy.base.query.*`, and exact names for `util` classes; avoid `com.servoy.**` and `com.servoy.j2db.**`.
3. **Hybrid (recommended end state):** approach 2's package set + exact JDK list + limits (`maxdepth`, `maxarray`, `maxbytes`, `maxrefs`) as a custom `ObjectInputFilter` (class check + `info.arrayLength()/depth()/streamBytes()/references()` check). Optionally configurable via an `amqpbroadcaster.*` property to **add** extra allowed prefixes for installations with custom classes (escape hatch if a customer's custom data type ever shows up), documented in `getRequiredPropertyNames()`.
4. **No code change.** Pros: zero regression risk. Cons: leaves cluster-wide RCE via the broker; a security-relevant case with an obvious fix. The broker is a trust boundary that a hardened deployment should not rely on. Not acceptable.
5. JVM-wide `jdk.serialFilter` / `-Djdk.serialFilter`: rejected. Affects all of the app server (JSON/Rhino/other serialization), cannot be applied from the plugin, and a mistake breaks unrelated features.

### Filter strategy risk detail

| Strategy | Risk of false reject (breaks plugin) | Risk of residual exploitability | Maintenance |
|---|---|---|---|
| Strict class list | High (String[] updates, vector `float[]`, driver arrays, new value types) | Lowest | High |
| Package prefix + exact JDK list + limits | Low | Low (limited to our own packages) | Low |
| Package prefix incl. all of `java.*` / `com.servoy.**` | Lowest | Unacceptably high (re-opens JDK/Servoy gadgets) | None |

Limits (JDK 21 `ObjectInputFilter.FilterInfo`): `depth()` of the real graph is small (NotifyData → BufferedDataSet → SafeArrayList → ArrayList → Object[] → cell, roughly 6-8; an `ArrayValue` with nested elements adds a few). Use a generous value (e.g. 50) so a legitimate deep case is never rejected while stack-bomb payloads still are. `maxbytes`: the body length is already bounded by the broker `max_message_size` guard (`getEffectiveMaxMessageSize`, SVY-21803); set it to `body.length`, or simply not use it. `maxarray`: any legitimate array is bounded by the body size (byte[] ≤ body length); set `maxarray` = `body.length` (also bounds `ArrayList`, which reports its size to the filter in `readObject`). `maxrefs`: set high (e.g. a multiple of body length), a large pk set can legitimately have many references. Keep limits generous: the point is to stop bombs, not to police legitimate size.

## Rejected-class behaviour (log and drop vs break)

Recommended: **log and drop that single message, keep consuming.**
- A filter reject throws `java.io.InvalidClassException` ("filter status: REJECTED") out of `readObject()`; the existing `catch (Exception e)` at `DataNotifyBroadCaster.java:403` already handles it with `Debug.error(e)` and the consumer keeps running. **Never rethrow** out of `handleDelivery`: the RabbitMQ client would close the channel (already documented in the comment at lines 363-364 and the SVY-21803 recovery logic would then trigger a channel rebuild loop, turning a malicious message into a self-inflicted DoS).
- Autoack is on (`basicConsume(queueName, true, ...)`), so a dropped message is not redelivered and cannot poison the queue.
- Log: rejected class name and body length (not the body); rate-limit or log at warn/error once per message. Do not log the payload.
- "Break" (disable the plugin or close the channel on reject) is the wrong choice: one bad publisher would stop databroadcast for the whole cluster; and a false positive from an incomplete allowlist would stop it for everyone. Failure-mode asymmetry strongly favours drop.
- Because a legitimate-but-missed class would silently produce stale caches on remote nodes (the very failure the user wants to avoid), the reject log must be loud and specific (`Debug.error` with the class name) so a missed class is found immediately in the field.
- Safety-net option for the spec to decide (not required): on a reject of what looks like a `NotifyData` we cannot read the datasource, so no flush fallback is possible; the message is simply dropped.

## Recommendation

PROCEED with approach 3 (hybrid): a package-prefix + exact-JDK-list `ObjectInputFilter` with generous limits, installed per delivery in `declareAndConsume` (`ois.setObjectInputFilter(...)` before `readObject()`), log-and-drop on rejection using the existing catch. Put the filter in a small package-private class in the broadcaster package (e.g. `BroadcastObjectInputFilter`) so it is unit-testable without a broker, and build the allowlist exactly from the inventory above. Concretely it must accept:

- this repo: `NotifyData`, `BroadcastMessage`
- `com.servoy.j2db.dataprocessing.*` (includes `BufferedDataSet`, `DataSetWithIndex`, `BroadcastFilter`, `BroadcastFilter$BroadcastFilterOperator`, `ValueFactory$NullValue/TableFlushValue/DbIdentValue/BlobMarkerValue/ArrayValue`)
- `com.servoy.j2db.query.ColumnType`, `com.servoy.base.query.BaseColumnType`, `com.servoy.j2db.util.SafeArrayList`, `com.servoy.j2db.util.UUID`, `com.servoy.j2db.util.serialize.ReplacedObject`
- JDK exact list: `String`, `Number` and the boxed numbers, `Boolean`, `Character`, `Enum`, `BigDecimal`, `BigInteger`, `java.util.Date`, `java.sql.Timestamp/Date/Time`, `java.util.UUID`, `java.util.ArrayList`
- arrays: any array whose element (after unwrapping all array dimensions) is a primitive or one of the allowed classes (this covers `byte[]`, `float[]`, `String[]`, `Object[]`, `BroadcastFilter[]`, `ColumnType[]`, `Timestamp[]`, etc.). Array handling must unwrap `info.serialClass().getComponentType()` repeatedly; it is the most common bug in hand-written filters.

Everything else is `REJECTED`, not `UNDECIDED` (do not fall through to the JVM default).

Concerns for the spec phase:
1. Unit tests must cover: an UPDATE-style `NotifyData` whose `insertColumnData` is a real `String[]`; INSERT with `Integer/Long/Double/BigDecimal/String/byte[]/Timestamp/Date/Time/UUID/NullValue/BlobMarkerValue/ArrayValue/float[]`; `BufferedDataSet` with `columnTypes` (goes through `ReplacedObject`); `DataSetWithIndex`; `BroadcastFilter[]` with `IN` and mixed values; flush `NotifyData`; `BroadcastMessage`; a rejected class (e.g. `java.util.HashMap` or a test-local gadget-like Serializable); an array of a rejected class; depth bomb; oversized array declared in the stream. A round-trip test using the real producer serialization (`ObjectOutputStream`) is the best guard against missing a class.
2. Consider a roll-out safety valve: a setting (e.g. `amqpbroadcaster.deserializationFilter.extraAllowed` for additional class/package patterns, documented in `getRequiredPropertyNames()`) and/or a "log-only" mode. Whether to ship the log-only mode is a product decision (see Questions below).
3. Core-side follow-up (separate case, not here): `servoy_shared` could annotate/declare the allowed wire types, or `ISerializableDataSet`/`ValueFactory` could expose a canonical list, to avoid drift between core and this filter. Do not change core from this repo.
4. Compatibility between mixed-version clusters (rolling upgrade): old nodes send exactly the same classes, so no wire change; the filter only restricts the receiver. A node running a newer core that introduces a new value type would be rejected by an older extensions jar; hence the prefix approach.

## Git history findings

- `DataNotifyBroadCaster` consumer: unfiltered `ObjectInputStream` has been there since the plugin was written; latest relevant commits `13a28d65` (SVY-21803, Johan Compagner, 2026-11-17: channel recovery, `declareAndConsume` extracted) and `bc537997` (SVY-21827, lvostinar, 2026-11-26: stream moved into the `try`, non-object messages skipped). Later `5571b59c` (SVY-21827) only removed test `main()` harnesses.
- No prior filter attempt, no spec in `docs/` about it. Related specs: `docs/SVY-21803-amqp-channel-recovery-size-guard.spec.md` (size guard on the publish side; its `getEffectiveMaxMessageSize` is reusable as the `maxbytes` reference).
- No dependency/JDK change involved (not a regression). Java 21 (`maven.compiler.source/target = 21`), so `ObjectInputStream.setObjectInputFilter` and `ObjectInputFilter` (JEP 290, Java 9+) are available without new dependencies.
- Existing tests: `DataNotifyBroadCasterRecoveryTest` (broker-free fakes) and the SVY-21827 consumer tests exercise `handleDelivery`; they should keep passing and can be extended with the allowed/rejected cases the ticket asks for.

## Questions for the reporter (NEEDS_INPUT only)

Not applicable (verdict is PROCEED). Decisions for the human at the spec gate:

1. Approach 3 (package-prefix + exact JDK list + limits) or the stricter approach 1? The inventory shows approach 1 is feasible, but the `String[]`-for-UPDATE case and driver-specific array types show how easy it is to miss a class.
2. Should we ship an escape hatch (an `amqpbroadcaster.*` setting that adds allowed class/package patterns) and/or a log-only mode for a release cycle?
3. Should rejected messages log at error every time, or be rate limited?
