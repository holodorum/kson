package org.kson.schema.validators

import org.kson.value.KsonList
import org.kson.value.KsonValue
import org.kson.parser.LoggedMessage
import org.kson.parser.MessageSink
import org.kson.parser.messages.MessageType

internal class EnumValidator(private val enum: KsonList) : SchemaAssertion {
    override val whenUnfinished = WhenUnfinished.VERDICT

    override fun failures(value: KsonValue): List<LoggedMessage> {
        val enumValues = enum.elements
        return if (!enumValues.contains(value)) listOf(enumValueNotAllowed(value, enumValues)) else emptyList()
    }

    override fun pinnedValues(): Set<KsonValue> = enum.elements.toSet()
}

internal fun reportEnumValueNotAllowed(ksonValue: KsonValue, messageSink: MessageSink, allowedValues: Iterable<KsonValue>) {
    val notAllowed = enumValueNotAllowed(ksonValue, allowedValues)
    messageSink.error(notAllowed.location, notAllowed.message)
}

private fun enumValueNotAllowed(ksonValue: KsonValue, allowedValues: Iterable<KsonValue>): LoggedMessage {
    val allowed = allowedValues.joinToString(", ") { it.toDisplayString() }
    return LoggedMessage(ksonValue.location, MessageType.SCHEMA_ENUM_VALUE_NOT_ALLOWED.create(allowed))
}
