package org.kson.schema.validators

import org.kson.value.KsonValue
import org.kson.parser.MessageSink
import org.kson.schema.JsonSchema
import org.kson.validation.SourceContext

internal class PropertyNamesValidator(internal val propertyNamesSchema: JsonSchema) : SchemaApplicator {
    override fun validate(ksonValue: KsonValue, messageSink: MessageSink, sourceContext: SourceContext) {
        val node = objectView(ksonValue) ?: return
        node.propertyMap.forEach { (_, property) ->
            propertyNamesSchema.validate(property.propName, messageSink, sourceContext)
        }
    }
}
