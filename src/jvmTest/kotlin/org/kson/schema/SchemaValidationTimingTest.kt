package org.kson.schema

import org.kson.KsonCore
import org.kson.parser.LoggedMessage
import org.kson.parser.MessageSink
import org.kson.validation.ValidationMode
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

    /** Objects nested [depth] deep, each the `child` of the one around it */
    private fun chain(depth: Int): KsonValue = value((1..depth).fold("{}") { inner, _ -> """{ "child": $inner }""" })

    private fun validate(schema: JsonSchema, document: KsonValue): List<LoggedMessage> =
        MessageSink().also { SchemaEvaluator.evaluate(schema, document).report(it, ValidationMode.FULL) }.loggedMessages()

    /** The quickest of five times to validate a chain [depth] deep twenty times, once warmed up */
    private fun timeToValidate(schema: JsonSchema, depth: Int): Duration {
        val document = chain(depth)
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
}
