package org.kson.schema.validators

import org.kson.value.KsonValue
import org.kson.schema.asObjectInstance
import org.kson.parser.MessageSink
import org.kson.parser.messages.MessageType
import org.kson.schema.JsonSchemaValidator
import org.kson.schema.JsonSchema
import org.kson.validation.SourceContext

/**
 * The Draft 2020-12 `dependentSchemas` keyword, read from the entries of Draft 7's `dependencies` that are schemas:
 * the schemas an object must also satisfy when it has a given property, [byProperty] holding each by the name of
 * that property.
 */
internal class DependentSchemasValidator(val byProperty: Map<String, JsonSchema>) : JsonSchemaValidator {
    override fun validate(ksonValue: KsonValue, messageSink: MessageSink, sourceContext: SourceContext) {
        val node = ksonValue.asObjectInstance() ?: return
        val properties = node.propertyMap
        byProperty.forEach { (name, dependency) ->
            val requiredBy = properties[name]?.takeUnless { dependency.isNoSchema } ?: return@forEach
            val dependencyErrorsMessageSink = MessageSink()
            dependency.validate(node, dependencyErrorsMessageSink, sourceContext)
            dependencyErrorsMessageSink.loggedMessages().forEach { message ->
                messageSink.error(message.location,
                    MessageType.SCHEMA_DEPENDENCIES_SCHEMA_ERROR.create(requiredBy.propName.value, message.message.toString()))
            }
        }
    }
}
