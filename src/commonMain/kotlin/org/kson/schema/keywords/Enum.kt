package org.kson.schema.keywords

import org.kson.value.KsonValue
import org.kson.parser.MessageSink
import org.kson.parser.messages.MessageType
import org.kson.schema.ValidationContext

/** The `enum` keyword: the instance must equal one of its [values] */
internal class Enum(val values: List<KsonValue>) : Assertion {
    override fun validate(ksonValue: KsonValue, messageSink: MessageSink, context: ValidationContext) {
        if (ksonValue !in values) reportEnumValueNotAllowed(ksonValue, messageSink, values)
    }
}

internal fun reportEnumValueNotAllowed(ksonValue: KsonValue, messageSink: MessageSink, allowedValues: Iterable<KsonValue>) {
    val allowed = allowedValues.joinToString(", ") { it.toDisplayString() }
    messageSink.error(ksonValue.location, MessageType.SCHEMA_ENUM_VALUE_NOT_ALLOWED.create(allowed))
}
