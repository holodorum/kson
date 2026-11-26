package org.kson.schema.validators

import org.kson.value.KsonList
import org.kson.value.KsonValue
import org.kson.parser.LoggedMessage
import org.kson.parser.messages.MessageType

internal class UniqueItemsValidator(private val uniqueItems: Boolean) : JsonArrayValidator() {
    // `false` allows every list, whatever is typed in it
    override val whenUnfinished = if (uniqueItems) WhenUnfinished.UNIQUE_ITEMS else WhenUnfinished.SETTLED

    override fun arrayFailures(node: KsonList): List<LoggedMessage> =
        if (uniqueItems && !areItemsUnique(node.elements)) {
            listOf(LoggedMessage(node.location, MessageType.SCHEMA_ARRAY_ITEMS_NOT_UNIQUE.create()))
        } else {
            emptyList()
        }
}

/**
 * Check if all items in a list are unique using JSON Schema equality semantics.
 */
internal fun areItemsUnique(elements: List<KsonValue>): Boolean {
    val seen = mutableSetOf<KsonValue>()
    for (element in elements) {
        if (!seen.add(element)) {
            return false
        }
    }
    return true
}
