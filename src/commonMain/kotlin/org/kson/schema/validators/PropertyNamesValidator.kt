package org.kson.schema.validators

import org.kson.value.KsonValue
import org.kson.schema.asObjectInstance
import org.kson.value.KsonObject
import org.kson.parser.MessageSink
import org.kson.schema.JsonSchemaValidator
import org.kson.schema.JsonSchema
import org.kson.validation.SourceContext

internal class PropertyNamesValidator(private val propertyNamesSchema: JsonSchema) : JsonSchemaValidator {
    override fun validate(ksonValue: KsonValue, messageSink: MessageSink, sourceContext: SourceContext) {
        val node = ksonValue.asObjectInstance() ?: return
        if (propertyNamesSchema.isNoSchema) return
        node.propertyMap.forEach { (_, property) ->
            propertyNamesSchema.validate(property.propName, messageSink, sourceContext)
        }
    }
}
