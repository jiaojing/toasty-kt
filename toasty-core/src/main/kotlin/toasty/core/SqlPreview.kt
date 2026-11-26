package toasty.core

/** SQL description only: no connection, statement handle, or interpolated executable values. */
class SqlPreview(
    val text: String,
    parameterSets: List<List<TypedValue>>,
    resultColumns: List<ResultColumn> = emptyList(),
) {
    val parameterSets = parameterSets.map { it.toList() }
    val resultColumns = resultColumns.toList()
    override fun toString(): String =
        "SqlPreview(sql=$text, parameterTypes=${parameterSets.map { row -> row.map { it.type } }}, resultColumns=$resultColumns)"
}
