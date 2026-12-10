package org.kson.schema.validators

import org.kson.value.KsonValue
import org.kson.schema.asObjectInstance
import org.kson.value.KsonString
import org.kson.parser.MessageSink
import org.kson.schema.JsonSchemaValidator
import org.kson.schema.JsonSchema
import org.kson.schema.validateProperty
import org.kson.validation.SourceContext

/** The `properties` keyword: [byName] holds the schema for the value of each property it names */
internal class PropertiesValidator(val byName: Map<KsonString, JsonSchema>) : JsonSchemaValidator {
    override fun validate(ksonValue: KsonValue, messageSink: MessageSink, sourceContext: SourceContext) {
        val node = ksonValue.asObjectInstance() ?: return
        val objectProperties = node.propertyLookup
        byName.forEach { (key, schema) ->
            objectProperties[key.value]?.takeUnless { schema.isNoSchema }?.let { objectProperty ->
                schema.validateProperty(objectProperty, messageSink, sourceContext, key.value)
            }
        }
    }
}
