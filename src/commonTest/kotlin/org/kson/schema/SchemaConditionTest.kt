package org.kson.schema

import org.kson.parser.Location
import org.kson.parser.MessageSink
import org.kson.parser.messages.MessageType
import org.kson.schema.DecisionTestSupport.condition
import org.kson.schema.DecisionTestSupport.rulesOutBranch
import org.kson.schema.DecisionTestSupport.schema
import org.kson.schema.DecisionTestSupport.value
import org.kson.validation.SourceContext
import org.kson.validation.ValidationMode
import org.kson.value.KsonList
import org.kson.value.KsonObject
import org.kson.value.KsonValue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SchemaConditionTest {
    private fun assertCondition(expected: Decision, source: String, document: KsonValue, authoring: Location? = null) {
        assertEquals(expected, condition(schema(source), document, authoring), source)
    }

    @Test
    fun inputIndependentConditionsStayDecisiveDuringAuthoring() {
        val document = value("kind: dog") as KsonObject
        val typed = document.propertyLookup.getValue("kind").location
        for (source in listOf("true", "{}", "allOf: [true, {}]")) {
            assertCondition(Decision.MATCH, source, document, typed)
        }
        assertCondition(Decision.NO_MATCH, "false", document, typed)
    }

    @Test
    fun authoredValuesDoNotMakeStructuralConditionsVacuouslyTrue() {
        val document = value("null")
        for (source in listOf(
            "properties: { kind: { const: dog } }",
            "items: { const: dog }",
            "contains: { const: dog }",
            "propertyNames: { const: dog }",
            "dependencies: { kind: [name] }"
        )) {
            assertCondition(Decision.UNDECIDED, source, document, document.location)
        }
    }

    @Test
    fun aContainerConstraintDependingOnAnAuthoredDescendantRemainsUndecided() {
        val document = value("items: [1, 1]") as KsonObject
        val items = document.propertyLookup.getValue("items") as KsonList
        assertCondition(Decision.UNDECIDED, "uniqueItems: true", items, items.elements.last().location)
        assertCondition(Decision.NO_MATCH, "uniqueItems: true", items)
    }

    @Test
    fun authoredDuplicatesDoNotRejectBranchesButCommittedDuplicatesDo() {
        val unique = schema("uniqueItems: true")
        for (source in listOf("[1, 1]", "[{ n: 1 }, { n: 1 }]")) {
            val document = value(source) as KsonList
            val last = document.elements.last()
            val authored = if (last is KsonObject) last.propertyLookup.getValue("n") else last
            assertEquals(Decision.UNDECIDED, condition(unique, document, authored.location), source)
            assertFalse(rulesOutBranch(unique, document, authored.location), source)
        }
        val committed = value("[1, 1, 2]") as KsonList
        assertTrue(rulesOutBranch(unique, committed, committed.elements.last().location))
        assertEquals(Decision.NO_MATCH, condition(unique, committed, committed.elements.last().location))
    }

    @Test
    fun uniquenessDiagnosticsKeepTheirArrayAnchorInBothValidationModes() {
        val unique = schema("uniqueItems: true")
        val document = value("[1, 1]")
        for (mode in ValidationMode.entries) {
            val sink = MessageSink()
            unique.validate(document, sink, SourceContext(mode = mode))
            val message = sink.loggedMessages().single()
            assertEquals(document.location, message.location)
            assertEquals(MessageType.SCHEMA_ARRAY_ITEMS_NOT_UNIQUE.create(), message.message)
        }
    }

    @Test
    fun decisiveAllOfFailureDoesNotEvaluateLaterMalformedReferences() {
        val source = $$"""
            {
                allOf: [false, { properties: { child: { '$ref': '#/$defs/Bad' } } }],
                '$defs': { Bad: { '$ref': '#/$defs/a~2b' } }
            }
        """.trimIndent()
        val document = value("child: 1")
        assertCondition(Decision.NO_MATCH, source, document)
        assertTrue(rulesOutBranch(schema(source), document))
    }
}
