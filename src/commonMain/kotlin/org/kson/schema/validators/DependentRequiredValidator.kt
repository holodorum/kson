package org.kson.schema.validators

import org.kson.value.KsonValue
import org.kson.schema.asObjectInstance
import org.kson.value.KsonString
import org.kson.parser.MessageSink
import org.kson.parser.messages.MessageType
import org.kson.schema.JsonSchemaValidator
import org.kson.validation.SourceContext
import org.kson.validation.ValidationMode

/**
 * The Draft 2020-12 `dependentRequired` keyword, read from the entries of Draft 7's `dependencies` that are lists:
 * the properties an object must also have when it has a given property, [byProperty] holding their names by the
 * name of that property.
 */
internal class DependentRequiredValidator(val byProperty: Map<String, Set<KsonString>>) : JsonSchemaValidator {
    override fun validate(ksonValue: KsonValue, messageSink: MessageSink, sourceContext: SourceContext) {
        val node = ksonValue.asObjectInstance() ?: return
        // a not-yet-typed required dependency is mere incompleteness, never a contradiction
        if (sourceContext.mode == ValidationMode.PARTIAL) return
        val properties = node.propertyMap
        byProperty.forEach { (name, required) ->
            val requiredByName = properties[name]?.propName ?: return@forEach
            required.forEach {
                if (!properties.containsKey(it.value)) {
                    messageSink.error(requiredByName.location,
                        MessageType.SCHEMA_MISSING_REQUIRED_DEPENDENCIES.create(requiredByName.value, it.value))
                }
            }
        }
    }
}
