package org.kson.schema.validators

import org.kson.value.KsonString
import org.kson.parser.LoggedMessage
import org.kson.parser.messages.MessageType

internal class PatternValidator(private val pattern: Regex) : JsonStringValidator() {
    override val whenUnfinished = WhenUnfinished.VERDICT

    override fun stringFailures(node: KsonString): List<LoggedMessage> {
        val str = node.value
        return if (!pattern.containsMatchIn(str)) {
            listOf(LoggedMessage(node.location, MessageType.SCHEMA_STRING_PATTERN_MISMATCH.create(pattern.pattern)))
        } else {
            emptyList()
        }
    }
}
