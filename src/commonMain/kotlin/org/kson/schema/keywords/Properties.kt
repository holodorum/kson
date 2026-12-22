package org.kson.schema.keywords

import org.kson.value.KsonValue
import org.kson.parser.MessageSink
import org.kson.schema.JsonBooleanSchema
import org.kson.schema.JsonObjectSchema
import org.kson.schema.NotASchema
import org.kson.schema.Subschema
import org.kson.schema.ValidationContext

/** The `properties` keyword: [byName] holds the schema for the value of each property it names */
internal class Properties(val byName: Map<String, Subschema>) : Applicator {
    val names: Set<String> get() = byName.keys

    override fun validate(ksonValue: KsonValue, messageSink: MessageSink, context: ValidationContext) {
        val node = ksonValue.asObjectInstance() ?: return
        val objectProperties = node.propertyLookup
        byName.forEach { (key, schema) ->
            objectProperties[key]?.let { objectProperty ->
                when (schema) {
                    is JsonObjectSchema ->
                        schema.validate(objectProperty, messageSink, ValidationContext(context.sourceContext, key))
                    is JsonBooleanSchema -> schema.validate(objectProperty, messageSink, context.sourceContext)
                    is NotASchema -> Unit
                }
            }
        }
    }
}
