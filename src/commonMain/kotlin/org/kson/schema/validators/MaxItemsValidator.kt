package org.kson.schema.validators

import org.kson.value.KsonList
import org.kson.parser.LoggedMessage
import org.kson.parser.messages.MessageType

internal class MaxItemsValidator(private val maxItems: Long) : JsonArrayValidator() {
    override val whenUnfinished = WhenUnfinished.VERDICT

    override fun arrayFailures(node: KsonList): List<LoggedMessage> {
        val actualNumItems = node.elements.size
        return if (actualNumItems > maxItems) {
            listOf(
                LoggedMessage(
                    node.location,
                    MessageType.SCHEMA_ARRAY_TOO_LONG.create(maxItems.toString(), actualNumItems.toString())
                )
            )
        } else {
            emptyList()
        }
    }
}
