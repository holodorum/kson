package org.kson.schema

import org.kson.parser.*
import org.kson.parser.messages.MessageType.*
import org.kson.value.*

/**
 * Reads JSON Schemas into our JsonSchema model.
 */
internal object SchemaParser {
    /**
     * The schema at the root of [indexedDocuments], or null when it [is no schema][JsonSchema.isNoSchema].
     * Reports its [errors][JsonSchema.errors] to [messageSink].
     */
    fun parseSchemaRoot(indexedDocuments: IndexedSchemaDocuments, messageSink: MessageSink): JsonSchema? {
        val root = indexedDocuments.rootSchema
        root.errors.forEach { messageSink.error(it.location, it.message) }
        return root.takeUnlessNoSchema()
    }

    /**
     * Reads the value at [place] as a schema.  Reading never fails: whatever is wrong becomes one of the schema's
     * [errors][JsonSchema.errors].  Each call reads a new schema; [IndexedSchemaDocuments.schemaAt] keeps one per
     * place.
     */
    fun read(place: SchemaPlace, indexedDocuments: IndexedSchemaDocuments): JsonSchema {
        val value = checkNotNull(indexedDocuments.valueAt(place))
        val baseUri = indexedDocuments.baseUriOfSchemaAt(place)
        return when (value) {
            is KsonBoolean -> JsonBooleanSchema(value, baseUri)
            is KsonObject -> indexedDocuments.draft.read(place, value, baseUri, indexedDocuments)
            else -> MalformedSchema(value, baseUri)
        }
    }

    /** Reports why [unresolvedRef] couldn't be followed */
    internal fun reportUnresolvedRef(unresolvedRef: UnresolvedRef, messageSink: MessageSink) {
        val ref = unresolvedRef.ref
        val message = when (unresolvedRef) {
            is UnresolvedRef.MissingTarget -> when (val failure = unresolvedRef.failure) {
                is RefResolutionFailure.NotFound -> SCHEMA_REF_RESOLUTION_FAILED.create(ref.value)
                is RefResolutionFailure.MalformedPointer -> failure.message
            }
            is UnresolvedRef.Cycle -> SCHEMA_REF_CYCLE.create(ref.value)
        }
        messageSink.error(ref.location, message)
    }
}
