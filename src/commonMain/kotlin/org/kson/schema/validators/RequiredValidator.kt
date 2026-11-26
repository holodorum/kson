package org.kson.schema.validators

import org.kson.value.KsonObject
import org.kson.value.KsonString
import org.kson.parser.LoggedMessage
import org.kson.parser.messages.MessageType

internal class RequiredValidator(
    internal val required: List<KsonString>,
    private val schemaTitle: String?
) : JsonObjectValidator() {
    // a not-yet-typed required property is mere incompleteness, never a contradiction
    override val whenUnfinished = WhenUnfinished.REPAIRABLE

    override fun objectFailures(node: KsonObject): List<LoggedMessage> {
        val propertyNames = node.propertyMap.keys
        val missingProperties = required.filter { !propertyNames.contains(it.value) }
        return if (missingProperties.isNotEmpty()) {
            val missingPropertyNames = missingProperties.joinToString(", ") { it.value }
            listOf(
                LoggedMessage(
                    node.location.trimToFirstLine(),
                    MessageType.SCHEMA_REQUIRED_PROPERTY_MISSING.create(missingPropertyNames, schemaTitle ?: "")
                )
            )
        } else {
            emptyList()
        }
    }
}
