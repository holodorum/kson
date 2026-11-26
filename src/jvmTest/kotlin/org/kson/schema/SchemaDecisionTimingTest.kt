package org.kson.schema

import org.kson.KsonCore
import org.kson.parser.MessageSink
import org.kson.value.KsonValue
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.measureTime

/**
 * Checks how the time to decide about a recursive document grows with its size, against recursive schemas that apply
 * themselves to each child more than once: through two `anyOf` branches, through `then` and `else`, or through a
 * keyword beside a `type` the value fails.  The documents nest objects, one or two in each, and end in empty objects,
 * which leave every level undecided, or in numbers, which decide every level, so that deciding reads both branches or
 * both outcomes.  The test divides the time for one size by the time for another on the same machine, which cancels
 * out how fast the machine is overall.
 */
class SchemaDecisionTimingTest {
    private val shapesByName = mapOf<String, (String) -> String>(
        "two anyOf branches" to { recursing -> """{ "anyOf": [$recursing, $recursing] }""" },
        "then and else" to { recursing -> """{ "if": { "required": ["leaf"] }, "then": $recursing, "else": $recursing }""" },
        "a keyword beside a failed type" to { recursing ->
            """{ "oneOf": [$recursing, { "type": "array", "allOf": [$recursing] }] }"""
        }
    )

    private fun value(source: String): KsonValue = assertNotNull(KsonCore.parseToAst(source).ksonValue, source)

    private fun compile(source: String): JsonSchema =
        assertNotNull(SchemaParser.parseSchemaRoot(IndexedSchemaDocuments(SchemaDocument(value(source))), MessageSink()))

    /** Objects nested [depth] deep, each holding the next under each of [properties], around [leaf] values */
    private fun nested(properties: List<String>, depth: Int, leaf: String): KsonValue =
        value((1..depth).fold(leaf) { inner, _ -> properties.joinToString(prefix = "{ ", postfix = " }") { "\"$it\": $inner" } })

    /** The quickest of five times to evaluate [document] against [schema] and read its [question] twenty times */
    private fun timeToDecide(schema: JsonSchema, document: KsonValue, question: Question): Duration {
        val decide = { SchemaEvaluator().evaluate(schema, document).decision(question) }
        repeat(3) { decide() }
        return (1..5).minOf { measureTime { repeat(20) { decide() } } }
    }

    /**
     * Asserts that deciding about objects nested [large] deep, each holding the next under each of [properties], takes
     * less than [limit] times as long as about those nested [small] deep
     */
    private fun assertGrowthBelow(limit: Double, properties: List<String>, small: Int, large: Int) {
        val recursing = properties.joinToString(prefix = "{ \"properties\": { ", postfix = " } }") {
            "\"$it\": { \"\$ref\": \"#\" }"
        }
        val leavesAndQuestions = listOf("{}", "0").flatMap { leaf -> Question.entries.map { leaf to it } }
        val tooSlow = shapesByName.flatMap { (shape, schemaOf) ->
            val schema = compile(schemaOf(recursing))
            leavesAndQuestions.mapNotNull { (leaf, question) ->
                val growth = timeToDecide(schema, nested(properties, large, leaf), question) /
                    timeToDecide(schema, nested(properties, small, leaf), question)
                "$question, ending in $leaf, through $shape: $growth times as long".takeIf { growth >= limit }
            }
        }
        assertTrue(tooSlow.isEmpty(), "Deciding at depth $large rather than $small:\n" + tooSlow.joinToString("\n"))
    }

    @Test
    fun decidingAboutAChainTakesTimeInProportionToItsDepth() {
        assertGrowthBelow(16.0, listOf("child"), small = 8, large = 16)
    }

    @Test
    fun decidingAboutABinaryTreeTakesTimeInProportionToItsSize() {
        // a tree four levels deeper holds sixteen times as many values
        assertGrowthBelow(16.0 * 4, listOf("left", "right"), small = 4, large = 8)
    }
}
