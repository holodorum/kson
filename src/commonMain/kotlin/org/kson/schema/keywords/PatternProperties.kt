package org.kson.schema.keywords

import org.kson.value.KsonValue
import org.kson.parser.MessageSink
import org.kson.schema.JsonSchema
import org.kson.validation.SourceContext

/**
 * The `patternProperties` keyword: [byPattern] holds each pattern with the schema for the value of every property
 * whose name it matches.  A property is validated by the schema of every pattern that matches it.
 */
internal class PatternProperties(val byPattern: List<Pair<Regex, JsonSchema>>) : ChildApplicator {

    override fun forProperty(name: String): List<JsonSchema> =
        byPattern.filter { (regex, _) -> regex.containsMatchIn(name) }.map { it.second }

    override fun validate(ksonValue: KsonValue, messageSink: MessageSink, sourceContext: SourceContext) {
        val node = ksonValue.asObjectInstance() ?: return
        node.propertyLookup.forEach { (propertyName, propertyValue) ->
            byPattern.forEach { (regex, schema) ->
                if (regex.containsMatchIn(propertyName) && !schema.isNoSchema) {
                    schema.validate(propertyValue, messageSink, sourceContext)
                }
            }
        }
    }
}
