package org.kson.schema

import org.kson.uri.UriReference
import org.kson.value.KsonObject
import org.kson.value.KsonValue

/** A draft of JSON Schema: how its spelling of a schema object becomes keywords */
internal interface Draft {
    /** The properties of [schema] that apply.  A value that is no object has none. */
    fun keywordsOf(schema: KsonValue): Map<String, KsonValue>

    /**
     * The schema read from [schemaObject], the value at [place] among [indexedDocuments], whose base URI is
     * [baseUri].  Its keywords are read from the properties that apply ([keywordsOf]).
     */
    fun read(
        place: SchemaPlace,
        schemaObject: KsonObject,
        baseUri: UriReference,
        indexedDocuments: IndexedSchemaDocuments
    ): JsonObjectSchema

    /**
     * The JSON Pointer tokens from [schema] to each of its subschemas, under the properties that apply
     * ([keywordsOf]).  A value that is no object has none.
     */
    fun subschemaPaths(schema: KsonValue): List<List<String>>
}
