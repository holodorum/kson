package org.kson.schema.validators

import org.kson.value.KsonObject
import org.kson.value.KsonString
import org.kson.parser.LoggedMessage
import org.kson.parser.messages.MessageType
import org.kson.parser.messages.asListArg

internal class RequiredValidator(
    internal val required: List<KsonString>,
    private val schemaTitle: String?
) : JsonObjectValidator() {
    // a not-yet-typed required property is mere incompleteness, never a contradiction
    override val whenUnfinished = WhenUnfinished.REPAIRABLE

    /** The required properties that [node] lacks, in declared order */
    fun missing(node: KsonObject): List<String> = required.map { it.value }.filter { it !in node.propertyMap }

    override fun objectFailures(node: KsonObject): List<LoggedMessage> {
        val missingProperties = missing(node)
        return if (missingProperties.isNotEmpty()) {
            val missingPropertyNames = missingProperties.asListArg()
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
