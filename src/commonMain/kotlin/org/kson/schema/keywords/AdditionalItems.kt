package org.kson.schema.keywords

import org.kson.parser.MessageSink
import org.kson.schema.JsonSchema
import org.kson.schema.ValidationContext
import org.kson.value.KsonList
import org.kson.value.KsonValue

/**
 * The `additionalItems` keyword: [schema] applies to each item of an array after those the adjacent [PrefixItems]
 * covers, and to nothing without one
 */
internal class AdditionalItems(val schema: JsonSchema) : Applicator {
    override fun validate(ksonValue: KsonValue, messageSink: MessageSink, context: ValidationContext) {
        val node = ksonValue as? KsonList ?: return
        val prefixItems = context.adjacent<PrefixItems>() ?: return
        validateItemsAfterPrefix(node, prefixItems, schema, messageSink, context)
    }
}
