package org.kson.schema

import org.kson.CoreCompileConfig
import org.kson.KsonCore
import org.kson.parser.Location
import org.kson.parser.LoggedMessage
import org.kson.parser.MessageSink
import org.kson.parser.messages.MessageType
import org.kson.validation.SourceContext
import org.kson.validation.ValidationMode
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Interface to tie together our Json Schema tests and give a home to our custom assertions for these tests
 */
interface JsonSchemaTest {
    /**
     * Pass a [sourceContext] carrying [org.kson.validation.ValidationMode.PARTIAL] to exercise
     * draft-mode validation; it defaults to a full validation.
     *
     * @param externalSchemaSources the sources of the external schema documents [schemaJson] references, by
     *   retrieval URI
     */
    fun assertKsonEnforcesSchema(ksonSource: String,
                                 schemaJson: String,
                                 shouldAcceptAsValid: Boolean,
                                 message: String? = null,
                                 sourceContext: SourceContext = SourceContext(),
                                 externalSchemaSources: Map<String, String> = emptyMap()) {
        val jsonSchema = assertValidSchema(schemaJson, message, externalSchemaSources)
        val parseResult = KsonCore.parseToAst(
            ksonSource.trimIndent(),
            coreCompileConfig = CoreCompileConfig(schemaJson = jsonSchema, sourceContext = sourceContext)
        )
        assertRecordPassesExactlyWhenItReportsNothing(jsonSchema, ksonSource, message)
        assertDecisionsAgreeWithValidity(jsonSchema, ksonSource, message)
        // accepted as valid if and only if we parsed without error
        val acceptedAsValid = parseResult.messages.isEmpty()

        assertEquals(
            shouldAcceptAsValid,
            acceptedAsValid,
            message)
    }

    /**
     * Pass a [sourceContext] carrying [org.kson.validation.ValidationMode.PARTIAL] to exercise
     * draft-mode validation; it defaults to a full validation.
     *
     * @param externalSchemaSources the sources of the external schema documents [schemaJson] references, by
     *   retrieval URI
     */
    fun assertKsonSchemaErrors(
        ksonSource: String,
        schemaJson: String,
        expectedParseMessageTypes: List<MessageType>,
        message: String? = null,
        sourceContext: SourceContext = SourceContext(),
        externalSchemaSources: Map<String, String> = emptyMap()): List<LoggedMessage> {
        val jsonSchema = assertValidSchema(schemaJson, message, externalSchemaSources)
        val parseResult = KsonCore.parseToAst(
            ksonSource.trimIndent(),
            coreCompileConfig = CoreCompileConfig(schemaJson = jsonSchema, sourceContext = sourceContext)
        )

        assertRecordPassesExactlyWhenItReportsNothing(jsonSchema, ksonSource, message)
        assertDecisionsAgreeWithValidity(jsonSchema, ksonSource, message)
        assertTrue(
            parseResult.messages.isNotEmpty(),
            listOfNotNull("Expected schema validation errors but got none", message).joinToString(": ")
        )
        assertEquals(expectedParseMessageTypes, parseResult.messages.map { it.message.type }, message)
        return parseResult.messages
    }

    /**
     * Asserts that [explained] is explained by listings under [headings], in order, such as a failed union's
     * [MessageType.SCHEMA_SUB_SCHEMA_ERRORS]
     */
    fun assertListings(explained: LoggedMessage, vararg headings: MessageType) {
        assertEquals(headings.toList(), explained.related.map { it.summary.type }, "the listings explaining $explained")
    }

    fun assertKsonSchemaErrorAtLocation(
        ksonSource: String,
        schemaJson: String,
        expectedParseMessageTypes: List<MessageType>,
        expectedParseMessageLocation: List<Location>,
        message: String? = null
    ): List<LoggedMessage> {
        val messages = assertKsonSchemaErrors(
            ksonSource,
            schemaJson,
            expectedParseMessageTypes,
            message
        )
        assertEquals(expectedParseMessageLocation, messages.map { it.location })
        return messages
    }

