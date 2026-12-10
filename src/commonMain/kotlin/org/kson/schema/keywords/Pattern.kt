package org.kson.schema.keywords

import org.kson.value.KsonValue
import org.kson.parser.MessageSink
import org.kson.parser.messages.MessageType
import org.kson.validation.SourceContext

internal class Pattern(private val pattern: Regex) : Assertion {
    override fun validate(ksonValue: KsonValue, messageSink: MessageSink, sourceContext: SourceContext) {
        val node = ksonValue.asStringInstance() ?: return
        val str = node.value
        if (!pattern.containsMatchIn(str)) {
            messageSink.error(node.location, MessageType.SCHEMA_STRING_PATTERN_MISMATCH.create(pattern.pattern))
        }
    }
}
