package org.kson.schema.validators

import org.kson.value.KsonValue
import org.kson.schema.asStringInstance
import org.kson.schema.countCodePoints
import org.kson.parser.MessageSink
import org.kson.parser.messages.MessageType
import org.kson.schema.JsonSchemaValidator
import org.kson.validation.SourceContext

internal class MaxLengthValidator(private val maxLength: Long) : JsonSchemaValidator {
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
