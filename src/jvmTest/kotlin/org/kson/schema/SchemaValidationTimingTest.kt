package org.kson.schema

import org.kson.KsonCore
import org.kson.parser.LoggedMessage
import org.kson.parser.MessageSink
import org.kson.value.KsonValue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.measureTime

/**
 * Checks how the time to validate a chain of nested objects grows with its depth, against recursive schemas that could
 * apply themselves to each child more than once: through two `anyOf` branches, through `then` and `else`, or through a
 * keyword beside a `type` the value fails.  The test divides the time for one depth by the time for another on the
 * same machine, which cancels out how fast the machine is overall.
 */
class SchemaValidationTimingTest {
    private val recursing = $$"""{ "properties": { "child": { "$ref": "#" } } }"""

    private val schemasByShape = mapOf(
        "two anyOf branches" to """{ "anyOf": [$recursing, $recursing] }""",
        "then and else" to """{ "if": { "required": ["leaf"] }, "then": $recursing, "else": $recursing }""",
        "a keyword beside a failed type" to """{ "oneOf": [$recursing, { "type": "array", "allOf": [$recursing] }] }"""
    )

    private fun value(source: String): KsonValue = assertNotNull(KsonCore.parseToAst(source).ksonValue, source)

    private fun compile(source: String): JsonSchema =
        assertNotNull(SchemaParser.parseSchemaRoot(IndexedSchemaDocuments(SchemaDocument(value(source))), MessageSink()))

    /** Objects nested [depth] deep around [leaf], each the `child` of the one around it */
    private fun chain(depth: Int, leaf: String = "{}"): KsonValue =
        value((1..depth).fold(leaf) { inner, _ -> """{ "child": $inner }""" })

    private fun validate(schema: JsonSchema, document: KsonValue): List<LoggedMessage> =
        MessageSink().also { schema.validate(document, it) }.loggedMessages()

    /** The quickest of five times to validate a chain [depth] deep around [leaf] twenty times, once warmed up */
    private fun timeToValidate(schema: JsonSchema, depth: Int, leaf: String = "{}"): Duration {
        val document = chain(depth, leaf)
        repeat(3) { validate(schema, document) }
        return (1..5).minOf { measureTime { repeat(20) { validate(schema, document) } } }
    }

    @Test
    fun validatingTakesTimeInProportionToTheDepthOfTheDocument() {
        for ((shape, source) in schemasByShape) {
            val schema = compile(source)
            assertEquals(emptyList(), validate(schema, chain(16)), shape)

            val growth = timeToValidate(schema, 16) / timeToValidate(schema, 8)

            assertTrue(growth < 16, "through $shape, twice the depth took $growth times as long")
        }
    }

    /**
     * At every level an `if` holds only because `kind` is absent, so its errors are reported as an undecided `if`'s:
     * what `then` finds in the levels below is reported once, and saying what `else` requires reports nothing below
     */
    @Test
    fun reportingAnUndecidedIfTakesTimeInProportionToTheDepthOfTheDocument() {
        val undecided = $$""""properties": { "kind": { "enum": ["a", "b"] } }, "if": { "properties": { "kind": { "const": "a" } } }"""
        val shapes = mapOf(
            "then failing only below" to
                $$"""{ $$undecided, "then": { "properties": { "child": { "$ref": "#" }, "leaf": { "type": "string" } } } }""",
            "then failing itself, and else" to
                $$"""{ $$undecided, "then": { "required": ["x"], "properties": { "child": { "$ref": "#" } } }, "else": $$recursing }"""
        )
        val leaf = """{ "leaf": 1 }"""
        for ((shape, source) in shapes) {
            val schema = compile(source)
            assertTrue(validate(schema, chain(16, leaf)).isNotEmpty(), shape)

            val growth = timeToValidate(schema, 16, leaf) / timeToValidate(schema, 8, leaf)

            assertTrue(growth < 16, "through $shape, twice the depth took $growth times as long")
        }
    }
}
