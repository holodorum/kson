package org.kson.schema.validators

import org.kson.value.KsonString
import org.kson.value.KsonValue
import org.kson.parser.LoggedMessage
import org.kson.parser.MessageSink
import org.kson.schema.*
import org.kson.uri.UriReference
import org.kson.value.navigation.json_pointer.FragmentPointer
import org.kson.value.navigation.json_pointer.fragmentPointer

/**
 * A JSON Schema `$ref` reference
 *
 * @param [target] the schema this `$ref` resolves to
 * @param [ref] the `$ref` itself, whose string (e.g. `"#/$defs/TaskModel"`) names the target when the target
 *   declares no `title`, and names this `$ref` in cycle messages
 * @param [sameInstanceSchemas] the schemas on the way to this `$ref` that validate the same instance, including the
 *   schema that contains this `$ref`
 * @param [hidesSiblings] whether this `$ref` hides the keywords beside it, so that its schema applies only [target]
 */
internal class RefValidator(
    private val target: SchemaNode,
    private val ref: KsonString,
    private val sameInstanceSchemas: SameInstanceSchemas,
    internal val hidesSiblings: Boolean
) : SchemaApplicator {
    private val chainEnd: SchemaNode by lazy { target.indexedDocuments.resolveRefIfPresent(target) }

    /** The schema this `$ref` applies, or null if there is none, and the errors compiling it found */
    internal val refParseResult: Pair<JsonSchema?, List<LoggedMessage>> by lazy {
        val parseMessageSink = MessageSink()
        // TODO these parsed $ref schemas should be cached for efficiency
        val unresolvedRef = unresolvedRef()
        val schema = if (unresolvedRef != null) {
            SchemaParser.reportUnresolvedRef(unresolvedRef, parseMessageSink)
            null
        } else {
            SchemaParser.parseSchemaElement(chainEnd, parseMessageSink, sameInstanceSchemas = sameInstanceSchemas)
        }
        schema to parseMessageSink.loggedMessages()
    }

    private val targetPins: Set<KsonValue>? by lazy { (resolvedSchema() as? JsonObjectSchema)?.pinnedValues() }

    /** Why this `$ref` leads to no schema to apply, if it doesn't */
    private fun unresolvedRef(): UnresolvedRef? {
        val leadsBack = chainEnd.value in sameInstanceSchemas
        return chainEnd.unresolvedRef ?: UnresolvedRef.Cycle(ref).takeIf { leadsBack }
    }

    override fun pinnedValues(): Set<KsonValue>? = targetPins

    /**
     * A short name for the referenced schema: its `title`, else the last JSON Pointer token of
     * [ref] (`#/$defs/TaskModel` -> `TaskModel`), else `null`.
     */
    fun refShortName(): String? = targetTitle() ?: pointerTail(ref.value)

    /** The schema this `$ref` applies, or `null` if it can't be followed to one or that schema fails to parse. */
    internal fun resolvedSchema(): JsonSchema? = refParseResult.first

    /** The value of the schema this `$ref` applies, as its document has it */
    internal val appliedSchema: KsonValue get() = chainEnd.value

    private fun targetTitle(): String? = (resolvedSchema() as? JsonObjectSchema)?.title
}

/** The last token of a `$ref` fragment that is a rooted JSON Pointer, else `null`. */
private fun pointerTail(ref: String): String? {
    val pointer = (UriReference.parse(ref).fragmentPointer() as? FragmentPointer.Valid)?.pointer ?: return null
    return pointer.tokens.lastOrNull()?.ifBlank { null }
}
