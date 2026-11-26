# toasty-kt

A Kotlin SQL library with explicit table mappings, ordinary DAOs, and coroutine-based execution for SQLite and PostgreSQL.

Use the typed DSL for single-table operations and parameterized SQL for joins, CTEs, and other complex queries. Both share the same result mappings, execution API, and transactions. Models are plain Kotlin types; KSP is optional.

The execution core takes inspiration from Rust Toasty's Operation/Connector architecture, and the table mapping approach from Ktorm. This project has no dependency on Toasty, Ktorm, or Exposed.

**Status:** experimental, targeting a 0.1 release. APIs may change. Artifacts are not published to Maven Central; see [using the library](#using-the-library) for local Maven bundles.

## Run the example

Use JDK 23 for the Gradle build. Library artifacts target Java 17. The Gradle wrapper and pinned dependency versions are included.

```sh
./gradlew :examples:quickstart:run
./gradlew :examples:quickstart:test
```

The [quickstart](examples/quickstart/README.md) creates a temporary SQLite database, runs a Users/Todos workflow, and deletes the file on exit. No database server or credentials are needed.

## Define a table and a DAO

A table declares its storage columns and how to construct a result. A DAO holds a `Database` and executes queries explicitly:

```kotlin
import toasty.Database
import toasty.model.*

data class Team(val code: String, val name: String)

object Teams : Table<Team>("teams") {
    val code = string("code")
    val name = string("name")
    override val primaryKey = PrimaryKey(code)

    override fun decode(row: Row<Team>) = Team(row[code], row[name])
}

class TeamDao(private val database: Database) {
    suspend fun find(code: String): Team? =
        Teams.where { Teams.code eq code }.select().oneOrNull().runOn(database)

    suspend fun create(team: Team): Team = Teams.insert {
        it[code] = team.code
        it[name] = team.name
    }.returning().one().runOn(database)
}
```

This works without KSP, model annotations, proxies, or reflection-based constructors. With KSP enabled, annotating a column with `@FindBy` or `@DeleteBy` generates typed `findByCode` / `deleteByCode` extensions. The [quickstart build](examples/quickstart/build.gradle.kts) shows the processor setup.

## Connect and execute

For SQLite, supply a file path and register the tables used by the DSL:

```kotlin
import java.nio.file.Path
import kotlinx.coroutines.runBlocking
import toasty.Database
import toasty.model.*
import toasty.sqlite.SqliteConnector

fun main() = runBlocking {
    val schema = schemaOf(Teams)
    val connector = SqliteConnector(Path.of("teams.db"))
    connector.createSchema(schema)
    val database = Database(schema, connector)

    val team = database.transaction { tx ->
        TeamDao(tx).create(Team("dev", "Development"))
    }
    println(TeamDao(database).find(team.code))
}
```

`createSchema` is an explicit initialization/testing helper; applications manage schema migrations. PostgreSQL uses an application-owned `DataSource` and JDBC driver; see [JDBC setup](docs/jdbc.md).

Queries are reusable descriptions. Only `runOn(database)` or `database.run(...)` performs I/O:

```kotlin
val query: Query<Team> = Teams.where { name.like("Dev%") }
    .select().orderBy { code.asc() }.limit(20)

val teams: List<Team> = query.runOn(database)
val names = teams.map { it.name.uppercase() }
```

`one()` requires exactly one row; `oneOrNull()` allows zero or one. Both reject multiple rows. Use `limit(1)` when you deliberately want the first match.

## Write SQL when you need it

SQL parameters use prepared bindings. An explicit `Mapping` constructs the result without requiring a registered table:

```kotlin
import toasty.model.*
import toasty.sql.sql

data class TeamStats(val code: String, val memberCount: Long)

val teamStatsMapping = mapping<TeamStats> {
    val code = string("code")
    val memberCount = long("member_count")
    columns(code, memberCount).mapTo(::TeamStats)
}

val stats: List<TeamStats> = sql("""
    SELECT t.code, COUNT(m.id) AS member_count
    FROM teams t LEFT JOIN members m ON m.team_code = t.code
    WHERE t.code = ?
    GROUP BY t.code
""".trimIndent()).bind("dev").rows(teamStatsMapping).runOn(database)
```

The example assumes an application-defined `members` table. For a complete runnable join and DTO mapping, see [UserDao.stats](examples/quickstart/src/main/kotlin/toasty/example/Dao.kt).

## Capabilities and boundaries

- SQLite and PostgreSQL; single-table CRUD, projections, filtering, sorting, pagination, aggregates, and expression updates.
- Single/composite primary and unique keys, targeted conflict handling, `RETURNING`, and batched writes.
- Scalar, binary, UUID, decimal, time, nullable, and transformed domain codecs; JSON serialization stays with the application.
- Explicit transactions, SQL preview/observation, and batched has-many reads. Pass the transaction's `Database` to each DAO; failures and cancellation roll back.
- Results are buffered and JDBC resources close before returning. Applications own connection pools and migrations. Autocommit writes cannot be undone by a later mapping failure.

Complex joins use SQL. MySQL, automatic migrations, implicit lazy loading, and streaming results are outside the current scope. See the [support matrix](docs/support.md) and [roadmap](docs/roadmap.md) for validated combinations and limits.

## Using the library

Seven library modules can be published to a local file Maven repository and packaged for another Gradle project. Install JDK 17 alongside the JDK 23 build runtime, then run:

```sh
./gradlew -PtoastyVersion=0.1.0-rc.1 verifyMilestone mavenBundle
```

`verifyMilestone` runs all checks on the build JDK and Java 17, plus the quickstart. PostgreSQL tests start a temporary embedded server; they need permission to launch a process and bind a local port. Gradle must be able to discover JDK 17; configuration and consumption instructions are in [Maven bundles](docs/consuming.md).

The bundle is written to `build/distributions/toasty-kt-0.1.0-rc.1-maven.zip`. After unpacking it and adding that directory as a Maven repository, an application can declare:

```kotlin
dependencies {
    implementation("toasty:toasty-model:0.1.0-rc.1")
    implementation("toasty:toasty-driver-sqlite:0.1.0-rc.1")
    // Or toasty-driver-postgres, plus your JDBC driver and DataSource.
    // Optional: ksp("toasty:toasty-ksp:0.1.0-rc.1")
}
```

For development checks on the build JDK alone, use `./gradlew build :examples:quickstart:run`.

## Documentation

Detailed design and API guides are currently in Chinese.

| Guide | Topic |
| --- | --- |
| [Quickstart](examples/quickstart/README.md) | Runnable example and source walkthrough |
| [Table API](docs/table-api.md) | Queries, mutations, constraints, aggregates, and pagination |
| [SQL and Mapping](docs/mapping.md) | Parameterized SQL and result construction |
| [Codecs](docs/codecs.md) / [JSON](docs/json.md) | Storage representations and application serialization |
| [JDBC](docs/jdbc.md) | DataSource, PostgreSQL types, timeouts, and resource ownership |
| [KSP](docs/ksp.md) / [Relations](docs/relations.md) | Optional helpers and batched relationship reads |
| [Execution](docs/sql-execution.md) | Preview, observation, and batching |
| [Consumption](docs/consuming.md) / [Support](docs/support.md) | Maven bundles, runtime baseline, and compatibility |
| [Design](docs/design.md) / [Roadmap](docs/roadmap.md) | Architecture and planned scope |

| Module | Responsibility |
| --- | --- |
| `toasty-model` | Application-facing Database, Table, Mapping, DSL, Query/Command, and SQL API |
| `toasty-core` | Storage schema, expressions, operations, values, and connector contracts |
| `toasty-runtime` | Planning, execution, transactions, and batched reads |
| `toasty-ksp` | Optional compile-time column helpers |
| `toasty-driver-jdbc` | Shared JDBC execution and SQL rendering |
| `toasty-driver-sqlite` | SQLite connector and dialect |
| `toasty-driver-postgres` | PostgreSQL connector and dialect |

## License

Licensed under the [Apache License 2.0](LICENSE).
