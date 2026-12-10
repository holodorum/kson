package org.kson.schema.keywords

import org.kson.value.KsonString
import org.kson.value.KsonValue
import org.kson.parser.MessageSink
import org.kson.schema.*
import org.kson.uri.UriReference
import org.kson.validation.SourceContext
import org.kson.value.navigation.json_pointer.FragmentPointer
import org.kson.value.navigation.json_pointer.fragmentPointer

/**
 * The `$ref` keyword
 *
 * @param reference the `$ref`'s value (e.g. `"#/$defs/TaskModel"`), which also names the target when it declares no
 *   `title`
 * @param baseUri the base URI [reference] is resolved against
 * @param indexedDocuments the documents [reference] is resolved among
 */
class Ref internal constructor(
    internal val reference: KsonString,
    baseUri: UriReference,
    private val indexedDocuments: IndexedSchemaDocuments
) : Applicator {
    private val targetPlace: SchemaPlace?

    /** Why [reference] names no schema, or null when it names one */
    internal val unresolvedRef: UnresolvedRef.MissingTarget?

    init {
        val refUri = baseUri.resolve(reference.value)
        targetPlace = indexedDocuments.placeNamedBy(refUri)
        unresolvedRef = if (targetPlace != null) null else {
            UnresolvedRef.MissingTarget(reference, indexedDocuments.whyNothingIsNamedBy(refUri))
        }
    }

    /**
     * The schema [reference] names, or null when it names none.  It is the schema at its place, so every `$ref` to that
     * place has the same target.  It is read when first asked for, not when this `$ref` is read.
     */
    val target: JsonSchema? by lazy { targetPlace?.let(indexedDocuments::schemaAt) }

    // the whole chain is followed at once: following it hop by hop would never notice a cycle
    private val chain: RefChainEnd? by lazy { target?.let(::followRefs) }

    /** The schema at the end of the chain of `$ref`s this one starts, or null when the chain reaches none */
    internal fun chainEnd(): JsonSchema? = (chain as? RefChainEnd.Resolved)?.schema

    /**
     * A short name for the referenced schema: its `title`, else the last JSON Pointer token of
     * [reference] (`#/$defs/TaskModel` -> `TaskModel`), else `null`.
     */
    internal fun refShortName(): String? = (chainEnd() as? JsonObjectSchema)?.title ?: pointerTail(reference.value)

    override fun validate(ksonValue: KsonValue, messageSink: MessageSink, sourceContext: SourceContext) {
        // a `$ref` that names nothing makes its schema no schema, and validating by that reports nothing
        val chain = chain ?: return
        if (chain is RefChainEnd.Unresolved) {
            SchemaParser.reportUnresolvedRef(chain.unresolvedRef, messageSink)
            return
        }
        if (chain.schema.isNoSchema) {
            chain.schema.errors.forEach { messageSink.error(it.location, it.message) }
            return
        }
        chain.schema.validate(ksonValue, messageSink, sourceContext)
    }
}

/** Where a chain of `$ref`s ends */
sealed interface RefChainEnd {
    /** The last schema of the chain */
    val schema: JsonSchema

    /** The chain ends at [schema], which holds no `$ref` */
    @ConsistentCopyVisibility
    data class Resolved internal constructor(override val schema: JsonSchema) : RefChainEnd

    /** The chain ends at [schema], whose `$ref` can't be followed for the reason [unresolvedRef] gives */
    @ConsistentCopyVisibility
    data class Unresolved internal constructor(
        override val schema: JsonSchema,
        internal val unresolvedRef: UnresolvedRef
    ) : RefChainEnd
}

/**
 * Follows the `$ref` of [schema] to its target, the target's `$ref` to its own target, and so on, passing over the
 * keywords beside each `$ref`: Draft 7 applies only the `$ref` of a schema that has one.  The chain ends at a schema
 * without a `$ref`, or at one whose `$ref` names nothing or leads back to a schema in the chain.
 */
fun followRefs(schema: JsonSchema): RefChainEnd {
    val followed = mutableListOf<JsonSchema>()
    var current = schema
    while (true) {
        val ref = (current as? JsonObjectSchema)?.ref ?: return RefChainEnd.Resolved(current)
        followed.add(current)
        val target = ref.target ?: return RefChainEnd.Unresolved(current, checkNotNull(ref.unresolvedRef))
        if (followed.any { it === target }) return RefChainEnd.Unresolved(current, UnresolvedRef.Cycle(ref.reference))
        current = target
    }
}

/** The last token of a `$ref` fragment that is a rooted JSON Pointer, else `null`. */
private fun pointerTail(refString: String): String? {
    val pointer = (UriReference.parse(refString).fragmentPointer() as? FragmentPointer.Valid)?.pointer ?: return null
    return pointer.tokens.lastOrNull()?.ifBlank { null }
}
