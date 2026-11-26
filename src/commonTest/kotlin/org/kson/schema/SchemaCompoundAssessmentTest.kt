package org.kson.schema

import org.kson.schema.DecisionTestSupport.allSteps
import org.kson.schema.DecisionTestSupport.condition
import org.kson.schema.DecisionTestSupport.evaluate
import org.kson.schema.DecisionTestSupport.rulesOutBranch
import org.kson.schema.DecisionTestSupport.schema
import org.kson.schema.DecisionTestSupport.value
import org.kson.value.KsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SchemaCompoundAssessmentTest {
    @Test
    fun decisiveChildEvidenceDoesNotResolveLaterReferences() {
        val badReference = $$"{ '$ref': '#/$defs/Bad' }"
        val cases = listOf(
            Triple("items: [false, $badReference]", "[1, 2]", Decision.NO_MATCH),
            Triple("items: [false], additionalItems: $badReference", "[1, 2]", Decision.NO_MATCH),
            Triple("dependencies: { a: false, b: $badReference }", "{ a: 1, b: 2 }", Decision.NO_MATCH),
            Triple(
                "propertyNames: { if: { const: a }, then: false, else: $badReference }",
                "{ a: 1, b: 2 }",
                Decision.NO_MATCH
            ),
            Triple("contains: { if: { const: a }, then: true, else: $badReference }", "[a, b]", Decision.MATCH)
        )
        for ((constraint, source, expected) in cases) {
            val compiled = schema($$"{ $$constraint, '$defs': { Bad: { '$ref': '#/$defs/a~2b' } } }")
            val document = value(source)
            assertEquals(expected, condition(compiled, document), constraint)
            assertEquals(expected == Decision.NO_MATCH, rulesOutBranch(compiled, document), constraint)
        }
    }

    /** The record evaluates every subschema that applies to a value, malformed `$ref`s included, whatever it decides */
    @Test
    fun laterMalformedReferencesAreEvaluatedAndRecordedWithoutChangingTheVerdict() {
        val badReference = $$"{ '$ref': '#/$defs/Bad' }"
        for ((constraint, source) in listOf(
            "items: [false, $badReference]" to "[1, 2]",
            "items: [false], additionalItems: $badReference" to "[1, 2]",
            "dependencies: { a: false, b: $badReference }" to "{ a: 1, b: 2 }",
            "propertyNames: { if: { const: a }, then: false, else: $badReference }" to "{ a: 1, b: 2 }",
            "contains: { if: { const: a }, then: true, else: $badReference }" to "[a, b]",
            "allOf: [false, $badReference]" to "1",
            "anyOf: [true, $badReference]" to "1"
        )) {
            val compiled = schema($$"{ $$constraint, '$defs': { Bad: { '$ref': '#/$defs/a~2b' } } }")
            val evaluation = evaluate(compiled, value(source))
            val unresolved = evaluation.allSteps().filterIsInstance<Ref>().filter { it.target == null }
            assertTrue(unresolved.any { it.unresolved.isNotEmpty() }, constraint)
        }
    }

    @Test
    fun aContainsMatchesOnceAnItemMatchesAndUntilThenRulesNothingOut() {
        val containsOne = schema("contains: { const: 1 }")
        for (source in listOf("[]", "[2]")) {
            assertEquals(Decision.UNDECIDED, condition(containsOne, value(source)), source)
            assertFalse(rulesOutBranch(containsOne, value(source)), source)
        }
        assertEquals(Decision.MATCH, condition(containsOne, value("[2, 1]")))
    }

    @Test
    fun propertyNamesDecideNameByName() {
        val shortNames = schema("propertyNames: { maxLength: 2 }")
        val document = value("{ ab: 1, abc: 2 }") as KsonObject
        assertEquals(Decision.MATCH, condition(shortNames, value("ab: 1")))
        assertEquals(Decision.NO_MATCH, condition(shortNames, document))
        assertTrue(rulesOutBranch(shortNames, document))
        val typedName = document.propertyMap.getValue("abc").propName.location
        assertEquals(Decision.UNDECIDED, condition(shortNames, document, typedName))
    }

    @Test
    fun aDependencyDecidesOnlyOnceTheObjectHasItsProperty() {
        val requiresB = schema("dependencies: { a: [b] }")
        for (source in listOf("{}", "a: 1")) {
            assertEquals(Decision.UNDECIDED, condition(requiresB, value(source)), source)
            assertFalse(rulesOutBranch(requiresB, value(source)), source)
        }
        assertEquals(Decision.MATCH, condition(requiresB, value("{ a: 1, b: 2 }")))

        val pinsB = schema("dependencies: { a: { properties: { b: { const: 2 } } } }")
        assertEquals(Decision.UNDECIDED, condition(pinsB, value("b: 3")))
        assertEquals(Decision.NO_MATCH, condition(pinsB, value("{ a: 1, b: 3 }")))
        assertTrue(rulesOutBranch(pinsB, value("{ a: 1, b: 3 }")))
    }
}
