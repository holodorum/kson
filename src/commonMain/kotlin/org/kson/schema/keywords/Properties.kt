package org.kson.schema.keywords

import org.kson.value.KsonValue
import org.kson.value.KsonString
import org.kson.parser.MessageSink
import org.kson.schema.JsonSchema
import org.kson.schema.validateProperty
import org.kson.validation.SourceContext

/** The `properties` keyword: [byName] holds the schema for the value of each property it names */
internal class Properties(val byName: Map<KsonString, JsonSchema>) : Applicator {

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
