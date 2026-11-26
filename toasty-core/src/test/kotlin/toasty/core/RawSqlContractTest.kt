package toasty.core

import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class RawSqlContractTest {
    @Test
    fun `raw SQL snapshots values and result labels and rejects ambiguous layouts`() {
        val type = ValueType(ScalarType.LONG)
        val parameter = TypedValue(type, Value.Int64(1))
        val params = mutableListOf(parameter)
        val columns = mutableListOf(ResultColumn("total", type))
        val statement = RawSql("SELECT ? AS total", params, columns)
        params.clear()
        columns.clear()
        assertEquals(listOf(parameter), statement.parameters)
        assertEquals(listOf(ResultColumn("total", type)), statement.returning)
        assertFailsWith<InvalidStatement> { RawSql(" ") }
        assertFailsWith<InvalidStatement> { RawSql("SELECT 1\u0000SELECT 2") }
        assertFailsWith<InvalidStatement> { RawSql("SELECT 1", returning = emptyList()) }
        assertFailsWith<InvalidStatement> { RawSql("SELECT 1", returning = listOf(ResultColumn("x", type), ResultColumn("x", type))) }
        assertFailsWith<InvalidStatement> { ResultColumn("", type) }
        assertEquals(null, RawSql("SELECT 1", returning = listOf(ResultColumn(null, type))).returning!!.single().name)
        assertFailsWith<InvalidStatement> { RawSql("SELECT 1, 2", returning = listOf(ResultColumn(null, type), ResultColumn("x", type))) }
    }
}
