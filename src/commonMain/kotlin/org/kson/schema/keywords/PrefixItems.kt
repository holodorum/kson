package org.kson.schema.keywords

import org.kson.value.KsonValue
import org.kson.value.KsonList
import org.kson.parser.MessageSink
import org.kson.schema.JsonSchema
import org.kson.validation.SourceContext

/**
 * The Draft 2020-12 `prefixItems` keyword, read from a Draft 7 `items` that is a list of schemas: the schemas for the
 * leading items of an array, by position, [schemas]`[i]` being for item `i`.
 */
internal class PrefixItems(val schemas: List<JsonSchema>) : ChildApplicator {

    override fun forItem(index: Int): List<JsonSchema> = listOfNotNull(schemas.getOrNull(index))

    override fun validate(ksonValue: KsonValue, messageSink: MessageSink, sourceContext: SourceContext) {
        val node = ksonValue as? KsonList ?: return
        schemas.zip(node.elements).forEach { (schema, item) ->
            if (!schema.isNoSchema) schema.validate(item, messageSink, sourceContext)
        }
    }
}
