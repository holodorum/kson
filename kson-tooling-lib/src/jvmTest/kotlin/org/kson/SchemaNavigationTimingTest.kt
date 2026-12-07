package org.kson

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.measureTime

/**
 * Checks how the time to complete a new key grows with the number of properties in the schema.  The test divides the
 * time for one size by the time for another on the same machine, which cancels out how fast the machine is overall.
 *
 * TODO: This is not a reliable timing test.  It would probably benefit from being replaced by a benchmark test.
 */
class SchemaNavigationTimingTest : SchemaCompletionTest {
    /** A schema of [count] properties, each a `$ref` to its own definition */
    private fun schemaOfRefProperties(count: Int): String {
        val properties = (0 until count).joinToString(",") { "\"p$it\": {\"\$ref\": \"#/definitions/d$it\"}" }
        val definitions = (0 until count).joinToString(",") {
            "\"d$it\": {\"type\": \"object\", \"properties\": {\"q\": {\"minimum\": 1}}}"
        }
        return "{\"type\": \"object\", \"properties\": {$properties}, \"definitions\": {$definitions}}"
    }

    /** The quickest of three completions of a new key in a schema of [count] `$ref` properties, once warmed up */
    private fun timeToComplete(count: Int): Duration {
        val schema = schemaOfRefProperties(count)
        repeat(3) { assertEquals(count, getCompletionsAtCaret(schema, "{\n  <caret>\n}")?.size) }
        return (1..3).minOf { measureTime { getCompletionsAtCaret(schema, "{\n  <caret>\n}") } }
    }

    @Test
    fun completingANewKeyTakesTimeInProportionToTheProperties() {
        val smallerTime = timeToComplete(1000)
        val growth = timeToComplete(8000) / smallerTime

        assertTrue(growth < 24, "eight times the properties took $growth times as long")
    }
}
