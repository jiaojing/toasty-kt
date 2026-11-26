package toasty.postgres

import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres
import java.util.UUID
import org.postgresql.ds.PGSimpleDataSource

/** Test-only owned cluster/pool. Production depends on javax.sql.DataSource alone. */
internal suspend fun <T> postgres(rewriteBatches: Boolean = false, poolSize: Int = 1, block: suspend (HikariDataSource) -> T): T = EmbeddedPostgres.builder().start().use { server ->
    val namespace = "toasty_" + UUID.randomUUID().toString().replace("-", "")
    server.postgresDatabase.connection.use { connection ->
        connection.createStatement().use { it.execute("CREATE SCHEMA $namespace") }
    }
    val source = PGSimpleDataSource().apply {
        setURL(server.getJdbcUrl("postgres", "postgres"))
        currentSchema = namespace
        reWriteBatchedInserts = rewriteBatches
    }
    val config = HikariConfig().apply {
        dataSource = source
        maximumPoolSize = poolSize
        minimumIdle = 0
        connectionTimeout = 5000
        connectionInitSql = "SET TIME ZONE 'Pacific/Auckland'"
    }
    HikariDataSource(config).use { block(it) }
}
