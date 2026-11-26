package toasty.model

import org.junit.Test
import toasty.core.InvalidResult
import toasty.core.InvalidSchema
import toasty.core.InvalidStatement
import toasty.core.Value
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

@JvmInline private value class StatsUserId(val value: Long)
private val statsUserIds = LongCodec.transform(encode = StatsUserId::value, decode = ::StatsUserId)

private class Stats : Columns<Stats>() {
    val id = column("user_id", statsUserIds)
    val name = string("user_name")
    val count = long("todo_count")
    val note = string("note").nullable()
    val enabled = boolean("enabled")
}

private data class StatsValue(val id: StatsUserId, val name: String, val count: Long, val note: String?, val enabled: Boolean)

private class EditableColumns : Columns<EditableColumns>() {
    fun add(name: String): Field<EditableColumns, Long> = long(name)
}

class ColumnsTest {
    private val values = listOf(Value.Int64(1), Value.Text("Alice"), Value.Int64(3), Value.Null, Value.Bool(true))

    @Test
    fun `result aliases and domain nullable codecs use the same row mapper without a table`() {
        val stats = Stats()
        val mapper = stats.mapper { row ->
            StatsValue(row[stats.id], row[stats.name], row[stats.count], row[stats.note], row[stats.enabled])
        }
        assertEquals(StatsValue(StatsUserId(1), "Alice", 3, null, true), mapper.decode(values))
        assertEquals(listOf("user_id", "user_name", "todo_count", "note", "enabled"), mapper.columns.map { it.name })
        val selected = rowMapper(stats.name, stats.id) { row -> row[stats.name] to row[stats.id] }
        assertEquals("Alice" to StatsUserId(1), selected.decode(listOf(Value.Text("Alice"), Value.Int64(1))))
        assertEquals("Alice:3", projection(stats.name, stats.count) { name, count -> "$name:$count" }
            .decode(listOf(Value.Text("Alice"), Value.Int64(3))))
        val identifier = columns(stats.id).mapTo(StatsUserId::value)
        assertEquals(1L, identifier.decode(listOf(Value.Int64(1))))
        val summary = columns(stats.id, stats.name, stats.note).mapTo(::Triple)
        assertEquals(
            Triple(StatsUserId(1), "Alice", null),
            summary.decode(listOf(Value.Int64(1), Value.Text("Alice"), Value.Null)),
        )
    }

    @Test
    fun `same layout type does not allow reading or combining fields from another instance`() {
        val first = Stats()
        val second = Stats()
        assertFailsWith<InvalidStatement> { rowMapper(first.id, second.name) { it[first.id] } }
        assertFailsWith<InvalidStatement> { first.mapper { it[second.id] }.decode(values) }
        assertFailsWith<InvalidResult> { rowMapper(first.id) { it[first.name] }.decode(listOf(Value.Int64(1))) }
    }

    @Test
    fun `row width and codecs reject missing invalid and null values`() {
        val columns = Stats()
        var called = false
        val mapper = columns.mapper { row -> called = true; row[columns.count] }
        assertFailsWith<InvalidResult> { mapper.decode(emptyList()) }
        assertEquals(false, called)
        assertFailsWith<InvalidResult> { mapper.decode(values.toMutableList().apply { this[2] = Value.Null }) }
        assertFailsWith<InvalidResult> { mapper.decode(values.toMutableList().apply { this[2] = Value.Text("3") }) }
        assertFailsWith<InvalidStatement> { rowMapper(columns.id, columns.id) { it[columns.id] } }
    }

    @Test
    fun `declarations reject invalid names and duplicates and freeze on complete mapping`() {
        val columns = EditableColumns()
        assertFailsWith<InvalidStatement> { columns.mapper { 0 } }
        for (name in listOf("", " ", "bad\u0000name")) {
            assertFailsWith<InvalidSchema> { columns.add(name) }
        }
        val total = columns.add("total")
        assertFailsWith<InvalidSchema> { columns.add("total") }
        val mapper = columns.mapper { it[total] }
        assertEquals(3, mapper.decode(listOf(Value.Int64(3))))
        val failure = assertFailsWith<InvalidSchema> { columns.add("late") }
        assertTrue("frozen" in failure.message.orEmpty())
        assertEquals(4, mapper.decode(listOf(Value.Int64(4))))
    }
}
