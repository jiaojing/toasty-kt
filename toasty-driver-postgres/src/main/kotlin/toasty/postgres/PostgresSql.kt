package toasty.postgres

import toasty.core.InvalidStatement

private val dollarTag = Regex("\\$(?:[\\p{L}_][\\p{L}\\p{N}_]*)?\\$")

/** PostgreSQL lexical boundaries; SQL grammar/type checking remains the server's responsibility. */
internal fun validatePostgresStatement(text: String, batch: Boolean = false) {
    var offset = 0
    var keyword: String? = null
    var ended = false
    while (offset < text.length) {
        val ch = text[offset]
        when {
            ch.isWhitespace() || ch == '\uFEFF' -> offset++
            text.startsWith("--", offset) -> offset = text.indexOf('\n', offset + 2).let { if (it < 0) text.length else it + 1 }
            text.startsWith("/*", offset) -> {
                offset += 2
                var depth = 1
                while (offset < text.length && depth > 0) {
                    when {
                        text.startsWith("/*", offset) -> { depth++; offset += 2 }
                        text.startsWith("*/", offset) -> { depth--; offset += 2 }
                        else -> offset++
                    }
                }
                if (depth != 0) throw InvalidStatement("Unterminated PostgreSQL comment")
            }
            ended -> throw InvalidStatement("Only one SQL statement is supported")
            ch == ';' -> { ended = true; offset++ }
            keyword == null -> {
                val start = offset
                while (offset < text.length && text[offset].isLetter()) offset++
                keyword = text.substring(start, offset).uppercase()
                if (keyword !in setOf("SELECT", "WITH", "INSERT", "UPDATE", "DELETE")) throw InvalidStatement("Raw SQL supports queries and DML; use the transaction API for transaction control")
                if (batch && keyword !in setOf("INSERT", "UPDATE", "DELETE")) throw InvalidStatement("Batch SQL requires INSERT/UPDATE/DELETE without RETURNING")
            }
            ch == '$' && dollarTag.find(text, offset)?.range?.first == offset -> {
                val tag = dollarTag.find(text, offset)!!.value
                val end = text.indexOf(tag, offset + tag.length)
                if (end < 0) throw InvalidStatement("Unterminated PostgreSQL dollar quote")
                offset = end + tag.length
            }
            ch == '\'' || ch == '"' || ((ch == 'e' || ch == 'E') && text.getOrNull(offset + 1) == '\'') -> {
                val escaped = ch == 'e' || ch == 'E'
                if (escaped) offset++
                val close = text[offset++]
                var closed = false
                while (offset < text.length) {
                    val next = text[offset++]
                    if (escaped && next == '\\') {
                        if (offset < text.length) offset++
                    } else if (next == close) {
                        if (offset < text.length && text[offset] == close) offset++ else { closed = true; break }
                    }
                }
                if (!closed) throw InvalidStatement("Unterminated PostgreSQL quote")
            }
            ch.isLetter() || ch == '_' -> {
                val start = offset++
                while (offset < text.length && (text[offset].isLetterOrDigit() || text[offset] == '_' || text[offset] == '$')) offset++
                if (batch && text.substring(start, offset).equals("RETURNING", true)) throw InvalidStatement("Batch SQL does not support RETURNING")
            }
            else -> offset++
        }
    }
    if (keyword == null) throw InvalidStatement("SQL must contain a query or DML statement")
}
