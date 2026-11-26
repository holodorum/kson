package org.kson.schema.validators

import org.kson.value.KsonObjectProperty
import org.kson.parser.LoggedMessage
import org.kson.parser.messages.MessageType
import org.kson.schema.JsonSchema

/** A pre-compiled regex from a JSON Schema `patternProperties` key, paired with its sub-schema. */
internal data class CompiledPatternSchema(val regex: Regex, val schema: JsonSchema?)

internal class PropertiesValidator(internal val propertySchemas: Map<String, JsonSchema?>?,
                          internal val compiledPatterns: List<CompiledPatternSchema>?,
                          internal val additionalPropertiesValidator: AdditionalPropertiesValidator?)
    : SchemaApplicator

internal sealed interface AdditionalPropertiesValidator

internal data class AdditionalPropertiesBooleanValidator(
    val allowed: Boolean,
    private val schemaTitle: String?,
    private val allowedPropertyNames: List<String>,
    private val allowedPatterns: List<String>,
) : AdditionalPropertiesValidator {
    /** A failure for each of the [remaining] properties, which neither `properties` nor `patternProperties` covers */
    fun failures(remaining: Collection<KsonObjectProperty>): List<LoggedMessage> {
        if (allowed || remaining.isEmpty()) return emptyList()
        val allowedPropertiesString = allowedPropertyNames.joinToString(", ")
        val allowedPatternsString = allowedPatterns.joinToString(" or ") { "'$it'" }
        return remaining.map { property ->
            LoggedMessage(
                property.propName.location, MessageType.SCHEMA_ADDITIONAL_PROPERTIES_NOT_ALLOWED.create(
                    property.propName.value, schemaTitle ?: "", allowedPropertiesString, allowedPatternsString
                )
            )
        }
    }
}

internal data class AdditionalPropertiesSchemaValidator(val schema: JsonSchema) : AdditionalPropertiesValidator
