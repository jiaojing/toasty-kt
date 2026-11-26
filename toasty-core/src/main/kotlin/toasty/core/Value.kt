package toasty.core

enum class ScalarType { LONG, STRING, BOOLEAN, DOUBLE, BYTES, UUID, DECIMAL, INSTANT, DATE, DATETIME, JSON }

data class ValueType(val scalar: ScalarType, val nullable: Boolean = false) {
    fun accepts(value: Value): Boolean = when (value) {
        Value.Null -> nullable
        is Value.Int64 -> scalar == ScalarType.LONG
        is Value.Text -> scalar == ScalarType.STRING
        is Value.Bool -> scalar == ScalarType.BOOLEAN
        is Value.Float64 -> scalar == ScalarType.DOUBLE
        is Value.Bytes -> scalar == ScalarType.BYTES
        is Value.Uuid -> scalar == ScalarType.UUID
        is Value.Decimal -> scalar == ScalarType.DECIMAL
        is Value.Instant -> scalar == ScalarType.INSTANT
        is Value.Date -> scalar == ScalarType.DATE
        is Value.DateTime -> scalar == ScalarType.DATETIME
        is Value.Json -> scalar == ScalarType.JSON
    }
}

sealed interface Value {
    data class Int64(val value: Long) : Value
    data class Text(val value: String) : Value
    data class Bool(val value: Boolean) : Value
    data class Uuid(val value: java.util.UUID) : Value
    data class Decimal(val value: java.math.BigDecimal) : Value
    data class Instant(val value: java.time.Instant) : Value
    data class Date(val value: java.time.LocalDate) : Value
    data class DateTime(val value: java.time.LocalDateTime) : Value
    /** JSON transport text; syntax is validated by the application serializer or database. */
    data class Json(val value: String) : Value
    data class Float64(val value: Double) : Value {
        init { require(value.isFinite()) { "SQL Double must be finite" } }
    }
    class Bytes(value: ByteArray) : Value {
        private val bytes = value.copyOf()
        val value: ByteArray get() = bytes.copyOf()
        override fun equals(other: Any?): Boolean = other is Bytes && bytes.contentEquals(other.bytes)
        override fun hashCode(): Int = bytes.contentHashCode()
        override fun toString(): String = "Bytes(size=${bytes.size})"
    }
    data object Null : Value
}

data class TypedValue(val type: ValueType, val value: Value) {
    init {
        require(type.accepts(value)) { "Value does not conform to its declared type" }
    }
}

class RowShape(columns: List<ValueType>) {
    val columns: List<ValueType> = columns.toList()

    fun validate(row: List<Value>) {
        if (row.size != columns.size || columns.indices.any { !columns[it].accepts(row[it]) }) {
            throw InvalidResult("Returned row does not conform to the expected shape")
        }
    }
}

sealed interface ExecResponse {
    class Rows(val shape: RowShape, rows: List<List<Value>>) : ExecResponse {
        val rows: List<List<Value>> = rows.map { it.toList().also(shape::validate) }
    }

    data class Affected(val count: Long) : ExecResponse {
        init { require(count >= 0) }
    }

    data object Completed : ExecResponse
    data class Batch(val result: BatchResult) : ExecResponse
}