    /**
     * Validates [ksonSource] against [schemaJson], a schema with errors of its own, and returns the messages from
     * validating.  Compiling [schemaJson] must report errors of exactly the [expectedSchemaMessageTypes].
     */
    fun validateAgainstSchemaWithErrors(
        ksonSource: String,
        schemaJson: String,
        expectedSchemaMessageTypes: List<MessageType>,
        sourceContext: SourceContext = SourceContext()
    ): List<LoggedMessage> {
        val schemaParseResult = KsonCore.parseSchema(schemaJson)
        assertEquals(
            expectedSchemaMessageTypes,
            schemaParseResult.messages.map { it.message.type },
            "Compiling the schema should report these errors"
        )
        val jsonSchema = assertNotNull(schemaParseResult.jsonSchema, "Should produce a schema despite its errors")
        return KsonCore.parseToAst(
            ksonSource.trimIndent(),
            coreCompileConfig = CoreCompileConfig(schemaJson = jsonSchema, sourceContext = sourceContext)
        ).messages
    }

    /**
     * Assertion helper for testing that [source] is successfully parsed by the schema parser
     * (produces non-null jsonSchema) with no error messages
     */
    fun assertValidSchema(
        source: String,
        message: String? = null,
        externalSchemaSources: Map<String, String> = emptyMap()
    ): JsonSchema {
        val messageSink = MessageSink()
        val jsonSchema = SchemaParser.parseSchemaRoot(
            indexWithExternalDocuments(source, message, externalSchemaSources),
            messageSink
        )

        val parseMessages = messageSink.loggedMessages()
        assertTrue(
            parseMessages.isEmpty(), "Should have no error messages when parsing succeeds, got: " +
                    parseMessages.joinToString("\n") + message
        )
        assertNotNull(jsonSchema, "Should produce a non-null schema when parsing succeeds $message")

        return jsonSchema
    }

    /**
     * Checks that the record of [ksonSource] against [schema] passes in each mode exactly when reading it reports
     * nothing, which the validation reading relies on to decide what to report
     */
    private fun assertRecordPassesExactlyWhenItReportsNothing(schema: JsonSchema, ksonSource: String, message: String?) {
        val value = KsonCore.parseToAst(ksonSource.trimIndent()).ksonValue ?: return
        val evaluation = SchemaEvaluator().evaluate(schema, value)
        for (mode in ValidationMode.entries) {
            val reported = MessageSink().also { evaluation.report(it, mode) }.loggedMessages()
            assertEquals(
                reported.isEmpty(),
                evaluation.passes(mode),
                listOfNotNull("Whether the record passes in $mode", message).joinToString(": ")
            )
        }
    }

    /**
     * Checks that what the record of [ksonSource] against [schema] decides, with nothing being typed, agrees with its
     * validity: a value that matches is valid, and one that doesn't match or is ruled out as a branch isn't
     */
    private fun assertDecisionsAgreeWithValidity(schema: JsonSchema, ksonSource: String, message: String?) {
        val value = KsonCore.parseToAst(ksonSource.trimIndent()).ksonValue ?: return
        val evaluation = SchemaEvaluator().evaluate(schema, value)
        val context = listOfNotNull("Whether the decisions agree with validity", message).joinToString(": ")
        if (evaluation.condition != Decision.UNDECIDED) {
            assertEquals(evaluation.condition == Decision.MATCH, evaluation.valid, context)
        }
        if (evaluation.branch == Decision.NO_MATCH) assertFalse(evaluation.valid, context)
    }

    /** The schema [source] holds, indexed with the documents it references, loaded from [externalSchemaSources] */
    private fun indexWithExternalDocuments(
        source: String,
        message: String?,
        externalSchemaSources: Map<String, String>
    ): IndexedSchemaDocuments {
        val parsedSource = KsonCore.parseToAst(source)
        val rootValue =
            assertNotNull(parsedSource.ksonValue, "Schema should parse, got: ${parsedSource.messages} $message")
        val root = SchemaDocument(rootValue)
        val documents = mutableListOf<SchemaDocument>()
        var indexedDocuments = IndexedSchemaDocuments(root)
        while (indexedDocuments.missingDocumentUris.isNotEmpty()) {
            for (uri in indexedDocuments.missingDocumentUris) {
                val documentSource =
                    assertNotNull(externalSchemaSources[uri.toString()], "Missing schema fixture: $uri $message")
                val documentValue = assertNotNull(KsonCore.parseToAst(documentSource).ksonValue, uri.toString())
                documents.add(SchemaDocument(documentValue, uri))
            }
            indexedDocuments = IndexedSchemaDocuments(root, documents)
        }
        return indexedDocuments
    }
}
