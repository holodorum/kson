package org.kson.schema

import org.kson.KsonCore
import org.kson.parser.LoggedMessage
import org.kson.parser.MessageSink
import org.kson.parser.messages.MessageType
import org.kson.validation.ValidationMode
import org.kson.value.KsonList
import org.kson.value.KsonObject
import org.kson.value.KsonValue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * A `$ref` that leads back to a schema already applied to the same value has no schema to apply, so its cycle is
 * evaluated once and recorded as the reason, where applying the schema again would never end.
 */
class EvaluationRecursionTest {
    private fun value(source: String): KsonValue =
        assertNotNull(KsonCore.parseToAst(source.trimIndent()).ksonValue, "should parse: $source")

    private fun evaluate(schemaRoot: KsonValue, instanceSource: String): Evaluation {
        val messageSink = MessageSink()
        val schema = SchemaParser.parseSchemaRoot(IndexedSchemaDocuments(SchemaDocument(schemaRoot)), messageSink)
        assertEquals(emptyList(), messageSink.loggedMessages(), "the cycle is only found when the schema is applied")
        return SchemaEvaluator().evaluate(assertNotNull(schema), value(instanceSource))
    }

    private fun reported(evaluation: Evaluation): List<LoggedMessage> =
        MessageSink().also { evaluation.report(it, ValidationMode.FULL) }.loggedMessages()

    /** The value at [path] in [root], a path of property names and list indices */
    private fun valueAt(root: KsonValue, vararg path: String): KsonValue = path.fold(root) { value, token ->
        when (value) {
            is KsonObject -> value.propertyLookup.getValue(token)
            is KsonList -> value.elements[token.toInt()]
            else -> error("nothing at $token")
        }
    }

    /** The `$ref` step of the first `allOf` member of the schema [reference] leads to */
    private fun firstMemberRef(reference: Step): Ref {
        val target = assertNotNull(assertIs<Ref>(reference).target)
        val member = assertIs<AllOf>(target.steps.single()).members.first()
        return assertIs<Ref>(member.steps.single())
    }

    @Test
    fun aCycleThroughAnAllOfIsRecordedAsARefWithNoSchemaToApply() {
        val schemaRoot = value(
            $$"""
                '$defs':
                  A:
                    allOf: [{ '$ref': '#/$defs/A' }]
                    .
                  .
                '$ref': '#/$defs/A'
            """
        )
        val evaluation = evaluate(schemaRoot, "{}")
        val closingRef = valueAt(schemaRoot, $$"$defs", "A", "allOf", "0", $$"$ref")
        val cycle = firstMemberRef(evaluation.steps.single())

        assertNull(cycle.target)
        assertEquals(
            listOf(LoggedMessage(closingRef.location, MessageType.SCHEMA_REF_CYCLE.create($$"#/$defs/A"))),
            cycle.unresolved
        )
        assertEquals(cycle.unresolved, reported(evaluation))
    }

    @Test
    fun aCycleBesideAFailingSiblingReportsBoth() {
        val schemaRoot = value(
            $$"""
                '$defs':
                  A:
                    allOf: [{ '$ref': '#/$defs/A' }, { type: string }]
                    .
                  .
                '$ref': '#/$defs/A'
            """
        )
        val evaluation = evaluate(schemaRoot, "{}")

        assertNull(firstMemberRef(evaluation.steps.single()).target)
        assertEquals(
            listOf(MessageType.SCHEMA_REF_CYCLE, MessageType.SCHEMA_VALUE_TYPE_MISMATCH),
            reported(evaluation).map { it.message.type }
        )
    }

    @Test
    fun aChainOfRefsThatLeadsBackIsRecordedAsARefWithNoSchemaToApply() {
        val schemaRoot = value(
            $$"""
                '$ref': '#/definitions/a'
                definitions:
                  a: { '$ref': '#/definitions/b' }
                  b: { '$ref': '#/definitions/a' }
            """
        )
        val evaluation = evaluate(schemaRoot, "key: value")
        val chain = assertIs<Ref>(evaluation.steps.single())
        val closingRef = valueAt(schemaRoot, "definitions", "b", $$"$ref")

        assertNull(chain.target)
        assertEquals(
            listOf(LoggedMessage(closingRef.location, MessageType.SCHEMA_REF_CYCLE.create("#/definitions/a"))),
            chain.unresolved
        )
        assertEquals(chain.unresolved, reported(evaluation))
    }
}
