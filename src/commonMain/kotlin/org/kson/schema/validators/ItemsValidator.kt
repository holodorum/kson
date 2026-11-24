package org.kson.schema.validators

import org.kson.value.KsonList
import org.kson.value.KsonValue
import org.kson.parser.Location
import org.kson.parser.LoggedMessage
import org.kson.parser.MessageSink
import org.kson.parser.messages.MessageType
import org.kson.schema.JsonSchema
import org.kson.validation.SourceContext

internal class ItemsValidator(internal val itemsValidator: LeadingItemsValidator, internal val additionalItemsValidator: AdditionalItemsValidator?) : SchemaApplicator {

    override fun validate(ksonValue: KsonValue, messageSink: MessageSink, sourceContext: SourceContext) {
        val node = ksonValue as? KsonList ?: return
        val validatedCount = itemsValidator.validateArray(node, messageSink, sourceContext)
        val remainingItems = if (validatedCount < node.elements.size) {
            node.elements.subList(validatedCount, node.elements.size)
        } else {
            emptyList()
        }
        additionalItemsValidator?.validateArray(remainingItems, node.elements.size, node.location, messageSink, sourceContext)
    }
}

internal sealed interface LeadingItemsValidator {
    /**
     * Validates the leading items and returns the tuple length, the index from which `additionalItems` applies.
     */
    fun validateArray(list: KsonList, messageSink: MessageSink, sourceContext: SourceContext): Int
}

/**
 * Validates the item at each index against the schema at that index in [schemas].  [schemas] holds null where an
 * `items` schema doesn't compile, and the item at that index isn't validated.
 */
internal data class LeadingItemsTupleValidator(internal val schemas: List<JsonSchema?>) : LeadingItemsValidator {
    override fun validateArray(list: KsonList, messageSink: MessageSink, sourceContext: SourceContext): Int {
        for (i in schemas.indices) {
            if (i >= list.elements.size) {
                break
            }
            schemas[i]?.validate(list.elements[i], messageSink, sourceContext)
        }
        return schemas.size
    }
}

internal data class LeadingItemsSchemaValidator(internal val jsonSchema: JsonSchema): LeadingItemsValidator {
    override fun validateArray(list: KsonList, messageSink: MessageSink, sourceContext: SourceContext): Int {
        list.elements.forEach {
            jsonSchema.validate(it, messageSink, sourceContext)
        }
        return list.elements.size
    }
}

internal sealed interface AdditionalItemsValidator {
    fun validateArray(remainingItems: List<KsonValue>, actualCount: Int, location: Location, messageSink: MessageSink, sourceContext: SourceContext)
}
internal data class AdditionalItemsBooleanValidator(val allowed: Boolean, private val tupleLength: Int): AdditionalItemsValidator {
    override fun validateArray(remainingItems: List<KsonValue>, actualCount: Int, location: Location, messageSink: MessageSink, sourceContext: SourceContext) {
        failures(remainingItems, actualCount, location).forEach { messageSink.error(it.location, it.message) }
    }

    /**
     * Returns a failure at [location] if [remainingItems], the items after the tuple, aren't [allowed].  [actualCount]
     * is how many items the list has.
     */
    fun failures(remainingItems: List<KsonValue>, actualCount: Int, location: Location): List<LoggedMessage> =
        if (!allowed && remainingItems.isNotEmpty()) {
            listOf(LoggedMessage(location, MessageType.SCHEMA_ADDITIONAL_ITEMS_NOT_ALLOWED.create(
                tupleLength.toString(),
                actualCount.toString()
            )))
        } else {
            emptyList()
        }
}
internal data class AdditionalItemsSchemaValidator(val schema: JsonSchema): AdditionalItemsValidator {
    override fun validateArray(remainingItems: List<KsonValue>, actualCount: Int, location: Location, messageSink: MessageSink, sourceContext: SourceContext) {
        remainingItems.forEach {
            schema.validate(it, messageSink, sourceContext)
        }
    }
}
