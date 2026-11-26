package toasty.sqlite

import toasty.core.InvalidStatement

/** SQLite lexical boundaries only. The database validates SQL syntax and expression semantics. */
internal fun validateSqliteStatement(text: String, batch: Boolean = false) {
    var offset = 0
    var keyword: String? = null
    var ended = false
    while (offset < text.length) {
        val ch = text[offset]
        when {
            ch.isWhitespace() || ch == '\uFEFF' -> offset++
            text.startsWith("--", offset) -> {
                offset = text.indexOf('\n', offset + 2).let { if (it < 0) text.length else it + 1 }
            }
            text.startsWith("/*", offset) -> {
                val end = text.indexOf("*/", offset + 2)
                // SQLite also permits a C-style comment to run to end of input.
                offset = if (end < 0) text.length else end + 2
            }
            ended -> throw InvalidStatement("Only one SQL statement is supported")
            ch == ';' -> { ended = true; offset++ }
            keyword == null -> {
                val start = offset
                while (offset < text.length && text[offset].isLetter()) offset++
                keyword = text.substring(start, offset).uppercase()
                if (keyword !in setOf("SELECT", "WITH", "INSERT", "UPDATE", "DELETE", "REPLACE")) {
                    throw InvalidStatement("Raw SQL supports queries and DML; use the transaction API for transaction control")
                }
                if (batch && keyword !in setOf("INSERT", "UPDATE", "DELETE", "REPLACE")) {
                    throw InvalidStatement("Batch SQL requires INSERT/UPDATE/DELETE/REPLACE without RETURNING")
                }
            }
            ch == '\'' || ch == '"' || ch == '`' || ch == '[' -> {
                val close = if (ch == '[') ']' else ch
                offset++
                var closed = false
                while (offset < text.length) {
                    if (text[offset++] == close) {
                        if (ch != '[' && offset < text.length && text[offset] == close) offset++ else {
                            closed = true
                            break
                        }
                    }
                }
                if (!closed) throw InvalidStatement("Unterminated SQL quote")
            }
            ch.isLetter() || ch == '_' -> {
                val start = offset++
                while (offset < text.length && (text[offset].isLetterOrDigit() || text[offset] == '_')) offset++
                if (batch && text.substring(start, offset).equals("RETURNING", ignoreCase = true)) {
                    throw InvalidStatement("Batch SQL does not support RETURNING")
                }
            }
            else -> offset++
        }
    }
    if (keyword == null) throw InvalidStatement("SQL must contain a query or DML statement")
}
