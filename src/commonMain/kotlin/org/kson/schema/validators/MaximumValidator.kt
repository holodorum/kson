package org.kson.schema.validators

import org.kson.value.KsonNumber
import org.kson.parser.LoggedMessage
import org.kson.parser.messages.MessageType

internal class MaximumValidator(private val maximum: Double) : JsonNumberValidator() {
    override val whenUnfinished = WhenUnfinished.VERDICT

    override fun numberFailures(node: KsonNumber): List<LoggedMessage> {
        val number = node.value.asDouble
        return if (number > maximum) {
            listOf(LoggedMessage(node.location, MessageType.SCHEMA_VALUE_TOO_LARGE.create(maximum.toString())))
        } else {
            emptyList()
        }
    }
}
