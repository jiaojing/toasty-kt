package toasty.model

import org.junit.Test
import toasty.core.InvalidSchema
import toasty.core.ScalarType
import toasty.core.Value
import toasty.core.ValueType
import kotlin.test.*

@JvmInline private value class ConvertedId(val value: Long)
@JvmInline private value class Code(val value: String)
@JvmInline private value class WrappedCode(val code: Code)

private class ConvertibleTable : Table<ConvertedId>("transform_declarations") {
    val originalId = long("id", key = true, auto = true)
    val id = originalId.transform(encode = ConvertedId::value, decode = ::ConvertedId)
    val code = string("code", unique = true)
    fun <T, D> convert(field: Path<ConvertedId, T>, encode: (D) -> T, decode: (T) -> D): Path<ConvertedId, D> =
        field.transform(encode, decode)
    fun convertField(field: Field<ConvertedId, String>) = field.transform(encode = Code::value, decode = ::Code)
    fun optional(field: Path<ConvertedId, WrappedCode>) = field.nullable()
    override fun decode(row: Row<ConvertedId>) = row[id]
}

private class ConvertibleLayout : Columns<ConvertibleLayout>() {
    val code = string("code")
    val count = long("count")
    fun convert(field: Field<ConvertibleLayout, String> = code): Field<ConvertibleLayout, Code> =
        field.transform(encode = Code::value, decode = ::Code)
}

class TransformDeclarationTest {
    @Test
    fun `chained transforms preserve physical order storage constraints and the final field type`() {
        val table = ConvertibleTable()
        val code = table.convert(table.code, Code::value, ::Code)
        val wrapped = table.convert(code, WrappedCode::code, ::WrappedCode)
        val optional: Path<ConvertedId, WrappedCode?> = table.optional(wrapped)
        val columns = table.definition.columns
        assertEquals(listOf("id", "code"), columns.map { it.id.name })
        assertEquals(ValueType(ScalarType.LONG), columns.first().type)
        assertTrue(columns.first().primaryKey && columns.first().autoIncrement)
        assertEquals(ValueType(ScalarType.STRING, nullable = true), columns.last().type)
        assertTrue(columns.last().unique)
        assertEquals(Value.Text("dev"), optional.codec.encode(WrappedCode(Code("dev"))))
        assertEquals(WrappedCode(Code("dev")), rowMapper(optional) { it[optional] }.decode(listOf(Value.Text("dev"))))
        assertNull(optional.codec.decode(Value.Null))
        assertEquals(ConvertedId(7), table.id.codec.decode(Value.Int64(7)))
        assertFailsWith<InvalidSchema> { table.originalId.codec }
        assertFailsWith<InvalidSchema> { table.code eq "stale" }
        assertFailsWith<InvalidSchema> { code.codec }
        assertFailsWith<InvalidSchema> { rowMapper(wrapped) { it[wrapped] } }
    }

    @Test
    fun `schema and captured projections reject later conversions without damaging existing declarations`() {
        val freeze: List<(ConvertibleTable) -> Unit> = listOf(
            { it.definition },
            { it.select() },
            { rowMapper(it.code) { row -> row[it.code] } },
            { it.code.map(String::length) },
            { it.code.alias("alias") },
            { it.code.count() },
            { it.code.min() },
        )
        for (use in freeze) {
            val table = ConvertibleTable()
            use(table)
            assertFailsWith<InvalidSchema> { table.convert(table.code, Code::value, ::Code) }
            assertEquals(Value.Text("original"), table.code.codec.encode("original"))
            assertEquals(ValueType(ScalarType.STRING), table.definition.columns.last().type)
        }
    }

    @Test
    fun `foreign and computed fields cannot replace a physical declaration`() {
        val table = ConvertibleTable()
        val other = ConvertibleTable()
        assertFailsWith<InvalidSchema> { table.convert(other.code, Code::value, ::Code) }
        assertEquals(Value.Text("other"), other.code.codec.encode("other"))
        val converted = table.convert(table.code, Code::value, ::Code)
        assertEquals(Code("own"), converted.codec.decode(Value.Text("own")))
        val computed = other.code.alias("alias")
        assertFailsWith<InvalidSchema> { other.convertField(computed) }
        assertEquals(ValueType(ScalarType.STRING), other.definition.columns.last().type)
    }

    @Test
    fun `logical layouts and mappings retain field positions and freeze the captured conversions`() {
        val layout = ConvertibleLayout()
        val code: Field<ConvertibleLayout, Code> = layout.convert()
        val mapper = layout.mapper { it[code] to it[layout.count] }
        assertEquals(listOf("code", "count"), mapper.columns.map { it.name })
        assertEquals(Code("dev") to 2L, mapper.decode(listOf(Value.Text("dev"), Value.Int64(2))))
        assertFailsWith<InvalidSchema> { layout.code.codec }
        assertFailsWith<InvalidSchema> { layout.convert() }
        val used = ConvertibleLayout()
        used.mapper { it[used.code] }
        assertFailsWith<InvalidSchema> { used.convert() }
        assertEquals("unchanged", used.code.codec.decode(Value.Text("unchanged")))
        val mapping = mapping<Code> {
            string("code").transform(encode = Code::value, decode = ::Code)
        }
        assertEquals(Code("mapped"), mapping.decode(listOf(Value.Text("mapped"))))
    }

    @Test
    fun `nullable composition preserves callback scope and conversion failures are not wrapped`() {
        var encodes = 0
        var decodes = 0
        val layout = object : Columns<Code>() {
            val first = string("first").transform(
                encode = { value: Code -> encodes++; value.value },
                decode = { value -> decodes++; Code(value) },
            ).nullable()
            val second = string("second").nullable().transform(
                encode = { value: Code -> value.value.takeUnless { it == "absent" } },
                decode = { value -> Code(value ?: "absent") },
            )
        }
        assertEquals(0, encodes)
        assertEquals(0, decodes)
        assertEquals(Value.Null, layout.first.codec.encode(null))
        assertNull(layout.first.codec.decode(Value.Null))
        assertEquals(0, encodes)
        assertEquals(0, decodes)
        assertEquals(Code("dev"), layout.first.codec.decode(layout.first.codec.encode(Code("dev"))))
        assertEquals(1, encodes)
        assertEquals(1, decodes)
        assertEquals(Code("absent"), layout.second.codec.decode(Value.Null))
        assertEquals(Value.Null, layout.second.codec.encode(Code("absent")))
        assertTrue(layout.first.codec.type.nullable && layout.second.codec.type.nullable)
        val failure = IllegalArgumentException("conversion")
        val rejected = mapping<Code> {
            val code = string("code").transform<String, Code>(encode = { throw failure }, decode = { throw failure })
            assertSame(failure, assertFailsWith<IllegalArgumentException> { code.codec.encode(Code("bad")) })
            code
        }
        assertSame(failure, assertFailsWith<IllegalArgumentException> { rejected.decode(listOf(Value.Text("bad"))) })
    }
}
