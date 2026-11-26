package org.kson.schema

import org.kson.schema.DecisionTestSupport.locationOf
import org.kson.schema.DecisionTestSupport.value
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Evaluating a schema node, and finding the evaluations of its subschemas by the keywords that declare them */
class SchemaNodeEvaluationTest {
    private fun rootSchema(source: String): SchemaNode =
        IndexedSchemaDocuments(SchemaDocument(value(source))).resolvedRootSchema

    private fun titleOf(evaluation: Evaluation?): String? = (evaluation?.schema as? JsonObjectSchema)?.title

    @Test
    fun aSchemaThatDoesNotCompileHasNoRecord() {
        assertNull(rootSchema("5").evaluate(value("1")))
        assertNull(
            rootSchema($$"{ '$schema': 'https://json-schema.org/draft/2020-12/schema', '$ref': '#/missing' }")
                .evaluate(value("1"))
        )
    }

    @Test
    fun aKeywordThatDoesNotCompileAddsNothingToTheRecord() {
        val schema = rootSchema("{ minimum: low, maximum: 3 }")

        assertTrue(assertNotNull(schema.evaluate(value("1"))).valid)
        assertFalse(assertNotNull(schema.evaluate(value("5"))).valid)
    }

    @Test
    fun theScalarBeingTypedDecidesNothing() {
        val schema = rootSchema("properties: { kind: { const: dog } }")
        val typing = value("kind: do")

        assertEquals(Decision.NO_MATCH, schema.evaluate(typing)?.condition)
        assertEquals(Decision.UNDECIDED, schema.evaluate(typing, locationOf("kind", typing))?.condition)
    }

    @Test
    fun eachKeywordThatChoosesOrCombinesSubschemasNamesItsStep() {
        val record = assertNotNull(
            rootSchema(
                """
                    allOf: [{ title: member }]
                    anyOf: [{ title: some }]
                    oneOf: [{ title: one }]
                    if: { title: condition }
                    then: { title: holds }
                    else: { title: fails }
                """
            ).evaluate(value("1"))
        )

        assertEquals("member", titleOf(record.allOf?.memberAt(0)))
        assertEquals("some", titleOf(record.union("anyOf")?.branchAt(0)))
        assertEquals("one", titleOf(record.union("oneOf")?.branchAt(0)))
        assertEquals("condition", titleOf(record.conditional?.condition))
        assertEquals("holds", titleOf(record.conditional?.then))
        assertEquals("fails", titleOf(record.conditional?.otherwise))
        assertNull(record.ref)

        val withoutThem = assertNotNull(rootSchema("{ if: 7, anyOf: 7 }").evaluate(value("1")))
        assertNull(withoutThem.allOf)
        assertNull(withoutThem.union("anyOf"))
        assertNull(withoutThem.conditional)
    }

    @Test
    fun allOfMembersKeepTheirDeclaredPositionsWhenOneDoesNotCompile() {
        val allOf = rootSchema($$"allOf: [{ '$ref': '#/missing' }, { title: second }]").evaluate(value("1"))?.allOf

        assertNull(assertNotNull(allOf).memberAt(0))
        assertEquals("second", titleOf(allOf.memberAt(1)))
    }

    @Test
    fun aRecordResolvesThroughARefOnlyWhereTheRefHidesTheKeywordsBesideIt() {
        fun branchOf(draftKeyword: String): Evaluation {
            val schema = rootSchema(
                $$"""
                    $$draftKeyword
                    '$defs': { pet: { title: pet } }
                    anyOf: [{ '$ref': '#/$defs/pet', title: beside }]
                """
            )
            return assertNotNull(schema.evaluate(value("1"))?.union("anyOf")?.branchAt(0))
        }

        assertEquals("pet", titleOf(branchOf("").resolved))
        val besideItsRef = branchOf($$"'$schema': 'https://json-schema.org/draft/2020-12/schema'")
        assertEquals("beside", titleOf(besideItsRef.resolved))
        assertEquals("pet", titleOf(besideItsRef.ref?.target))
    }

    @Test
    fun aRefThatLeadsBackToASchemaOfTheSameValueResolvesToNoRecord() {
        val branch = rootSchema($$"anyOf: [{ '$ref': '#' }]").evaluate(value("1"))?.union("anyOf")?.branchAt(0)

        assertNull(assertNotNull(branch).resolved)
    }
}
