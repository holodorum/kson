package org.kson.schema

import org.kson.KsonCore
import org.kson.parser.MessageSink
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.measureTime

/**
 * Checks how the time to index and parse a schema grows with its number of pointer `$ref`s.  The test divides the
 * time for one size by the time for another on the same machine, which cancels out how fast the machine is overall.
 * It times the smaller size first, so the JIT warming up as the test runs can only make the growth look smaller.
 *
 * TODO: This is not a reliable timing test.  It would probably benefit from being replaced by a benchmark test.
 */
class SchemaParseTimingTest {
    /** A schema of [count] properties, each a JSON Pointer `$ref` to its own definition */
    private fun schemaOfPointerRefs(count: Int): String {
        val properties = (0 until count).joinToString(",") { "\"p$it\": {\"\$ref\": \"#/definitions/d$it\"}" }
        val definitions = (0 until count).joinToString(",") { "\"d$it\": {\"type\": \"object\"}" }
        return "{\"properties\": {$properties}, \"definitions\": {$definitions}}"
    }

    /** The quickest of five times to index and parse a schema of [count] pointer `$ref`s, once warmed up */
    private fun timeToIndexAndParse(count: Int): Duration {
        val root = assertNotNull(KsonCore.parseToAst(schemaOfPointerRefs(count)).ksonValue)
        fun indexAndParse() =
            assertNotNull(SchemaParser.parseSchemaRoot(IndexedSchemaDocuments(SchemaDocument(root)), MessageSink()))
        repeat(3) { indexAndParse() }
        return (1..5).minOf { measureTime { indexAndParse() } }
    }

    @Test
    fun indexingAndParsingTakeTimeInProportionToThePointerRefs() {
        val smallerTime = timeToIndexAndParse(1000)
        val growth = timeToIndexAndParse(8000) / smallerTime

        assertTrue(growth < 24, "eight times the pointer `\$ref`s took $growth times as long")
    }
}
