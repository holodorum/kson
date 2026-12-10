package org.kson.schema.keywords

import org.kson.value.KsonValue
import org.kson.parser.MessageSink
import org.kson.schema.JsonSchema
import org.kson.validation.SourceContext

/**
 * The `propertyNames` keyword: the name of every property of an object must be valid by [schema].  [forProperty]
 * gives no schema for the value of any property.
 */
internal class PropertyNames(override val schema: JsonSchema) : ChildApplicator, SingleSchemaApplicator {

    override fun validate(ksonValue: KsonValue, messageSink: MessageSink, sourceContext: SourceContext) {
        val node = ksonValue.asObjectInstance() ?: return
        if (schema.isNoSchema) return
        node.propertyMap.forEach { (_, property) ->
            schema.validate(property.propName, messageSink, sourceContext)
        }
    }
}
