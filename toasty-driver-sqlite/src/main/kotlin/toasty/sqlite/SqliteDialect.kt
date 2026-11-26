package toasty.sqlite

import java.sql.SQLException
import java.sql.ResultSet
import toasty.core.*
import toasty.jdbc.JdbcDialect

internal class SqliteDialect : JdbcDialect {
    override val capabilities = Capabilities(sql = true, transactions = true, insertReturning = true,
        updateReturning = true, deleteReturning = true, maxBindParameters = 999, rawSql = true, batchWrites = true,
        targetedConflictIgnore = true, targetedConflictUpdate = true)
    override val integerBooleans = true
    override val offsetRequiresLimit = true

    override fun typeName(scalar: ScalarType): String = when (scalar) {
        ScalarType.LONG, ScalarType.BOOLEAN -> "INTEGER"
        ScalarType.STRING, ScalarType.JSON -> "TEXT"
        ScalarType.DOUBLE -> "REAL"
        ScalarType.BYTES -> "BLOB"
        else -> throw UnsupportedFeature("native $scalar storage on SQLite; use an explicit TEXT codec")
    }

    override fun column(column: ColumnDef): String = buildString {
        append("${quote(column.id.name)} ${typeName(column.type.scalar)}")
        if (!column.type.nullable) append(" NOT NULL")
        if (column.primaryKey) append(" PRIMARY KEY")
        if (column.autoIncrement) append(" AUTOINCREMENT")
        if (column.unique) append(" UNIQUE")
        if (column.type.scalar == ScalarType.BOOLEAN) append(" CHECK (${quote(column.id.name)} IN (0, 1))")
        if (column.type.scalar == ScalarType.JSON) append(" CHECK (json_valid(${quote(column.id.name)}))")
    }

    override fun read(rows: ResultSet, index: Int, type: ValueType): Value {
        if (type.scalar != ScalarType.JSON) return super.read(rows, index, type)
        val raw = rows.getObject(index)
        if (raw != null) return Value.Json(raw as? String ?: throw InvalidResult("Expected SQLite JSON text"))
        if (!type.nullable) throw InvalidResult("NULL returned for a non-nullable column")
        return Value.Null
    }

    override fun validateSql(text: String, batch: Boolean) = validateSqliteStatement(text, batch)

    override fun classify(cause: SQLException): ToastyException = when (cause.errorCode and 0xff) {
        19 -> ConstraintViolation(cause)
        10, 11, 14, 26 -> ConnectionLost(cause)
        else -> BackendFailure(cause)
    }
}
