# Users and Todos quickstart

A self-contained SQLite application showing ordinary DAOs, typed table operations, parameterized SQL, and explicit transactions.

From the repository root, using JDK 23:

```sh
./gradlew :examples:quickstart:run
./gradlew :examples:quickstart:test
```

The application creates a temporary database and removes it when it finishes. It needs no database server, configuration file, or credentials. Library artifacts target Java 17; JDK 23 is the documented build environment.

## Read the source

| File | What it demonstrates |
| --- | --- |
| [Main.kt](src/main/kotlin/toasty/example/Main.kt) | Database setup, transaction, query preview, batched relation loading, and cleanup |
| [Tables.kt](src/main/kotlin/toasty/example/Tables.kt) | Plain models, column declarations, keys, nullable fields, and explicit row decoding |
| [Dao.kt](src/main/kotlin/toasty/example/Dao.kt) | CRUD, upsert, batch insertion, pagination, and SQL joins in ordinary DAO methods |
| [Mappings.kt](src/main/kotlin/toasty/example/Mappings.kt) | Mapping SQL output labels to summary/statistics DTOs |
| [build.gradle.kts](build.gradle.kts) | Library dependencies and optional KSP wiring |

The application:

1. Creates `users` and `todos`, then inserts Alice and two todos in one transaction.
2. Reads Alice with a generated helper and updates her name using `UPDATE ... RETURNING`.
3. Previews a pending-todos query and loads active users with their pending todos in a batched relation read.
4. Runs a SQL projection and a parameterized `LEFT JOIN` mapped to DTOs.
5. Deletes the example records and confirms that the insert batch was observed.

Output includes `Created:`, `Pending SQL:`, `With pending todos:`, `SQL stats:`, and `Deleted: 2 todos and 1 user`. Assertions check the workflow during `run`.

## Execution and transactions

Query construction performs no I/O. `runOn(database)` executes it; the returned list uses ordinary Kotlin collection operations. `one()` / `oneOrNull()` validate row counts rather than silently taking the first result.

Each DAO receives a `Database` in its constructor. Inside `database.transaction { tx -> ... }`, construct DAOs with `tx` so every operation uses the same transaction. Tests cover both successful commits and rollback on failure, including SQL reads and generated helpers.

## KSP is optional

This example enables KSP to generate `Users.findByEmail`, `Users.findById`, and `Todos.deleteByUserId` from column annotations. The processor generates ordinary extensions; models and DAOs are handwritten.

Without KSP, use the DSL directly:

```kotlin
// Generated helper:
Users.findByEmail(email).oneOrNull().runOn(database)

// Equivalent handwritten query:
Users.where { Users.email eq email }.select().oneOrNull().runOn(database)
```

To remove KSP from this module, replace the helper calls in both application and test sources before removing the plugin and processor dependency. The [main README](../../README.md#define-a-table-and-a-dao) includes a DAO that uses no generated helpers.

For PostgreSQL, use an application-owned `DataSource` and driver as described in the [JDBC guide](../../docs/jdbc.md). JSON codecs and serialization setup are described in the [JSON guide](../../docs/json.md).
