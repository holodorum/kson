package org.kson.schema

import org.kson.parser.Location
import org.kson.parser.MessageSink
import org.kson.schema.draft.SchemaDraft
import org.kson.uri.UriReference
import org.kson.value.KsonObject
import org.kson.value.KsonString
import org.kson.value.KsonValue
import org.kson.value.navigation.json_pointer.JsonPointer

/**
 * A schema together with its place in a document, the base URI it inherits, the draft that defines its keywords, and
 * the indexed documents its `$ref`s resolve in.
 *
 * Equality leaves out where the value is, as a [KsonValue]'s equality leaves out its location: nodes that differ only
 * in [document] and [pointer] are equal.
 *
 * @param baseUri The base URI that [value] inherits from its parent schema, or from its document for a root schema.
 *   It depends only on where [value] sits in its document, so it is the same whether [value] is reached through
 *   subschemas or `$ref`s.
 * @param place Where [value] is in its document
 * @param unresolvedRef The `$ref` in [value] that hides the keywords beside it but couldn't be followed, if any
 */
@ConsistentCopyVisibility
data class SchemaNode internal constructor(
    val value: KsonValue,
    val baseUri: UriReference,
    internal val draft: SchemaDraft,
    internal val indexedDocuments: IndexedSchemaDocuments,
    internal val place: Place,
    val unresolvedRef: UnresolvedRef? = null
) {
    /** The schema document that [value] is in */
    val document: SchemaDocument get() = place.document

    /** The JSON Pointer from the root of [document] to [value] */
    val pointer: JsonPointer get() = JsonPointer.fromTokens(place.path)

    /** The name of the draft that defines this schema's keywords, such as `Draft 7` */
    val draftName: String get() = draft.name

    val endsAtUnresolvedRef: Boolean get() = unresolvedRef != null

    /** The base URI inside [value], which its `$ref` resolves against and its subschemas inherit */
    val innerBaseUri: UriReference by lazy { baseUri.withIdOf(value, draft) }

    /** Returns the node for [declared], a subschema of this schema */
    internal fun enter(declared: DeclaredSubschema): SchemaNode = enter(declared.path, declared.value)

    /**
     * Returns a node for [child], the value at the JSON Pointer tokens [path] inside this schema, with [innerBaseUri]
     * as its base URI
     */
    internal fun enter(path: List<String>, child: KsonValue): SchemaNode =
        SchemaNode(child, innerBaseUri, draft, indexedDocuments, place.below(path))

    /**
     * Returns the node for the value at the JSON Pointer tokens [path] inside this schema, or this node when the path
     * is empty.  Each value on the path inherits its base URI from the value before it.
     *
     * @throws IllegalArgumentException if [path] leads to no value
     */
    internal fun descend(path: List<String>): SchemaNode = path.fold(this) { parent, token ->
        val child = requireNotNull(parent.value.valueAt(listOf(token))) { "No value at $path" }
        parent.enter(listOf(token), child)
    }

    /**
     * Returns the base URI inside the last value of [path], or [innerBaseUri] when the path is empty.  The first value
     * must sit directly inside this schema, and each later value directly inside the value before it.
     */
    fun innerBaseUriAlong(path: List<KsonValue>): UriReference =
        path.fold(innerBaseUri) { baseUri, child -> baseUri.withIdOf(child, draft) }

    /**
     * The direct subschemas of this schema, in the order validation applies their keywords.  The schema its `$ref`
     * names comes first, if the `$ref` keeps the keywords beside it.
     */
    val subschemas: List<Subschema> by lazy {
        val schemaObject = value as? KsonObject ?: return@lazy emptyList()
        listOfNotNull(refTarget(schemaObject)) + draft.keywords.flatMap { keyword ->
            val declaredSubschemas = keyword.declaredSubschemas(schemaObject)
            val alternatives = declaredSubschemas.filter { it.applies is Applies.Alternative }.map { enter(it) }
            val condition = declaredSubschemas.firstOrNull { it.applies == Applies.Condition }
            val amongAlternatives = if (alternatives.isEmpty()) null else SchemaChoice.Among(alternatives)
            val byCondition = condition?.let { SchemaChoice.By(enter(it)) }
            declaredSubschemas.map { declared ->
                val choice = when (declared.applies) {
                    is Applies.Alternative -> amongAlternatives
                    Applies.Condition, Applies.Then, Applies.Else -> byCondition
                    else -> null
                }
                Subschema(declared.keyword, enter(declared), declared.applies, choice)
            }
        }
    }

    /**
     * The record of this schema evaluated against [instance].  [authoring] is the region of the document where a scalar
     * is still being typed, if any.  Null if this schema doesn't compile: it is neither an object nor a boolean, or its
     * `$ref` names no schema.  A keyword that doesn't compile adds nothing to the record.
     */
    fun evaluate(instance: KsonValue, authoring: Location? = null): Evaluation? {
        val evaluator = SchemaEvaluator(listOfNotNull(authoring).map { AuthoringRegion(it) })
        return SchemaParser.parseSchemaElement(this, MessageSink())?.let { evaluator.evaluate(it, instance) }
    }

    /** The schema this schema's `$ref` names, if the `$ref` keeps the keywords beside it and resolves */
    private fun refTarget(schemaObject: KsonObject): Subschema? {
        val ref = schemaObject.propertyLookup[$$"$ref"] as? KsonString
        if (ref == null || draft.refHidesSiblings) return null
        val target = (indexedDocuments.resolveRef(ref.value, innerBaseUri) as? RefResolution.Found)?.target
            ?: return null
        return Subschema($$"$ref", target, Applies.InPlace, choice = null)
    }

    override fun equals(other: Any?): Boolean = this === other || other is SchemaNode &&
        value == other.value && baseUri == other.baseUri && draft == other.draft &&
        indexedDocuments == other.indexedDocuments && unresolvedRef == other.unresolvedRef

    override fun hashCode(): Int = listOf(value, baseUri, draft, indexedDocuments, unresolvedRef).hashCode()
}

/** A `$ref` that couldn't be followed to a schema, and why */
sealed interface UnresolvedRef {
    val ref: KsonString

    /** [ref] names no schema, for the reason [failure] gives */
    data class MissingTarget(override val ref: KsonString, val failure: RefResolution.Failure) : UnresolvedRef

    /** Following [ref] leads back to a schema already being applied to the same instance */
    data class Cycle(override val ref: KsonString) : UnresolvedRef
}
