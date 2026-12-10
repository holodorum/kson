package org.kson.schema.validators

import org.kson.KsonCore
import org.kson.schema.IndexedSchemaDocuments
import org.kson.schema.JsonSchema
import org.kson.schema.SchemaDocument
import org.kson.schema.UnresolvedRef
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertSame

class RefValidatorTest {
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
}
