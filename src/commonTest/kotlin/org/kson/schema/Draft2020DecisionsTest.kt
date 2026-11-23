package org.kson.schema

import org.kson.parser.messages.MessageType
import org.kson.schema.DecisionTestSupport.allSteps
import org.kson.schema.DecisionTestSupport.condition
import org.kson.schema.DecisionTestSupport.evaluate
import org.kson.schema.DecisionTestSupport.rulesOutBranch
import org.kson.schema.DecisionTestSupport.schema
import org.kson.schema.DecisionTestSupport.value
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** What a Draft 2020-12 schema decides, where a `$ref` applies along with the keywords beside it */
class Draft2020DecisionsTest {
    private fun draft2020(keywords: String): JsonSchema =
        schema($$"{ '$schema': 'https://json-schema.org/draft/2020-12/schema', $$keywords }")

    @Test
    fun aRefThatLeadsBackDecidesNothingWhileTheKeywordsBesideItStillDecide() {
        val schema = draft2020($$"'$ref': '#', minimum: 1")

        assertEquals(Decision.UNDECIDED, condition(schema, value("5")))
        assertFalse(rulesOutBranch(schema, value("5")))
        assertEquals(Decision.NO_MATCH, condition(schema, value("0")))
        assertTrue(rulesOutBranch(schema, value("0")))
        val cycle = evaluate(schema, value("5")).allSteps().filterIsInstance<Ref>().single()
        assertEquals(listOf(MessageType.SCHEMA_REF_CYCLE), cycle.unresolved.map { it.message.type })
    }
}
