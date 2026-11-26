package org.kson.schema

import org.kson.parser.messages.MessageType
import org.kson.schema.DecisionTestSupport.allSteps
import org.kson.schema.DecisionTestSupport.condition
import org.kson.schema.DecisionTestSupport.evaluate
import org.kson.schema.DecisionTestSupport.rulesOutBranch
import org.kson.schema.DecisionTestSupport.schema
import org.kson.schema.DecisionTestSupport.value
import org.kson.value.KsonValue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * A `$ref` that leads back to a schema already applied to the same value closes a cycle, which is reported as an error
 * and leaves that `$ref` no schema to apply.  Like a `$ref` whose target is missing, it decides nothing.
 */
class SchemaAssessmentRecursionTest {
    private fun cyclic(target: String = $$"allOf: [{ '$ref': '#/$defs/A' }]"): JsonSchema =
        schema($$"""{ '$defs': { A: { $$target } }, '$ref': '#/$defs/A' }""")

    /** Asserts that the record of [document] against [schema] holds a `$ref` that the cycle it closes left unapplied */
    private fun assertRecordsTheCycle(schema: JsonSchema, document: KsonValue) {
        val cycles = evaluate(schema, document).allSteps().filterIsInstance<Ref>().filter { ref ->
            ref.target == null && ref.unresolved.any { it.message.type == MessageType.SCHEMA_REF_CYCLE }
        }
        assertEquals(1, cycles.count())
    }

    @Test
    fun nonProgressingReferenceIsUnknownForConditions() {
        assertEquals(Decision.UNDECIDED, condition(cyclic(), value("{}")))
        assertRecordsTheCycle(cyclic(), value("{}"))
    }

    @Test
    fun nonProgressingReferenceDoesNotRejectABranch() {
        assertFalse(rulesOutBranch(cyclic(), value("{}")))
    }

    @Test
    fun cyclesThroughConditionTransitionsShareTheAssessmentPath() {
        val conditionCycle = cyclic(target = $$"if: { '$ref': '#/$defs/A' }, then: false, else: true")
        assertEquals(Decision.UNDECIDED, condition(conditionCycle, value("{}")))
        assertFalse(rulesOutBranch(conditionCycle, value("{}")))
        assertRecordsTheCycle(conditionCycle, value("{}"))
    }

    @Test
    fun independentEvidenceStillDecidesAfterACycle() {
        val document = value("{}")
        val wrongType = cyclic(target = $$"allOf: [{ '$ref': '#/$defs/A' }, { type: string }]")
        assertEquals(Decision.NO_MATCH, condition(wrongType, document))
        assertTrue(rulesOutBranch(wrongType, document))
        val alternative = cyclic(target = $$"anyOf: [{ '$ref': '#/$defs/A' }, true]")
        assertEquals(Decision.MATCH, condition(alternative, document))
        val contradiction = cyclic(target = $$"allOf: [{ '$ref': '#/$defs/A' }, false]")
        assertEquals(Decision.NO_MATCH, condition(contradiction, document))
        assertTrue(rulesOutBranch(contradiction, document))
    }

    @Test
    fun recursiveDescentAssessesEveryObjectAndArrayChild() {
        val objectSchema = schema(
            $$"""
                { '$defs': { Node: { properties: { n: { type: number }, child: { '$ref': '#/$defs/Node' } } } },
                  '$ref': '#/$defs/Node' }
            """
        )
        val invalidObject = value("{ n: 1, child: { n: wrong } }")
        assertEquals(Decision.NO_MATCH, condition(objectSchema, invalidObject))
        assertTrue(rulesOutBranch(objectSchema, invalidObject))
        assertFalse(rulesOutBranch(objectSchema, value("{ n: 1, child: { n: 2 } }")))

        val arraySchema = schema(
            $$"""
                { '$defs': { Node: { anyOf: [{ type: number }, { type: array, items: { '$ref': '#/$defs/Node' } }] } },
                  '$ref': '#/$defs/Node' }
            """
        )
        assertEquals(Decision.MATCH, condition(arraySchema, value("[1, [2]]")))
        assertEquals(Decision.NO_MATCH, condition(arraySchema, value("[1, [wrong]]")))
        assertTrue(rulesOutBranch(arraySchema, value("[1, [wrong]]")))
    }

    @Test
    fun separateReferencePathsAreNotSuppressed() {
        val repeated = schema(
            $$"""
                { '$defs': { Number: { type: number } },
                  allOf: [{ '$ref': '#/$defs/Number' }, { '$ref': '#/$defs/Number' }] }
            """
        )
        assertEquals(Decision.MATCH, condition(repeated, value("1")))
        assertFalse(rulesOutBranch(repeated, value("1")))
        val exclusive = schema(
            $$"""
                { '$defs': { Number: { type: number } },
                  oneOf: [{ '$ref': '#/$defs/Number' }, { '$ref': '#/$defs/Number' }] }
            """
        )
        assertEquals(Decision.NO_MATCH, condition(exclusive, value("1")))
    }

    @Test
    fun embeddedObjectViewsDoNotCountAsDocumentDescent() {
        val embedded = value("%tag\n  content\n%%")
        val dependencyCycle = cyclic(target = $$"dependencies: { embedTag: { '$ref': '#/$defs/A' } }")
        assertEquals(Decision.UNDECIDED, condition(dependencyCycle, embedded))
        assertFalse(rulesOutBranch(dependencyCycle, embedded))
        assertRecordsTheCycle(dependencyCycle, embedded)
    }

    @Test
    fun decisiveEvidenceStillSkipsLaterMalformedReferences() {
        for ((keyword, decisive, expected) in listOf(
            Triple("allOf", "false", Decision.NO_MATCH),
            Triple("anyOf", "true", Decision.MATCH)
        )) {
            val lazy = schema(
                $$"""
                    { '$defs': { Bad: { '$ref': '#/$defs/a~2b' } },
                      $$keyword: [$$decisive, { '$ref': '#/$defs/Bad' }] }
                """
            )
            assertEquals(expected, condition(lazy, value("1")))
            assertEquals(expected == Decision.NO_MATCH, rulesOutBranch(lazy, value("1")))
        }
    }

    @Test
    fun anIfWhoseConditionRunsIntoACycleKeepsBothOutcomesOpen() {
        val schema = schema(
            $$"""
                { '$defs': { A: { allOf: [{ '$ref': '#/$defs/A' }] } },
                  anyOf: [
                    { if: { '$ref': '#/$defs/A' },
                      then: { properties: { result: { type: number } } },
                      else: { properties: { result: { type: string } } } },
                    { properties: { result: { type: boolean } } }
                  ] }
            """
        )
        val union = evaluate(schema, value("{}")).steps.filterIsInstance<Union>().single()
        val conditional = assertNotNull(union.branchAt(0)).steps.filterIsInstance<Conditional>().single()

        assertEquals(Decision.UNDECIDED, conditional.condition.condition)
        assertEquals(listOf(0, 1), union.open)
        assertRecordsTheCycle(schema, value("{}"))
    }
}
