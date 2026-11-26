package org.kson.schema

import org.kson.parser.messages.MessageType
import org.kson.schema.DecisionTestSupport.allSteps
import org.kson.schema.DecisionTestSupport.condition
import org.kson.schema.DecisionTestSupport.evaluate
import org.kson.schema.DecisionTestSupport.locationOf
import org.kson.schema.DecisionTestSupport.rulesOutBranch
import org.kson.schema.DecisionTestSupport.schema
import org.kson.schema.DecisionTestSupport.value
import org.kson.value.KsonList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** What a Draft 2020-12 schema decides, where a `$ref` applies along with the keywords beside it */
class Draft2020DecisionsTest {
    private fun draft2020(keywords: String): JsonSchema =
        schema($$"{ '$schema': 'https://json-schema.org/draft/2020-12/schema', $$keywords }")

    @Test
    fun aRefDecidesAlongWithTheKeywordsBesideIt() {
        val schema = draft2020(
            $$"""
                '$defs': { Pet: { properties: { kind: { const: dog } } } },
                '$ref': '#/$defs/Pet',
                properties: { name: { type: string } },
                required: [name]
            """
        )

        assertEquals(
            listOf(Ref::class, Properties::class, Asserted::class),
            evaluate(schema, value("kind: dog")).steps.map { it::class }
        )
        assertEquals(Decision.MATCH, condition(schema, value("{ kind: dog, name: Rex }")))
        assertEquals(Decision.UNDECIDED, condition(schema, value("kind: dog")))
        assertFalse(rulesOutBranch(schema, value("kind: dog")))
        for (contradiction in listOf("{ kind: cat, name: Rex }", "{ kind: dog, name: 5 }")) {
            assertEquals(Decision.NO_MATCH, condition(schema, value(contradiction)), contradiction)
            assertTrue(rulesOutBranch(schema, value(contradiction)), contradiction)
        }
        val typingTheKind = value("{ kind: ca, name: Rex }")
        assertEquals(Decision.UNDECIDED, condition(schema, typingTheKind, locationOf("kind", typingTheKind)))
    }

    @Test
    fun aRefBesideAOneOfDecidesAlongWithTheBranchesItsPinsLeaveOpen() {
        val schema = draft2020(
            $$"""
                '$defs': { Named: { properties: { name: { type: string } }, required: [name] } },
                '$ref': '#/$defs/Named',
                oneOf: [
                    { properties: { kind: { const: circle }, radius: { type: number } } },
                    { properties: { kind: { const: square }, side: { type: number } } }
                ]
            """
        )
        val unnamedCircle = evaluate(schema, value("{ kind: circle, radius: 1 }"))
        val (ref, union) = unnamedCircle.steps

        assertEquals(Decision.UNDECIDED, assertIs<Ref>(ref).decision(Question.CONDITION, unnamedCircle))
        assertEquals(Decision.MATCH, assertIs<Union>(union).decision(Question.CONDITION, unnamedCircle))
        assertEquals(listOf(0), union.open)
        assertEquals(Decision.UNDECIDED, unnamedCircle.condition)
        assertEquals(Decision.MATCH, condition(schema, value("{ kind: circle, radius: 1, name: c }")))
        // the pin keeps the circle open whatever is wrong in it, but not what is wrong beside the union
        assertFalse(rulesOutBranch(schema, value("{ kind: circle, radius: big, name: c }")))
        assertTrue(rulesOutBranch(schema, value("{ kind: circle, radius: 1, name: 5 }")))
    }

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

    @Test
    fun itemsAppliesOneSchemaToEveryItemAndAwaitsNoItem() {
        val schema = draft2020("items: { const: dog }")

        assertIs<Items>(evaluate(schema, value("[]")).steps.single())
        assertEquals(Decision.MATCH, condition(schema, value("[]")))
        assertEquals(Decision.MATCH, condition(schema, value("[dog, dog]")))
        assertEquals(Decision.NO_MATCH, condition(schema, value("[dog, cat]")))
        assertTrue(rulesOutBranch(schema, value("[dog, cat]")))
        val typingTheSecond = value("[dog, ca]") as KsonList
        assertEquals(Decision.UNDECIDED, condition(schema, typingTheSecond, typingTheSecond.elements.last().location))

        val pets = draft2020($$"items: { '$ref': '#/$defs/Pet' }, '$defs': { Pet: { required: [name] } }")
        assertEquals(Decision.UNDECIDED, condition(pets, value("[{}]")))
        assertFalse(rulesOutBranch(pets, value("[{}]")))
    }
}
