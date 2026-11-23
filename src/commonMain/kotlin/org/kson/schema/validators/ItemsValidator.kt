package org.kson.schema.validators

import org.kson.value.KsonValue
import org.kson.parser.Location
import org.kson.parser.LoggedMessage
import org.kson.parser.messages.MessageType
import org.kson.schema.JsonSchema

internal class ItemsValidator(internal val itemsValidator: LeadingItemsValidator, internal val additionalItemsValidator: AdditionalItemsValidator?) : SchemaApplicator

/** What `items` applies to the leading items of a list */
internal sealed interface LeadingItemsValidator

/**
 * The schema at each index of [schemas] applies to the item at that index, and `additionalItems` to the items after the
 * last.  [schemas] holds null where an `items` schema doesn't compile, so the item at that index isn't validated.
 */
internal data class LeadingItemsTupleValidator(internal val schemas: List<JsonSchema?>) : LeadingItemsValidator

/** [jsonSchema] applies to every item */
internal data class LeadingItemsSchemaValidator(internal val jsonSchema: JsonSchema): LeadingItemsValidator

internal sealed interface AdditionalItemsValidator
internal data class AdditionalItemsBooleanValidator(val allowed: Boolean, private val tupleLength: Int): AdditionalItemsValidator {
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
internal data class AdditionalItemsSchemaValidator(val schema: JsonSchema): AdditionalItemsValidator
