package org.kson.schema

import org.kson.parser.MessageSink
import org.kson.validation.SourceContext
import org.kson.validation.Validator
import org.kson.value.*

// schema todo capture file/location info from schema to link back to schema def?
/** A keyword of a schema, which validates by what it holds */
interface JsonSchemaValidator: Validator {
    override fun validate(ksonValue: KsonValue, messageSink: MessageSink, sourceContext: SourceContext)

    // schema todo introspection on the execution interface: this asks a validator what it *declares*,
    //   not whether a document passes.  It exists because a schema keeps only its compiled validators,
    //   so callers must recover declarations by casting (see JsonObjectSchema.ownPinnedProperties).
    //   If a third consumer needs that, give JsonObjectSchema a parsed declaration model instead and
    //   drop this method.
    /** The finite set of values this validator restricts its target to (const/enum), or null if it doesn't pin to a finite set. */
    fun pinnedValues(): Set<KsonValue>? = null
}

/**
 * This value as the object a keyword for objects validates, or null when it is none.  An embed block is validated
 * as its object form.
 */
internal fun KsonValue.asObjectInstance(): KsonObject? = when (this) {
    is KsonObject -> this
    is EmbedBlock -> asKsonObject()
    else -> null
}

/**
 * This value as the string a keyword for strings validates, or null when it is none.  An embed block is validated
 * as its content.
 */
internal fun KsonValue.asStringInstance(): KsonString? = when (this) {
    is KsonString -> this
    is EmbedBlock -> embedContent
    else -> null
}

/**
 * Count Unicode code points in a string, not UTF-16 code units.
 * This is required by JSON Schema specification.
 */
internal fun countCodePoints(str: String): Int {
    var count = 0
    var index = 0
    while (index < str.length) {
        val char = str[index]
        index += if (char.isHighSurrogate() && index + 1 < str.length && str[index + 1].isLowSurrogate()) {
            // This is a surrogate pair, count as one code point
            2
        } else {
            // Regular character, count as one code point
            1
        }
        count++
    }
    return count
}
