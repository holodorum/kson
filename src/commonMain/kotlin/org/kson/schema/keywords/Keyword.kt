package org.kson.schema.keywords

import org.kson.parser.MessageSink
import org.kson.validation.SourceContext
import org.kson.value.*

// schema todo capture file/location info from schema to link back to schema def?
/** A keyword of a schema */
sealed interface Keyword {
    /**
     * Reports to [messageSink] where [ksonValue] is not what this keyword requires.  An annotation, `$comment` and
     * `definitions` require nothing and report nothing.
     */
    fun validate(ksonValue: KsonValue, messageSink: MessageSink, sourceContext: SourceContext) {}
}

/** The first of these keywords that is a [K], or null when none is */
inline fun <reified K : Keyword> List<Keyword>.keyword(): K? = firstOrNull { it is K } as K?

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
