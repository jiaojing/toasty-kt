package toasty.jdbc

import java.sql.PreparedStatement
import java.sql.ResultSet
import java.sql.SQLException
import java.sql.Types
import toasty.core.*

/** Backend-specific SQL/type rules; connection and transaction ownership stay in JdbcConnector. */
interface JdbcDialect {
    val capabilities: Capabilities
    val integerBooleans: Boolean get() = false
    /** Some SQL dialects require LIMIT even when the caller only specifies OFFSET. */
    val offsetRequiresLimit: Boolean get() = false
    val transactionErrorsAbort: Boolean get() = false
    fun typeName(scalar: ScalarType): String
    fun column(column: ColumnDef): String
    fun validateSql(text: String, batch: Boolean = false)
    fun classify(cause: SQLException): ToastyException
    fun quote(name: String): String = "\"${name.replace("\"", "\"\"")}\""

    fun bind(statement: PreparedStatement, values: List<TypedValue>) {
        if (statement.parameterMetaData.parameterCount != values.size) throw InvalidStatement("SQL parameter count does not match bindings")
        values.forEachIndexed { index, value -> bind(statement, index + 1, value) }
    }

    fun bind(statement: PreparedStatement, index: Int, value: TypedValue) {
        when (val raw = value.value) {
            is Value.Int64 -> statement.setLong(index, raw.value)
            is Value.Text -> statement.setString(index, raw.value)
            is Value.Bool -> statement.setBoolean(index, raw.value)
            is Value.Float64 -> statement.setDouble(index, raw.value)
            is Value.Bytes -> statement.setBytes(index, raw.value)
            is Value.Uuid -> statement.setObject(index, raw.value)
            is Value.Decimal -> statement.setBigDecimal(index, raw.value)
            is Value.Instant -> statement.setObject(index, raw.value.atOffset(java.time.ZoneOffset.UTC))
            is Value.Date -> statement.setObject(index, raw.value)
            is Value.DateTime -> statement.setObject(index, raw.value)
            is Value.Json -> statement.setString(index, raw.value)
            Value.Null -> statement.setNull(index, when (value.type.scalar) {
                ScalarType.LONG -> Types.BIGINT
                ScalarType.STRING -> Types.VARCHAR
                ScalarType.BOOLEAN -> Types.BOOLEAN
                ScalarType.DOUBLE -> Types.DOUBLE
                ScalarType.BYTES -> Types.BINARY
                ScalarType.UUID -> Types.OTHER
                ScalarType.DECIMAL -> Types.NUMERIC
                ScalarType.INSTANT -> Types.TIMESTAMP_WITH_TIMEZONE
                ScalarType.DATE -> Types.DATE
                ScalarType.DATETIME -> Types.TIMESTAMP
                ScalarType.JSON -> Types.OTHER
            })
        }
    }

    fun read(rows: ResultSet, index: Int, type: ValueType): Value {
        val raw = rows.getObject(index)
        if (raw == null) {
            if (!type.nullable) throw InvalidResult("NULL returned for a non-nullable column")
            return Value.Null
        }
        fun integer(): Long = when (raw) {
            is Byte -> raw.toLong()
            is Short -> raw.toLong()
            is Int -> raw.toLong()
            is Long -> raw
            else -> throw InvalidResult("Expected an integer storage value")
        }
        return when (type.scalar) {
            ScalarType.LONG -> Value.Int64(integer())
            ScalarType.STRING -> Value.Text(raw as? String ?: throw InvalidResult("Expected a text storage value"))
            ScalarType.BOOLEAN -> if (integerBooleans) Value.Bool(when (integer()) {
                0L -> false
                1L -> true
                else -> throw InvalidResult("Expected a boolean storage value")
            }) else Value.Bool(raw as? Boolean ?: throw InvalidResult("Expected a boolean storage value"))
            ScalarType.DOUBLE -> {
                val number = when (raw) {
                    is Double -> raw
                    is Float -> raw.toDouble()
                    else -> throw InvalidResult("Expected a real storage value")
                }
                if (!number.isFinite()) throw InvalidResult("Expected a finite real storage value")
                Value.Float64(number)
            }
            ScalarType.BYTES -> Value.Bytes(raw as? ByteArray ?: throw InvalidResult("Expected a binary storage value"))
            ScalarType.UUID, ScalarType.DECIMAL, ScalarType.INSTANT, ScalarType.DATE, ScalarType.DATETIME, ScalarType.JSON ->
                throw UnsupportedFeature("native type ${type.scalar} decoder")
        }
    }
}
