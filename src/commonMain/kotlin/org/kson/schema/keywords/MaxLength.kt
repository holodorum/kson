package org.kson.schema.keywords

import org.kson.value.KsonValue
import org.kson.parser.MessageSink
import org.kson.parser.messages.MessageType
import org.kson.validation.SourceContext

internal class MaxLength(private val maxLength: Long) : Assertion {
    override fun validate(ksonValue: KsonValue, messageSink: MessageSink, sourceContext: SourceContext) {
        val node = ksonValue.asStringInstance() ?: return
        val actualLength = countCodePoints(node.value)
        if (actualLength > maxLength) {
            messageSink.error(
                node.location,
                MessageType.SCHEMA_STRING_LENGTH_TOO_LONG.create(maxLength.toString(), actualLength.toString())
            )
        }
    }
}
