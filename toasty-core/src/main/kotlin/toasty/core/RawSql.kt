package toasty.core

/** A result label and storage type. Null label denotes a single positional scalar. */
data class ResultColumn(val name: String?, val type: ValueType) {
    init {
        if (name != null && (name.isBlank() || '\u0000' in name)) throw InvalidStatement("Invalid result column name")
    }
}

/** Native SQL. Null returning means affected-row count; otherwise rows use the declared labels. */
class RawSql(text: String, parameters: List<TypedValue> = emptyList(), returning: List<ResultColumn>? = null) {
    val text: String = text.also { if (it.isBlank() || '\u0000' in it) throw InvalidStatement("Invalid SQL text") }
    val parameters: List<TypedValue> = parameters.toList()
    val returning: List<ResultColumn>? = returning?.toList()?.also { columns ->
        if (columns.isEmpty()) throw InvalidStatement("A SQL result requires columns")
        if (columns.any { it.name == null } && columns.size != 1) throw InvalidStatement("A scalar SQL result requires exactly one column")
        if (columns.map { it.name }.distinct().size != columns.size) throw InvalidStatement("Duplicate result column")
    }
}
