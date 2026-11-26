package org.kson.schema.validators

import org.kson.value.KsonNumber
import org.kson.parser.LoggedMessage
import org.kson.parser.messages.MessageType

internal class MinimumValidator(private val minimum: Double) : JsonNumberValidator() {
    override val whenUnfinished = WhenUnfinished.VERDICT

    override fun numberFailures(node: KsonNumber): List<LoggedMessage> {
        val number = node.value.asDouble
        return if (number < minimum) {
            listOf(LoggedMessage(node.location, MessageType.SCHEMA_VALUE_TOO_SMALL.create(minimum.toString())))
        } else {
            emptyList()
        }
    }
}
