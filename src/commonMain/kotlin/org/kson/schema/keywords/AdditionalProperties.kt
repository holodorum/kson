package org.kson.schema.keywords

import org.kson.value.KsonValue
import org.kson.parser.MessageSink
import org.kson.parser.messages.MessageType
import org.kson.schema.JsonBooleanSchema
import org.kson.schema.JsonSchema
import org.kson.validation.SourceContext

/**
 * The `additionalProperties` keyword: [schema] is for the value of every property that the `properties` beside it
 * does not name and no pattern of the `patternProperties` beside it matches.
 *
 * @param properties the `properties` keyword of the same schema, if it has one
 * @param patternProperties the `patternProperties` keyword of the same schema, if it has one
 * @param title the `title` of the same schema, if it has one.  The error for a property that `false` disallows
 *   names it.
 */
internal class AdditionalProperties(
    override val schema: JsonSchema,
    private val properties: Properties?,
    private val patternProperties: PatternProperties?,
    private val title: String?
) : ChildApplicator, SingleSchemaApplicator {

    override fun forProperty(name: String): List<JsonSchema> = if (isAdditional(name)) listOf(schema) else emptyList()

    private fun isAdditional(propertyName: String): Boolean =
        properties?.forProperty(propertyName).isNullOrEmpty() &&
            patternProperties?.forProperty(propertyName).isNullOrEmpty()

    override fun validate(ksonValue: KsonValue, messageSink: MessageSink, sourceContext: SourceContext) {
        val node = ksonValue.asObjectInstance() ?: return
        if (schema.isNoSchema) return
        val additionalProperties = node.propertyMap.filter { isAdditional(it.key) }.values
        if (schema is JsonBooleanSchema) {
            if (schema.valid) return
            val allowedPropertiesString = properties?.byName.orEmpty().keys.joinToString(", ") { it.value }
            val allowedPatternsString =
                patternProperties?.byPattern.orEmpty().joinToString(" or ") { "'${it.first.pattern}'" }
            additionalProperties.forEach { property ->
                messageSink.error(
                    property.propName.location, MessageType.SCHEMA_ADDITIONAL_PROPERTIES_NOT_ALLOWED.create(
                        property.propName.value, title ?: "", allowedPropertiesString, allowedPatternsString
                    )
                )
            }
            return
        }
        additionalProperties.forEach { property ->
            val propertyMessageSink = MessageSink()
            schema.validate(property.propValue, propertyMessageSink, sourceContext)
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
