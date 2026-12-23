package org.kson.schema.keywords

import org.kson.value.KsonString
import org.kson.value.KsonValue
import org.kson.parser.MessageSink
import org.kson.parser.messages.MessageType.SCHEMA_REF_CYCLE
import org.kson.schema.*
import org.kson.uri.UriReference
import org.kson.value.navigation.json_pointer.FragmentPointer
import org.kson.value.navigation.json_pointer.fragmentPointer

/** The `$ref` keyword: the schema that [reference] names applies to the instance */
class Ref internal constructor(private val reference: Reference) : Applicator {
    private val chainEnd: RefChainEnd by lazy { followRefs(reference.target.value) }

    /** The schema at the end of the chain of `$ref`s this one starts, or null when the chain reaches none */
    internal fun resolvedSchema(): JsonSchema? = (chainEnd as? RefChainEnd.Reached)?.end as? JsonSchema

    /**
     * A short name for the referenced schema: a `title`, or else the last JSON Pointer token of this `$ref`'s value
     * (`#/$defs/TaskModel` -> `TaskModel`), or null when it has neither.
     */
    internal fun refShortName(): String? =
        (reference.target.value as? JsonObjectSchema)?.title
            ?: (resolvedSchema() as? JsonObjectSchema)?.title
            ?: pointerTail(reference.ref.value)

    /** Validates [ksonValue] against the schema this `$ref` leads to, or reports why it leads to none */
    override fun validate(ksonValue: KsonValue, messageSink: MessageSink, context: ValidationContext) {
        when (val chainEnd = chainEnd) {
            is RefChainEnd.Reached -> when (val end = chainEnd.end) {
                is JsonSchema -> end.validate(ksonValue, messageSink, context.sourceContext)
                is NotASchema -> end.errors.forEach { messageSink.error(it.location, it.message) }
            }
            is RefChainEnd.Cycle ->
                messageSink.error(chainEnd.reference.location, SCHEMA_REF_CYCLE.create(chainEnd.reference.value))
        }
    }

    /**
     * Follows the `$ref` of [start] to its target, the target's `$ref` to its own target, and so on, for as long as
     * each schema [just references][isJustReferencing].  The chain ends at the first schema that does more than
     * reference, or at a `$ref` that leads back to a schema in the chain.
     * The whole chain is followed to its end, since following only one `$ref` at a time would never notice a cycle.
     */
    private fun followRefs(start: Subschema): RefChainEnd {
        val followed = mutableListOf<Subschema>()
        var current = start
        while (true) {
            val refKeyword = (current as? JsonObjectSchema)?.takeIf { it.isJustReferencing }?.ref
                ?: return RefChainEnd.Reached(current)
            followed.add(current)
            val target = refKeyword.reference.target.value
            if (followed.any { it === target }) return RefChainEnd.Cycle(refKeyword.reference.ref)
            current = target
        }
    }

    /** Where a chain of `$ref`s ends */
    private sealed interface RefChainEnd {
        /** The chain ends at [end], which does not just reference */
        data class Reached(val end: Subschema) : RefChainEnd

        /** The chain leads back to a schema in it at the `$ref` whose value is [reference] */
        data class Cycle(val reference: KsonString) : RefChainEnd
    }
}

/**
 * Whether this schema just references another: its `$ref` is its only keyword that validates.  For example,
 * `{ title: "B", $ref: c }` just references, while `{ $ref: c, type: string }` also validates with `type`.
 */
private val JsonObjectSchema.isJustReferencing: Boolean
    get() = keywords.singleOrNull { it is Assertion || it is Applicator } is Ref

/** The last token of a `$ref` fragment that is a rooted JSON Pointer, else `null`. */
private fun pointerTail(refString: String): String? {
    val pointer = (UriReference.parse(refString).fragmentPointer() as? FragmentPointer.Valid)?.pointer ?: return null
    return pointer.tokens.lastOrNull()?.name?.ifBlank { null }
}
