package org.kson.schema.keywords

import org.kson.value.KsonValue
import org.kson.validation.SourceContext
import org.kson.value.KsonNumber
import org.kson.parser.MessageSink
import org.kson.parser.messages.MessageType

internal class Minimum(private val minimum: Double) : Assertion {
    override fun validate(ksonValue: KsonValue, messageSink: MessageSink, sourceContext: SourceContext) {
        val node = ksonValue as? KsonNumber ?: return
        val number = node.value.asDouble
        if (number < minimum) {
            messageSink.error(node.location, MessageType.SCHEMA_VALUE_TOO_SMALL.create(minimum.toString()))
        }
    }
}
