package org.kson.schema

import org.kson.KsonCore
import org.kson.parser.LoggedMessage
import org.kson.parser.MessageSink
import org.kson.parser.messages.MessageType
import org.kson.validation.ValidationMode
import org.kson.value.KsonValue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class EvaluationTest {
    private fun value(source: String): KsonValue =
        assertNotNull(KsonCore.parseToAst(source.trimIndent()).ksonValue, "should parse: $source")

    /** Evaluates [instanceSource] against [schemaSource], which compiling must find exactly [schemaErrors] in */
    private fun evaluate(
        schemaSource: String,
        instanceSource: String,
        schemaErrors: List<MessageType> = emptyList()
    ): Evaluation {
        val messageSink = MessageSink()
        val schema = SchemaParser.parseSchemaRoot(IndexedSchemaDocuments(SchemaDocument(value(schemaSource))), messageSink)
        assertEquals(schemaErrors, messageSink.loggedMessages().map { it.message.type }, "errors compiling the schema")
        return SchemaEvaluator.evaluate(assertNotNull(schema), value(instanceSource))
    }

    private fun reported(evaluation: Evaluation, mode: ValidationMode = ValidationMode.FULL): List<MessageType> =
        MessageSink().also { evaluation.report(it, mode) }.loggedMessages().map { it.message.type }

    private fun failuresOf(step: Step): List<MessageType> = assertIs<Asserted>(step).failures.map { it.message.type }

    @Test
    fun aFalseSchemaFailsEveryValueWhereATrueSchemaRecordsNothing() {
        val rejected = evaluate("false", "a: 1")
        assertEquals(
            listOf(LoggedMessage(rejected.instance.location, MessageType.SCHEMA_FALSE_SCHEMA_ERROR.create())),
            assertIs<Asserted>(rejected.steps.single()).failures
        )
        assertFalse(rejected.valid)
        assertFalse(rejected.partialOk)

        val accepted = evaluate("true", "a: 1")
        assertEquals(emptyList(), accepted.steps)
        assertTrue(accepted.valid)
    }

    @Test
    fun theRecordGoesOnPastAFailedTypeWhereTheReportStopsThere() {
        val evaluation = evaluate(
            """
                type: string
                maximum: 1
                minLength: 1
            """,
            "5"
        )

        assertEquals(
            listOf(listOf(MessageType.SCHEMA_VALUE_TYPE_MISMATCH), listOf(MessageType.SCHEMA_VALUE_TOO_LARGE), emptyList()),
            evaluation.steps.map(::failuresOf)
        )
        assertEquals(listOf(MessageType.SCHEMA_VALUE_TYPE_MISMATCH), reported(evaluation))
    }

    @Test
    fun aFailureMoreInputCanRepairIsReportedOnlyForAFinishedDocument() {
        val repairable = evaluate("required: [a]", "b: 1")
        assertFalse(repairable.valid)
        assertTrue(repairable.partialOk)
        assertEquals(listOf(MessageType.SCHEMA_REQUIRED_PROPERTY_MISSING), reported(repairable))
        assertEquals(emptyList(), reported(repairable, ValidationMode.PARTIAL))

        val contradicted = evaluate(
            """
                required: [a]
                maxProperties: 0
            """,
            "b: 1"
        )
        assertFalse(contradicted.partialOk)
        assertEquals(listOf(MessageType.SCHEMA_OBJECT_TOO_MANY_PROPERTIES), reported(contradicted, ValidationMode.PARTIAL))
    }

    @Test
    fun anAnyOfThatOneBranchPassesRecordsTheOthersToo() {
        val evaluation = evaluate("anyOf: [{ type: number }, { type: string }, { minimum: 5 }]", "1")
        val union = assertIs<Union>(evaluation.steps.single())

        assertEquals(listOf(true, false, false), union.branches.map { it.valid })
        assertEquals(
            listOf(MessageType.SCHEMA_VALUE_TYPE_MISMATCH, MessageType.SCHEMA_VALUE_TOO_SMALL),
            union.branches.drop(1).flatMap { it.steps.flatMap(::failuresOf) }
        )
        assertTrue(evaluation.valid)
        assertEquals(emptyList(), reported(evaluation))
    }

    @Test
    fun aOneOfThatTwoBranchesPassRecordsBothAndFailsOnlyAFinishedDocument() {
        val evaluation = evaluate("oneOf: [{ type: number }, { minimum: 0 }, { type: string }]", "1")
        val union = assertIs<Union>(evaluation.steps.single())

        assertEquals(listOf(true, true, false), union.branches.map { it.valid })
        assertFalse(evaluation.valid)
        assertTrue(evaluation.partialOk)
        assertEquals(listOf(MessageType.SCHEMA_ONE_OF_MULTIPLE_MATCHES), reported(evaluation))
        assertEquals(emptyList(), reported(evaluation, ValidationMode.PARTIAL))
    }

    @Test
    fun aNotRecordsTheSubschemaTheValueMustFail() {
        val evaluation = evaluate("not: { type: string, maxLength: 1 }", "a")
        val not = assertIs<Not>(evaluation.steps.single())

        assertTrue(not.negated.valid)
        assertEquals(listOf(emptyList(), emptyList()), not.negated.steps.map(::failuresOf))
        assertFalse(evaluation.valid)
        assertTrue(evaluation.partialOk)
        assertEquals(listOf(MessageType.SCHEMA_NOT_VALIDATION_FAILED), reported(evaluation))
        assertEquals(emptyList(), reported(evaluation, ValidationMode.PARTIAL))
    }

    @Test
    fun theOutcomeAConditionDoesNotPickIsRecordedButNotReported() {
        val evaluation = evaluate(
            """
                if: { required: [kind] }
                then: { maxProperties: 1 }
                else: { minProperties: 3 }
            """,
            "{ kind: 1, a: 2 }"
        )
        val conditional = assertIs<Conditional>(evaluation.steps.single())

        assertTrue(conditional.condition.valid)
        assertEquals(listOf(MessageType.SCHEMA_OBJECT_TOO_MANY_PROPERTIES), assertNotNull(conditional.then).steps.flatMap(::failuresOf))
        assertEquals(listOf(MessageType.SCHEMA_OBJECT_TOO_FEW_PROPERTIES), assertNotNull(conditional.otherwise).steps.flatMap(::failuresOf))
        assertEquals(listOf(MessageType.SCHEMA_OBJECT_TOO_MANY_PROPERTIES), reported(evaluation))
    }

    @Test
    fun anIfThatDoesNotCompileLeavesNoStepAndNeitherOutcomeApplies() {
        val evaluation = evaluate(
            $$"""
                if: { '$ref': '#/missing' }
                then: false
                else: false
                maximum: 0
            """,
            "1",
            schemaErrors = listOf(MessageType.SCHEMA_REF_RESOLUTION_FAILED)
        )

        assertEquals(listOf(listOf(MessageType.SCHEMA_VALUE_TOO_LARGE)), evaluation.steps.map(::failuresOf))
        assertEquals(listOf(MessageType.SCHEMA_VALUE_TOO_LARGE), reported(evaluation))
    }
}
