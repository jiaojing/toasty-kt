package toasty.model

import toasty.core.DbSchema
import toasty.core.InvalidSchema
import toasty.core.TableDef

interface SchemaSource {
    fun schemaId(): String
    fun storageSchema(): TableDef
}

fun schemaOf(vararg sources: SchemaSource): DbSchema {
    if (sources.map { it.schemaId() }.distinct().size != sources.size) throw InvalidSchema("Duplicate schema registration")
    return DbSchema(sources.map { it.storageSchema() })
}
