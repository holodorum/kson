package org.kson.schema.keywords

import org.kson.value.KsonValue
import org.kson.value.KsonList
import org.kson.parser.MessageSink
import org.kson.parser.messages.MessageType
import org.kson.schema.JsonBooleanSchema
import org.kson.schema.ValidationContext
import org.kson.schema.JsonSchema
import org.kson.schema.Subschema

/**
 * The `prefixItems` keyword: [schemas] holds the schema for each leading item of an array, by position.
 */
internal class PrefixItems(val schemas: List<Subschema>) : Applicator {

    override fun validate(ksonValue: KsonValue, messageSink: MessageSink, context: ValidationContext) {
        val node = ksonValue as? KsonList ?: return
        schemas.zip(node.elements).forEach { (schema, item) ->
            if (schema is JsonSchema) schema.validate(item, messageSink, context.sourceContext)
        }
    }

    /** Validates the items of [list] after those this keyword covers against [schema], the schema of another keyword */
    fun validateItemsAfter(list: KsonList, schema: JsonSchema, messageSink: MessageSink, context: ValidationContext) {
        val itemsAfterPrefix = list.elements.drop(schemas.size)
        if (schema is JsonBooleanSchema) {
            if (!schema.valid && itemsAfterPrefix.isNotEmpty()) {
                messageSink.error(list.location, MessageType.SCHEMA_ADDITIONAL_ITEMS_NOT_ALLOWED.create(
                    schemas.size.toString(),
                    list.elements.size.toString()
                ))
            }
            return
        }
        itemsAfterPrefix.forEach { schema.validate(it, messageSink, context.sourceContext) }
    }
}
