package org.kson.schema

import org.kson.parser.Location
import org.kson.parser.MessageSink
import org.kson.parser.messages.MessageType
import org.kson.schema.DecisionTestSupport.condition
import org.kson.schema.DecisionTestSupport.evaluate
import org.kson.schema.DecisionTestSupport.partialValue
import org.kson.schema.DecisionTestSupport.rulesOutBranch
import org.kson.schema.DecisionTestSupport.schema
import org.kson.schema.DecisionTestSupport.syntaxErrorsIn
import org.kson.schema.DecisionTestSupport.value
import org.kson.validation.SourceContext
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
    fun missingTestedPropertiesRemainUndecidedEvenWhenOptional() {
        val document = value("note: hi")
        for (source in listOf(
            "properties: { kind: { const: dog } }",
            "required: [kind]",
            "{ properties: { kind: { const: dog } }, required: [kind] }",
            """{ anyOf: [{ properties: { kind: { const: dog } } }, false] }""",
            $$"""{ '$ref': '#/$defs/Kind', '$defs': { Kind: { properties: { kind: { const: dog } } } } }"""
        )) {
            assertCondition(Decision.UNDECIDED, source, document)
        }
    }

    @Test
    fun authoredMatchingAndContradictingPinsAreBothUndecided() {
        val source = "properties: { kind: { const: dog } }"
        for (kind in listOf("dog", "cat")) {
            val document = value("kind: $kind") as KsonObject
            assertCondition(Decision.UNDECIDED, source, document, document.propertyLookup.getValue("kind").location)
            assertCondition(if (kind == "dog") Decision.MATCH else Decision.NO_MATCH, source, document)
        }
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
    fun editingAnUnrelatedValueDoesNotObscureARequiredDiscriminator() {
        val document = value("{ kind: dog, size: large }") as KsonObject
        assertCondition(
            Decision.MATCH,
            "{ properties: { kind: { const: dog } }, required: [kind] }",
            document,
            document.propertyLookup.getValue("size").location
        )
    }

    @Test
    fun everyValueBeingTypedIsUndecided() {
        val document = value("{ kind: dog, size: large }") as KsonObject
        val pinned = schema("properties: { kind: { const: cat }, size: { const: small } }")
        val typed = listOf("kind", "size").map { AuthoringRegion(document.propertyLookup.getValue(it).location) }
        assertEquals(Decision.NO_MATCH, evaluate(pinned, document, typed.take(1)).condition, "size still contradicts")
        assertEquals(Decision.UNDECIDED, evaluate(pinned, document, typed).condition)
    }

    /** A key typed after a plain object may still add to it, but not to the delimited object it ends with */
    @Test
    fun aRegionAfterAPlainObjectLeavesWhatItHoldsUndecided() {
        val source = "size: small\nshape: { kind: dog }\nco"
        val document = partialValue(source)
        val keyTypedAfter = listOf(AuthoringRegion(syntaxErrorsIn(source).single(), continues = document.location))

        val wholeObject = schema("const: { size: small, shape: { kind: dog }, color: red }")
        assertEquals(Decision.NO_MATCH, condition(wholeObject, document))
        assertEquals(Decision.UNDECIDED, evaluate(wholeObject, document, keyTypedAfter).condition)

        val shape = schema("properties: { shape: { const: { kind: dog, color: red } } }")
        assertEquals(Decision.NO_MATCH, evaluate(shape, document, keyTypedAfter).condition)
    }

    @Test
    fun decisiveAlternativesDominateUnknownInputs() {
        val document = value("note: hi")
        val missing = "{ properties: { kind: { const: dog } } }"
        assertCondition(Decision.NO_MATCH, "allOf: [$missing, false]", document)
        assertCondition(Decision.MATCH, "anyOf: [$missing, true]", document)
        assertCondition(Decision.UNDECIDED, "oneOf: [true, $missing]", document)
        assertCondition(Decision.NO_MATCH, "oneOf: [true, true, $missing]", document)
        assertCondition(Decision.UNDECIDED, "not: $missing", document)
        assertCondition(Decision.NO_MATCH, "not: true", document)
    }

    @Test
    fun aCommittedContradictionDominatesAMissingProperty() {
        assertCondition(
            Decision.NO_MATCH,
            "allOf: [{ properties: { kind: { const: dog } } }, { required: [name] }]",
            value("kind: cat")
        )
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
    fun uniquenessDiagnosticsKeepTheirArrayAnchor() {
        val unique = schema("uniqueItems: true")
        val document = value("[1, 1]")
        val sink = MessageSink()
        unique.validate(document, sink, SourceContext())
        val message = sink.loggedMessages().single()
        assertEquals(document.location, message.location)
        assertEquals(MessageType.SCHEMA_ARRAY_ITEMS_NOT_UNIQUE.create(), message.message)
    }

    @Test
    fun anUndecidedConditionalKeepsEitherCompatibleArm() {
        val conditional = schema(
            """
                {
                    if: { properties: { kind: { const: dog } } },
                    then: { properties: { size: { type: number } } },
                    else: { properties: { size: { type: string } } }
                }
            """.trimIndent()
        )
        assertFalse(rulesOutBranch(conditional, value("size: 1")))
        assertFalse(rulesOutBranch(conditional, value("size: large")))
        assertTrue(rulesOutBranch(conditional, value("size: true")))
        assertTrue(rulesOutBranch(conditional, value("{ kind: dog, size: large }")))
        assertTrue(rulesOutBranch(conditional, value("{ kind: cat, size: 1 }")))
        assertFalse(rulesOutBranch(schema("{ if: { required: [kind] }, then: false }"), value("size: 1")))
    }

    @Test
    fun aRejectedTupleItemDoesNotEvaluateLaterMalformedReferences() {
        val source = $$"""
            {
                items: [false, { properties: { child: { '$ref': '#/$defs/Bad' } } }],
                '$defs': { Bad: { '$ref': '#/$defs/a~2b' } }
            }
        """.trimIndent()
        val document = value("[1, { child: 1 }]")
        assertCondition(Decision.NO_MATCH, source, document)
        assertTrue(rulesOutBranch(schema(source), document))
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
