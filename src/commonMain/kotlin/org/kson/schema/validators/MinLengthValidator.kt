package org.kson.schema.validators

import org.kson.value.KsonString
import org.kson.parser.LoggedMessage
import org.kson.parser.messages.MessageType

internal class MinLengthValidator(private val minLength: Long) : JsonStringValidator() {
    // a half-typed string hasn't reached its minimum yet — incompleteness, not a contradiction
    override val whenUnfinished = WhenUnfinished.REPAIRABLE_VERDICT

    override fun stringFailures(node: KsonString): List<LoggedMessage> {
        val actualLength = countCodePoints(node.value)
        return if (actualLength < minLength) {
            listOf(
                LoggedMessage(
                    node.location,
                    MessageType.SCHEMA_STRING_LENGTH_TOO_SHORT.create(minLength.toString(), actualLength.toString())
                )
            )
        } else {
            emptyList()
        }
    }
}
