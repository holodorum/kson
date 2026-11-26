package org.kson.schema.validators

import org.kson.value.KsonList
import org.kson.parser.LoggedMessage
import org.kson.parser.messages.MessageType

internal class MinItemsValidator(private val minItems: Long) : JsonArrayValidator() {
    // a half-typed array hasn't reached its minimum yet — incompleteness, not a contradiction
    override val whenUnfinished = WhenUnfinished.REPAIRABLE

    override fun arrayFailures(node: KsonList): List<LoggedMessage> {
        val actualNumItems = node.elements.size
        return if (actualNumItems < minItems) {
            listOf(
                LoggedMessage(
                    node.location,
                    MessageType.SCHEMA_ARRAY_TOO_SHORT.create(minItems.toString(), actualNumItems.toString())
                )
            )
        } else {
            emptyList()
        }
    }
}
