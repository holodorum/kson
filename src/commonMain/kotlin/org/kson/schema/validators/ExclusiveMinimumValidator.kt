package org.kson.schema.validators

import org.kson.value.KsonValue
import org.kson.validation.SourceContext
import org.kson.value.KsonNumber
import org.kson.parser.MessageSink
import org.kson.parser.messages.MessageType
import org.kson.schema.JsonSchemaValidator

internal class ExclusiveMinimumValidator(private val exclusiveMinimum: Double) : JsonSchemaValidator {
    override fun validate(ksonValue: KsonValue, messageSink: MessageSink, sourceContext: SourceContext) {
        val node = ksonValue as? KsonNumber ?: return
        val number = node.value.asDouble
        if (number <= exclusiveMinimum) {
            messageSink.error(node.location, MessageType.SCHEMA_VALUE_TOO_SMALL_EXCLUSIVE.create(exclusiveMinimum.toString()))
        }
    }
}
