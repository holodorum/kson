package org.kson.schema.keywords

import org.kson.KsonCore
import org.kson.parser.MessageSink
import org.kson.parser.messages.MessageType
import org.kson.schema.IndexedSchemaDocuments
import org.kson.schema.JsonSchema
import org.kson.schema.SchemaDocument
import org.kson.schema.UnresolvedRef
import org.kson.validation.SourceContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertSame

class RefTest {
    private fun indexed(schema: String) =
        IndexedSchemaDocuments(SchemaDocument(assertNotNull(KsonCore.parseToAst(schema).ksonValue)))

    private fun IndexedSchemaDocuments.definition(name: String): JsonSchema =
        schemaAt(rootPlace.below(listOf("definitions", name)))

    @Test
    fun aChainEndsAtTheFirstSchemaWithoutARef() {
        val indexedDocuments = indexed(
            $$"""
                '$ref': '#/definitions/a'
                definitions: { a: { '$ref': '#/definitions/b' }, b: { type: string } }
            """.trimIndent()
        )
        val end = assertIs<RefChainEnd.Resolved>(followRefs(indexedDocuments.rootSchema))
        assertSame(indexedDocuments.definition("b"), end.schema)
    }

    @Test
    fun aChainEndsAtTheSchemaWhoseRefLeadsBackIntoIt() {
        val indexedDocuments = indexed(
            $$"""
                '$ref': '#/definitions/a'
                definitions: { a: { '$ref': '#/definitions/b' }, b: { '$ref': '#/definitions/a' } }
            """.trimIndent()
        )
        val end = assertIs<RefChainEnd.Unresolved>(followRefs(indexedDocuments.rootSchema))
        assertSame(indexedDocuments.definition("b"), end.schema)
        assertEquals("#/definitions/a", assertIs<UnresolvedRef.Cycle>(end.unresolvedRef).ref.value)
    }

    @Test
    fun aChainEndsAtTheSchemaWhoseRefNamesNothing() {
        val indexedDocuments = indexed(
            $$"""
                '$ref': '#/definitions/a'
                definitions: { a: { '$ref': '#/nope' } }
            """.trimIndent()
        )
        val end = assertIs<RefChainEnd.Unresolved>(followRefs(indexedDocuments.rootSchema))
        assertSame(indexedDocuments.definition("a"), end.schema)
        assertEquals("#/nope", assertIs<UnresolvedRef.MissingTarget>(end.unresolvedRef).ref.value)
    }

    @Test
    fun aRefWhoseChainEndsAtAValueThatIsNoSchemaReportsWhatIsWrongWithIt() {
        val indexedDocuments = indexed(
            $$"""
                '$ref': '#/definitions/a'
                definitions: { a: { '$ref': '#/definitions/b' }, b: 42 }
            """.trimIndent()
        )
        val instance = assertNotNull(KsonCore.parseToAst("1").ksonValue)
        val messageSink = MessageSink()
        indexedDocuments.rootSchema.validate(instance, messageSink, SourceContext())

        val messages = messageSink.loggedMessages()
        assertEquals(listOf(MessageType.SCHEMA_OBJECT_OR_BOOLEAN), messages.map { it.message.type })
        assertEquals(indexedDocuments.definition("b").source.location, messages.single().location)
    }

    @Test
    fun theKeywordsBesideARefAreReadWithoutAddingToTheSchemasErrors() {
        val indexedDocuments = indexed(
            $$"""
                '$ref': '#/nope'
                minimum: x
                properties: { p: { title: beside } }
            """.trimIndent()
        )
        val root = indexedDocuments.rootSchema
        assertIs<Ref>(root.keywords.single())

        val beside = root.keywordsBesideRef.filterIsInstance<Properties>().single()
        assertSame(
            indexedDocuments.schemaAt(indexedDocuments.rootPlace.below(listOf("properties", "p"))),
            beside.byName.values.single()
        )
        assertEquals(listOf(MessageType.SCHEMA_REF_RESOLUTION_FAILED), root.errors.map { it.message.type })
    }

    @Test
    fun besideARefThatIsNoStringEveryKeywordApplies() {
        val root = indexed($$"{ '$ref': 42, minimum: 1 }").rootSchema
        assertIs<Minimum>(root.keywords.single())
        assertEquals(emptyList(), root.keywordsBesideRef)
    }
}
