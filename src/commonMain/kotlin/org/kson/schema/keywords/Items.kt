package org.kson.schema.keywords

import org.kson.value.KsonValue
import org.kson.value.KsonList
import org.kson.parser.MessageSink
import org.kson.schema.ValidationContext
import org.kson.schema.JsonSchema

/**
 * The `items` keyword: [schema] applies to each item of an array after those the adjacent [PrefixItems] covers, or to
 * every item without one
 */
internal class Items(val schema: JsonSchema) : Applicator {
    override fun validate(ksonValue: KsonValue, messageSink: MessageSink, context: ValidationContext) {
        val node = ksonValue as? KsonList ?: return
        val prefixItems = context.adjacent<PrefixItems>()
        if (prefixItems != null) {
            validateItemsAfterPrefix(node, prefixItems, schema, messageSink, context)
        } else {
            node.elements.forEach { schema.validate(it, messageSink, context.sourceContext) }
        }
    }
}
