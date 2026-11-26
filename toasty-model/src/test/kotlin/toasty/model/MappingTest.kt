package toasty.model

import org.junit.Test
import toasty.core.InvalidStatement
import toasty.core.Value
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

private data class MappedName(val id: Long, val name: String?)

class MappingTest {
    @Test
    fun `mapping captures the chosen labels and decodes each supplied row`() {
        val bounds = mapping<MappedName> {
            val id = long("user_id")
            val name = string("user_name").nullable()
            columns(id, name).mapTo(::MappedName)
        }
        assertEquals(listOf("user_id", "user_name"), bounds.columns.map { it.name })
        assertEquals(MappedName(1, null), bounds.decode(listOf(Value.Int64(1), Value.Null)))
        assertEquals(MappedName(2, "Alice"), bounds.decode(listOf(Value.Int64(2), Value.Text("Alice"))))
    }

    @Test
    fun `mappings for the same domain type still have independent field scopes`() {
        lateinit var projection: Projection<MappingColumns, MappedName>
        mapping<MappedName> {
            columns(long("user_id"), string("user_name").nullable()).mapTo(::MappedName).also { projection = it }
        }
        assertFailsWith<InvalidStatement> { mapping<MappedName> { projection } }
    }
}
