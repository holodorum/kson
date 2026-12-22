package org.kson.schema.keywords

import org.kson.parser.MessageSink
import org.kson.schema.ValidationContext
import org.kson.value.KsonValue

/**
 * The `dependencies` keyword, whose entries each say what an object that has the named property must also satisfy:
 * [schemas] holds the entries that are schemas, and [required] those that are lists of property names.
 */
internal class Dependencies(private val schemas: DependentSchemas, private val required: DependentRequired) : Applicator {
    override fun validate(ksonValue: KsonValue, messageSink: MessageSink, context: ValidationContext) {
        schemas.validate(ksonValue, messageSink, context)
        required.validate(ksonValue, messageSink, context)
    }
}
