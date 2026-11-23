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

    private fun evaluate(schemaSource: String, instanceSource: String): Evaluation {
        val messageSink = MessageSink()
        val schema = SchemaParser.parseSchemaRoot(IndexedSchemaDocuments(SchemaDocument(value(schemaSource))), messageSink)
        assertEquals(emptyList(), messageSink.loggedMessages(), "the schema should compile cleanly")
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
}
