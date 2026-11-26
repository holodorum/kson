package org.kson.schema.validators

import org.kson.value.KsonObject
import org.kson.parser.LoggedMessage
import org.kson.parser.messages.MessageType

internal class MaxPropertiesValidator(private val maxProperties: Long) : JsonObjectValidator() {
    override val whenUnfinished = WhenUnfinished.VERDICT

    override fun objectFailures(node: KsonObject): List<LoggedMessage> {
        val actualNumProperties = node.propertyMap.size
        return if (actualNumProperties > maxProperties) {
            listOf(
                LoggedMessage(
                    node.location,
                    MessageType.SCHEMA_OBJECT_TOO_MANY_PROPERTIES.create(maxProperties.toString(), actualNumProperties.toString())
                )
            )
        } else {
            emptyList()
        }
    }
}
