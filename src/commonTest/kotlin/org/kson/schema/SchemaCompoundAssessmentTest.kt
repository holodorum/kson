package org.kson.schema

import org.kson.schema.DecisionTestSupport.condition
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
