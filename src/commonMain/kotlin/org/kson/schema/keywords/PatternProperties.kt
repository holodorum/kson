package org.kson.schema.keywords

import org.kson.value.KsonValue
import org.kson.parser.MessageSink
import org.kson.schema.ValidationContext
import org.kson.schema.JsonSchema
import org.kson.schema.Subschema

/**
 * The `patternProperties` keyword: each property whose name matches a pattern in [byPattern] is validated by that
 * pattern's schema.
 */
internal class PatternProperties(val byPattern: List<Pair<Regex, Subschema>>) : Applicator {
    val patterns: List<Regex> = byPattern.map { it.first }

    fun matches(propertyName: String): Boolean = patterns.any { it.containsMatchIn(propertyName) }

    override fun validate(ksonValue: KsonValue, messageSink: MessageSink, context: ValidationContext) {
        val node = ksonValue.asObjectInstance() ?: return
        node.propertyLookup.forEach { (propertyName, propertyValue) ->
            byPattern.forEach { (regex, schema) ->
                if (regex.containsMatchIn(propertyName) && schema is JsonSchema) {
                    schema.validate(propertyValue, messageSink, context.sourceContext)
                }
            }
        }
    }
}
