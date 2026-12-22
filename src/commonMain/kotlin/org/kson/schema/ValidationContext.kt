package org.kson.schema

import org.kson.schema.keywords.Keyword
import org.kson.validation.SourceContext

/** The context in which a keyword validates a value */
class ValidationContext internal constructor(
    val sourceContext: SourceContext,
    val propertyName: String?,
    private val schema: JsonObjectSchema? = null
) {
    /** The adjacent [K] keyword, one in the same schema object as the keyword validating, or null if there is none */
    internal inline fun <reified K : Keyword> adjacent(): K? = schema?.keyword<K>()

    /** This context for the keywords of [schema] */
    internal fun within(schema: JsonObjectSchema) = ValidationContext(sourceContext, propertyName, schema)
}
