package org.kson.schema

import org.kson.KsonCore
import java.util.concurrent.Callable
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertSame

/**
 * Checks that threads sharing an [IndexedSchemaDocuments] share its schemas.  A parsed schema can be validated from
 * several threads at once, and a `$ref` reads its target when first followed, so they may ask for the schema at a
 * place at the same time.
 */
class IndexedSchemaDocumentsConcurrencyTest {
    private val threadCount = 8

    @Test
    fun threadsAskingForTheSchemaAtAPlaceAtOnceGetTheSameOne() {
        val names = (0 until 200).map { "s$it" }
        val source = "x: { ${names.joinToString(", ") { "$it: { minimum: 1 }" }} }"
        val root = assertNotNull(KsonCore.parseToAst(source).ksonValue)
        val pool = Executors.newFixedThreadPool(threadCount)
        try {
            repeat(20) {
                val indexedDocuments = IndexedSchemaDocuments(SchemaDocument(root))
                val places = names.map { indexedDocuments.rootPlace.below(listOf("x", it)) }
                val start = CyclicBarrier(threadCount)
                val schemasByThread = pool.invokeAll(
                    List(threadCount) { Callable { start.await(); places.map(indexedDocuments::schemaAt) } }
                ).map { it.get() }

                for (schemas in schemasByThread) {
                    schemas.forEachIndexed { index, schema ->
                        assertSame(schemasByThread.first()[index], schema, "the schema at ${places[index].path}")
                    }
                }
            }
        } finally {
            pool.shutdown()
        }
    }
}
