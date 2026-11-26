package org.kson.schema

import org.kson.parser.MessageSink
import org.kson.schema.DecisionTestSupport.condition
import org.kson.schema.DecisionTestSupport.rulesOutBranch
import org.kson.schema.DecisionTestSupport.schema
import org.kson.schema.DecisionTestSupport.value
import org.kson.validation.SourceContext
import org.kson.validation.ValidationMode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SchemaTupleAssessmentTest {
    @Test
    fun missingDeclaredTupleInputsRemainUndecided() {
        for (item in listOf("{ const: dog }", "false", "{ allOf: [true] }")) {
            val tuple = schema("items: [$item]")
            val empty = value("[]")
            assertEquals(Decision.UNDECIDED, condition(tuple, empty), item)
            assertFalse(rulesOutBranch(tuple, empty), item)
        }
    }

    @Test
    fun missingUnconstrainingEntriesNeedNoInput() {
        for (item in listOf("true", "{}", "{ title: optional, description: anything }")) {
            assertEquals(Decision.MATCH, condition(schema("items: [$item]"), value("[]")), item)
        }
        assertEquals(Decision.MATCH, condition(schema("true"), value("[]")))
        assertEquals(Decision.NO_MATCH, condition(schema("false"), value("[]")))
    }

    @Test
    fun presentTupleContradictionsDominateMissingTailPositions() {
        val tuple = schema("items: [{ const: dog }, { const: cat }]")
        assertEquals(Decision.UNDECIDED, condition(tuple, value("[dog]")))
        assertEquals(Decision.NO_MATCH, condition(tuple, value("[cat]")))
        assertTrue(rulesOutBranch(tuple, value("[cat]")))
        assertEquals(Decision.NO_MATCH, condition(schema("items: [false]"), value("[dog]")))
    }

    @Test
    fun missingTupleInputKeepsEitherCompatibleConditionalArm() {
        val conditional = schema("{ if: { items: [{ const: dog }] }, then: false, else: true }")
        assertEquals(Decision.UNDECIDED, condition(conditional, value("[]")))
        assertFalse(rulesOutBranch(conditional, value("[]")))
        assertTrue(rulesOutBranch(conditional, value("[dog]")))
        assertFalse(rulesOutBranch(conditional, value("[cat]")))
    }

    @Test
    fun homogeneousAndUndeclaredFutureItemsDoNotAddUncertainty() {
        for (source in listOf("items: { const: dog }", "items: []", "{ items: [true], additionalItems: false }")) {
            assertEquals(Decision.MATCH, condition(schema(source), value("[]")), source)
        }
        assertEquals(Decision.MATCH, condition(schema("items: [{ const: dog }]"), value("[dog, cat]")))
        assertEquals(Decision.UNDECIDED, condition(schema("minItems: 1"), value("[]")))
        assertEquals(Decision.UNDECIDED, condition(schema("required: [kind]"), value("{}")))
    }

    @Test
    fun additionalItemsStillConstrainOnlyPresentExtraElements() {
        for (additional in listOf("false", "{ const: cat }")) {
            val tuple = schema("{ items: [{ const: dog }], additionalItems: $additional }")
            assertEquals(Decision.UNDECIDED, condition(tuple, value("[]")), additional)
            assertEquals(Decision.MATCH, condition(tuple, value("[dog]")), additional)
            assertEquals(Decision.NO_MATCH, condition(tuple, value("[dog, fish]")), additional)
        }
    }

    @Test
    fun tupleConstraintsRemainInapplicableToCommittedNonArrays() {
        val tuple = schema("items: [{ const: dog }]")
        val document = value("{}")
        assertEquals(Decision.MATCH, condition(tuple, document))
        assertFalse(rulesOutBranch(tuple, document))
        val typed = value("dog")
        assertEquals(Decision.UNDECIDED, condition(tuple, typed, typed.location))
    }

    @Test
    fun missingPositionsDoNotResolveTheirReferences() {
        val tuple = schema(
            $$"""
                { items: [{ '$ref': '#/$defs/Bad' }],
                  '$defs': { Bad: { '$ref': '#/$defs/a~2b' } } }
            """
        )
        assertEquals(Decision.UNDECIDED, condition(tuple, value("[]")))
        assertFalse(rulesOutBranch(tuple, value("[]")))
    }

    @Test
    fun ordinaryValidationStillAcceptsMissingTuplePositions() {
        for (source in listOf("items: [{ const: dog }]", "items: [false]")) {
            for (mode in ValidationMode.entries) {
                val sink = MessageSink()
                schema(source).validate(value("[]"), sink, SourceContext(mode = mode))
                assertEquals(emptyList(), sink.loggedMessages(), "$source in $mode")
            }
        }
    }
}
