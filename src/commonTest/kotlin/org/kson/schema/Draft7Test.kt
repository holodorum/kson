package org.kson.schema

import org.kson.KsonCore
import kotlin.test.Test
import org.kson.schema.keywords.Not
import org.kson.value.KsonObject
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull

class Draft7Test {
    private fun value(schema: String) = assertNotNull(KsonCore.parseToAst(schema).ksonValue)

    private fun paths(schema: String) = Draft7.subschemaPaths(value(schema)).map { it.joinToString("/") }

    @Test
    fun aReaderCanReadASubschemaOnlyAtAPathItDeclares() {
        val undeclared = KeywordReader { reading -> listOf(Not(reading.subschema("not"))) }
        val schema = value("not: {}") as KsonObject
        val indexedDocuments = IndexedSchemaDocuments(SchemaDocument(schema))
        val reading = SchemaReading(indexedDocuments.rootPlace, schema, indexedDocuments.rootBaseUri, indexedDocuments)

        assertFailsWith<IllegalStateException> { reading.read(listOf(undeclared)) }
    }

    @Test
    fun subschemaPathsComeInTheOrderOfTheSchemasKeywords() {
        assertEquals(
            listOf("not", "items", "allOf/0", "allOf/1", "properties/b", "properties/a", "if"),
            paths("{ not: {}, items: {}, allOf: [{}, {}], properties: { b: {}, a: {} }, if: {} }")
        )
        assertEquals(
            listOf("definitions/d", "additionalProperties", "contains", "propertyNames"),
            paths("{ definitions: { d: {} }, additionalProperties: {}, contains: {}, propertyNames: {} }")
        )
    }

    @Test
    fun aValueUnderASubschemaKeywordIsASubschemaEvenWhereNoKeywordIsReadFromIt() {
        assertEquals(
            listOf("then", "else", "additionalItems", "patternProperties/*", "not"),
            paths("{ then: {}, else: {}, additionalItems: {}, patternProperties: { '*': {} }, not: 42 }")
        )
    }

    @Test
    fun aListOfPropertyNamesUnderDependenciesIsNoSubschema() {
        assertEquals(listOf("dependencies/a"), paths("dependencies: { a: {}, b: [a] }"))
    }

    @Test
    fun aSchemaWithAStringRefHasNoSubschemas() {
        assertEquals(emptyList(), paths($$"{ '$ref': '#', properties: { a: {} } }"))
        assertEquals(listOf("properties/a"), paths($$"{ '$ref': 42, properties: { a: {} } }"))
    }
}
