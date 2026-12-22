package org.kson.schema

import org.kson.KsonCore
import org.kson.value.KsonObject
import org.kson.value.navigation.json_pointer.ReferenceToken
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

class DraftTest {
    private val value = assertNotNull(KsonCore.parseToAst($$"""
        '$defs': { a: {} }
        definitions: { a: {} }
        items: [{}, {}]
        prefixItems: [{}, {}]
        additionalItems: {}
        contains: {}
        properties: { a: {}, b: {} }
        patternProperties: { a: {}, '*': {} }
        additionalProperties: {}
        allOf: [{}, {}]
        anyOf: [{}, {}]
        oneOf: [{}, {}]
        not: {}
        if: {}
        then: {}
        else: {}
        dependencies: { a: {}, b: [c], d: {} }
        dependentSchemas: { a: {}, b: {} }
        propertyNames: {}
    """.trimIndent()).ksonValue) as KsonObject

    /** A lookup that finds only broken schemas, and records where it was asked for them */
    private inner class BrokenSchemas : SchemaLookup {
        val paths = mutableListOf<List<ReferenceToken>>()

        override fun subschema(path: List<ReferenceToken>) = NotASchema.Unreadable(value).also { paths += path }
        override fun schemaNamedBy(ref: String) = SchemaResolution.Failed(RefResolution.NotFound)
    }

    @Test
    fun aDraftReadsEverySubschemaItLocatesEvenWhenAllAreBroken() {
        for (draft in listOf(Draft7, Draft202012)) {
            val located = draft.schemaValue(value).subschemaPaths
            val brokenSchemas = BrokenSchemas()
            draft.read(value, brokenSchemas)

            assertEquals(located, brokenSchemas.paths, draft.uri.toString())
        }
    }
}
