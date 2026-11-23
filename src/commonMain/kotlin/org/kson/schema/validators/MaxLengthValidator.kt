package org.kson.schema.validators

import org.kson.value.KsonString
import org.kson.parser.LoggedMessage
import org.kson.parser.messages.MessageType

internal class MaxLengthValidator(private val maxLength: Long) : JsonStringValidator() {
    override val whenUnfinished = WhenUnfinished.VERDICT

    override fun stringFailures(node: KsonString): List<LoggedMessage> {
        val actualLength = countCodePoints(node.value)
        return if (actualLength > maxLength) {
            listOf(
                LoggedMessage(
                    node.location,
                    MessageType.SCHEMA_STRING_LENGTH_TOO_LONG.create(maxLength.toString(), actualLength.toString())
                )
            )
        } else {
            emptyList()
        }
    }
}
