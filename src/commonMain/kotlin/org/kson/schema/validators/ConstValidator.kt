package org.kson.schema.validators

import org.kson.value.KsonValue
import org.kson.parser.LoggedMessage
import org.kson.parser.messages.MessageType

internal class ConstValidator(private val const: KsonValue) : SchemaAssertion {
    override val whenUnfinished = WhenUnfinished.VERDICT

    override fun failures(value: KsonValue): List<LoggedMessage> =
        if (value != const) {
            listOf(LoggedMessage(value.location, MessageType.SCHEMA_VALUE_NOT_EQUAL_TO_CONST.create(const.toDisplayString())))
        } else {
            emptyList()
        }

    override fun pinnedValues(): Set<KsonValue> = setOf(const)
}
