package org.kson.schema

import org.kson.KsonCore
import org.kson.parser.LoggedMessage
import org.kson.parser.MessageSink
import org.kson.parser.messages.MessageType
import org.kson.validation.ValidationMode
import org.kson.value.EmbedBlock
import org.kson.value.KsonList
import org.kson.value.KsonObject
import org.kson.value.KsonString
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
        return SchemaEvaluator().evaluate(assertNotNull(schema), value(instanceSource))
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

    @Test
    fun aPropertyAnAdditionalPropertiesSchemaRejectsIsReportedUnderAHeadingAtItsName() {
        val evaluation = evaluate(
            """
                properties: { a: {} }
                additionalProperties: { title: Count, type: number }
            """,
            "{ a: x, b: y }"
        )
        val properties = assertIs<Properties>(evaluation.steps.single())
        val instanceObject = assertIs<KsonObject>(evaluation.instance)
        val b = instanceObject.propertyMap.getValue("b")

        assertEquals(listOf(instanceObject.propertyLookup.getValue("a").location), properties.declared.map { it.instance.location })
        assertEquals(listOf(b), properties.additional.map { it.property })
        assertEquals(
            listOf(
                LoggedMessage(b.propName.location, MessageType.SCHEMA_ADDITIONAL_PROPERTY_SCHEMA_MISMATCH.create("b", "Count")),
                LoggedMessage(b.propValue.location, MessageType.SCHEMA_VALUE_TYPE_MISMATCH.create("", "number", "string"))
            ),
            MessageSink().also { evaluation.report(it, ValidationMode.FULL) }.loggedMessages()
        )
    }

    @Test
    fun anEmbedBlockIsReadAsItsObjectView() {
        val evaluation = evaluate(
            """
                properties: { embedTag: { const: py } }
                additionalProperties: false
            """,
            """
                %sql
                  SELECT 1
                %%
            """
        )
        val properties = assertIs<Properties>(evaluation.steps.single())
        val tag = assertNotNull(assertIs<EmbedBlock>(evaluation.instance).embedTag)

        assertEquals(listOf(tag.location), properties.declared.map { it.instance.location })
        assertEquals(
            listOf(MessageType.SCHEMA_ADDITIONAL_PROPERTIES_NOT_ALLOWED.create("embedContent", "", "embedTag", "")),
            properties.rejected.map { it.message }
        )
        assertEquals(
            listOf(MessageType.SCHEMA_VALUE_NOT_EQUAL_TO_CONST, MessageType.SCHEMA_ADDITIONAL_PROPERTIES_NOT_ALLOWED),
            reported(evaluation)
        )
    }

    @Test
    fun theItemsAfterATupleAreEvaluatedAgainstAdditionalItems() {
        val evaluation = evaluate(
            """
                items: [{ type: string }]
                additionalItems: { type: number }
            """,
            "[a, 1, x]"
        )
        val items = assertIs<Items>(evaluation.steps.single())
        val elements = assertIs<KsonList>(evaluation.instance).elements
        val x = elements[2]

        assertEquals(listOf(elements[0].location), items.leading.map { it.instance.location })
        assertEquals(listOf(true, false), items.additional.map { it.valid })
        assertEquals(
            listOf(LoggedMessage(x.location, MessageType.SCHEMA_VALUE_TYPE_MISMATCH.create("", "number", "string"))),
            MessageSink().also { evaluation.report(it, ValidationMode.FULL) }.loggedMessages()
        )
    }

    @Test
    fun aContainsRecordsEveryItemAndFailsOnlyAFinishedDocument() {
        val matching = assertIs<Contains>(evaluate("contains: { type: string }", "[1, a, b]").steps.single())
        assertEquals(listOf(false, true, true), matching.items.map { it.valid })

        val missing = evaluate("contains: { type: string }", "[1, 2]")
        assertEquals(listOf(false, false), assertIs<Contains>(missing.steps.single()).items.map { it.valid })
        assertEquals(listOf(MessageType.SCHEMA_CONTAINS_VALIDATION_FAILED), reported(missing))
        assertEquals(emptyList(), reported(missing, ValidationMode.PARTIAL))
    }

    @Test
    fun propertyNamesEvaluatesEachNameRatherThanItsValue() {
        val evaluation = evaluate("propertyNames: { maxLength: 2 }", "{ ab: long, abc: 1 }")
        val names = assertIs<PropertyNames>(evaluation.steps.single()).names
        val abc = assertIs<KsonObject>(evaluation.instance).propertyMap.getValue("abc").propName

        assertEquals(listOf("ab", "abc"), names.map { assertIs<KsonString>(it.instance).value })
        assertEquals(
            listOf(LoggedMessage(abc.location, MessageType.SCHEMA_STRING_LENGTH_TOO_LONG.create("2", "3"))),
            MessageSink().also { evaluation.report(it, ValidationMode.FULL) }.loggedMessages()
        )
    }

    @Test
    fun aDependencySchemaPrefixesEachMessageWithThePropertyThatAppliesIt() {
        val evaluation = evaluate("dependencies: { a: { required: [b], maxProperties: 0 } }", "{ a: 1 }")
        val dependency = assertIs<SchemaDependency>(assertIs<Dependencies>(evaluation.steps.single()).dependencies.single())

        assertEquals("a", dependency.requiredBy.propName.value)
        assertEquals(
            listOf(
                MessageType.SCHEMA_REQUIRED_PROPERTY_MISSING.create("b", ""),
                MessageType.SCHEMA_OBJECT_TOO_MANY_PROPERTIES.create("0", "1")
            ).map { MessageType.SCHEMA_DEPENDENCIES_SCHEMA_ERROR.create("a", it.toString()) },
            MessageSink().also { evaluation.report(it, ValidationMode.FULL) }.loggedMessages().map { it.message }
        )
    }

    @Test
    fun anArrayDependencyReportsAMissingPropertyAtTheNameThatRequiresIt() {
        val evaluation = evaluate("dependencies: { a: [b, c] }", "{ a: 1, c: 2 }")
        val a = assertIs<KsonObject>(evaluation.instance).propertyMap.getValue("a").propName

        assertEquals(
            listOf(LoggedMessage(a.location, MessageType.SCHEMA_MISSING_REQUIRED_DEPENDENCIES.create("a", "b"))),
            MessageSink().also { evaluation.report(it, ValidationMode.FULL) }.loggedMessages()
        )
        assertTrue(evaluation.partialOk)
        assertEquals(emptyList(), reported(evaluation, ValidationMode.PARTIAL))
    }
}
