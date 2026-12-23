package org.kson.schema.keywords

import org.kson.parser.MessageSink
import org.kson.parser.messages.MessageType
import org.kson.schema.JsonBooleanSchema
import org.kson.schema.JsonSchema
import org.kson.schema.ValidationContext
import org.kson.value.KsonList

/** Validates the items of [list] after those [prefixItems] covers against [schema] */
internal fun validateItemsAfterPrefix(
    list: KsonList,
    prefixItems: PrefixItems,
    schema: JsonSchema,
    messageSink: MessageSink,
    context: ValidationContext
) {
    val prefixLength = prefixItems.schemas.size
    val itemsAfterPrefix = list.elements.drop(prefixLength)
    if (schema is JsonBooleanSchema) {
        if (!schema.valid && itemsAfterPrefix.isNotEmpty()) {
            messageSink.error(
                list.location,
                MessageType.SCHEMA_ADDITIONAL_ITEMS_NOT_ALLOWED.create(
                    prefixLength.toString(),
                    list.elements.size.toString()
                )
            )
        }
        return
    }
    itemsAfterPrefix.forEach { schema.validate(it, messageSink, context.sourceContext) }
}
