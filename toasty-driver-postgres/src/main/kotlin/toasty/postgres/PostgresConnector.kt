package toasty.postgres

import javax.sql.DataSource
import toasty.jdbc.JdbcConnector
import kotlin.time.Duration

/**
 * The caller owns the DataSource and its pool/driver configuration.
 * [queryTimeout] uses JDBC whole seconds (rounded up); null preserves the driver default.
 */
class PostgresConnector(dataSource: DataSource, queryTimeout: Duration? = null) : JdbcConnector(dataSource, PostgresDialect(), queryTimeout)
