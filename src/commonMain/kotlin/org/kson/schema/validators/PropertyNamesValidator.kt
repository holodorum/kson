package org.kson.schema.validators

import org.kson.value.KsonValue
import org.kson.schema.asObjectInstance
import org.kson.parser.MessageSink
import org.kson.schema.JsonSchema
import org.kson.validation.SourceContext

/**
 * The `propertyNames` keyword: the name of every property of an object must be valid by [schema].
 */
internal class PropertyNamesValidator(val schema: JsonSchema) : Applicator {

    override fun validate(ksonValue: KsonValue, messageSink: MessageSink, sourceContext: SourceContext) {
        val node = ksonValue.asObjectInstance() ?: return
        if (schema.isNoSchema) return
        node.propertyMap.forEach { (_, property) ->
            schema.validate(property.propName, messageSink, sourceContext)
        }
    }
}
