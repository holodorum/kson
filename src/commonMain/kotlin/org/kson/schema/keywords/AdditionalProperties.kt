package org.kson.schema.keywords

import org.kson.value.KsonValue
import org.kson.parser.MessageSink
import org.kson.parser.messages.MessageType
import org.kson.schema.JsonBooleanSchema
import org.kson.schema.ValidationContext
import org.kson.schema.JsonSchema
import org.kson.schema.descriptionWithDefault

/**
 * The `additionalProperties` keyword: [schema] applies to each property that the adjacent [Properties] does not name and
 * the adjacent [PatternProperties] does not match.  Its error for a property that `false` disallows names the adjacent
 * [Title].
 */
internal class AdditionalProperties(val schema: JsonSchema) : Applicator {

    override fun validate(ksonValue: KsonValue, messageSink: MessageSink, context: ValidationContext) {
        val node = ksonValue.asObjectInstance() ?: return
        val named = context.adjacent<Properties>()?.names.orEmpty()
        val patternProperties = context.adjacent<PatternProperties>()
        val additionalProperties = node.propertyMap
            .filterKeys { it !in named && patternProperties?.matches(it) != true }.values
        if (schema is JsonBooleanSchema) {
            if (schema.valid) return
            val allowedPropertiesString = named.joinToString(", ")
            val allowedPatternsString = patternProperties?.patterns.orEmpty().joinToString(" or ") { "'${it.pattern}'" }
            additionalProperties.forEach { property ->
                messageSink.error(
                    property.propName.location,
                    MessageType.SCHEMA_ADDITIONAL_PROPERTIES_NOT_ALLOWED.create(
                        property.propName.value,
                        context.adjacent<Title>()?.value ?: "",
                        allowedPropertiesString,
                        allowedPatternsString
                    )
                )
            }
            return
        }
        additionalProperties.forEach { property ->
            val propertyMessageSink = MessageSink()
            schema.validate(property.propValue, propertyMessageSink, context.sourceContext)
            if (propertyMessageSink.hasMessages()) {
                messageSink.error(
                    property.propName.location,
                    MessageType.SCHEMA_ADDITIONAL_PROPERTY_SCHEMA_MISMATCH.create(
                        property.propName.value,
                        schema.descriptionWithDefault()
                    )
                )
                propertyMessageSink.loggedMessages().forEach {
                    messageSink.error(it.location, it.message)
                }
            }
        }
    }
}
