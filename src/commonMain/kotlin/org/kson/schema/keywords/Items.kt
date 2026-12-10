package org.kson.schema.keywords

import org.kson.value.KsonValue
import org.kson.value.KsonList
import org.kson.parser.MessageSink
import org.kson.parser.messages.MessageType
import org.kson.schema.JsonBooleanSchema
import org.kson.schema.JsonSchema
import org.kson.validation.SourceContext

/**
 * The Draft 2020-12 `items` keyword, read from a Draft 7 `items` that is one schema, or from the `additionalItems`
 * beside an `items` that is a list of schemas: the schema for every item of an array after those [prefixItems] has
 * schemas for, which is every item when [prefixItems] is null.
 *
 * @param prefixItems the keyword of the same schema that holds the schemas for the leading items, if it has one
 */
internal class Items(
    override val schema: JsonSchema,
    private val prefixItems: PrefixItems?
) : ChildApplicator, SingleSchemaApplicator {
    private val prefixLength: Int = prefixItems?.schemas?.size ?: 0

    override fun forItem(index: Int): List<JsonSchema> = if (index >= prefixLength) listOf(schema) else emptyList()

    override fun validate(ksonValue: KsonValue, messageSink: MessageSink, sourceContext: SourceContext) {
        val node = ksonValue as? KsonList ?: return
        if (schema.isNoSchema) return
        val itemsAfterPrefix = node.elements.drop(prefixLength)
        if (prefixItems != null && schema is JsonBooleanSchema) {
            if (!schema.valid && itemsAfterPrefix.isNotEmpty()) {
                messageSink.error(node.location, MessageType.SCHEMA_ADDITIONAL_ITEMS_NOT_ALLOWED.create(
                    prefixLength.toString(),
                    node.elements.size.toString()
                ))
            }
            return
        }
        itemsAfterPrefix.forEach {
            schema.validate(it, messageSink, sourceContext)
        }
    }
}
