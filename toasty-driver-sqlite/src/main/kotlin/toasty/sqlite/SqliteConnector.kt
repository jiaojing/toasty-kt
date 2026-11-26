package toasty.sqlite

import java.nio.file.Path
import javax.sql.DataSource
import org.sqlite.SQLiteDataSource
import toasty.jdbc.JdbcConnector
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * DataSource ownership belongs to the caller; Path remains a file-backed convenience.
 * [queryTimeout] limits SQLite JDBC lock waiting, not CPU execution; null preserves driver defaults.
 */
class SqliteConnector(dataSource: DataSource, queryTimeout: Duration? = null) : JdbcConnector(dataSource, SqliteDialect(), queryTimeout) {
    init {
        require(queryTimeout == null || queryTimeout <= (Int.MAX_VALUE / 1000).seconds) {
            "SQLite queryTimeout must fit its millisecond busy timeout"
        }
    }
    constructor(path: Path, queryTimeout: Duration? = null) : this(fileSource(path), queryTimeout)
}

private fun fileSource(path: Path): DataSource {
    require(path.fileName?.toString() != ":memory:") { "Use a file-backed SQLite database" }
    return SQLiteDataSource().apply {
        url = "jdbc:sqlite:${path.toAbsolutePath()}"
        setEnforceForeignKeys(true)
    }
}
