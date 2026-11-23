package org.kson.schema.validators

import org.kson.value.KsonObject
import org.kson.parser.LoggedMessage
import org.kson.parser.messages.MessageType

internal class MinPropertiesValidator(private val minProperties: Long) : JsonObjectValidator() {
    // a half-typed object hasn't reached its minimum yet — incompleteness, not a contradiction
    override val whenUnfinished = WhenUnfinished.REPAIRABLE

    override fun objectFailures(node: KsonObject): List<LoggedMessage> {
        val actualNumProperties = node.propertyMap.size
        return if (actualNumProperties < minProperties) {
            listOf(
                LoggedMessage(
                    node.location,
                    MessageType.SCHEMA_OBJECT_TOO_FEW_PROPERTIES.create(minProperties.toString(), actualNumProperties.toString())
                )
            )
        } else {
            emptyList()
        }
    }
}
