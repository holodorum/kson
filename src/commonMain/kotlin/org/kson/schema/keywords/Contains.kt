package org.kson.schema.keywords

import org.kson.value.KsonValue
import org.kson.value.KsonList
import org.kson.parser.MessageSink
import org.kson.parser.messages.MessageType
import org.kson.schema.JsonSchema
import org.kson.schema.takeUnlessNoSchema
import org.kson.validation.SourceContext
import org.kson.validation.ValidationMode

/**
 * The `contains` keyword: at least one item of an array must be valid by [schema].  [forItem] gives no schema for
 * any item.
 */
internal class Contains(override val schema: JsonSchema) : ChildApplicator, SingleSchemaApplicator {

    override fun validate(ksonValue: KsonValue, messageSink: MessageSink, sourceContext: SourceContext) {
        val node = ksonValue as? KsonList ?: return
        // a half-typed array may not contain the required element yet — incompleteness, not a contradiction
        if (sourceContext.mode == ValidationMode.PARTIAL) return
        val schema = schema.takeUnlessNoSchema() ?: return
        val foundMatchingElement = node.elements.any { element ->
            val containsMessageSink = MessageSink()
            schema.validate(element, containsMessageSink)
            !containsMessageSink.hasMessages()
        }
        if (!foundMatchingElement) {
            messageSink.error(node.location, MessageType.SCHEMA_CONTAINS_VALIDATION_FAILED.create())
        }
    }
}
