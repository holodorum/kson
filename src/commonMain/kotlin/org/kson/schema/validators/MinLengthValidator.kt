package org.kson.schema.validators

import org.kson.value.KsonValue
import org.kson.schema.asStringInstance
import org.kson.schema.countCodePoints
import org.kson.parser.MessageSink
import org.kson.parser.messages.MessageType
import org.kson.schema.JsonSchemaValidator
import org.kson.validation.SourceContext
import org.kson.validation.ValidationMode

internal class MinLengthValidator(private val minLength: Long) : JsonSchemaValidator {
    override fun validate(ksonValue: KsonValue, messageSink: MessageSink, sourceContext: SourceContext) {
        val node = ksonValue.asStringInstance() ?: return
        // a half-typed string hasn't reached its minimum yet — incompleteness, not a contradiction
        if (sourceContext.mode == ValidationMode.PARTIAL) return
        val actualLength = countCodePoints(node.value)
        if (actualLength < minLength) {
            messageSink.error(
                node.location,
                MessageType.SCHEMA_STRING_LENGTH_TOO_SHORT.create(minLength.toString(), actualLength.toString())
            )
        }
    }
}
