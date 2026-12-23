package org.kson.schema.keywords

import org.kson.parser.MessageSink
import org.kson.schema.JsonSchema
import org.kson.schema.ValidationContext
import org.kson.value.KsonValue

/**
 * The `dependencies` keyword: an object that has a property named in [byProperty] must also satisfy the dependency
 * under that name
 */
internal class Dependencies(byProperty: Map<String, Dependency>) : Applicator {
    private val schemas = DependentSchemas(byProperty.mapNotNull { (name, dependency) ->
        (dependency as? Dependency.OnSchema)?.let { name to it.schema }
    }.toMap())

    private val required = DependentRequired(byProperty.mapNotNull { (name, dependency) ->
        (dependency as? Dependency.OnProperties)?.let { name to it.names }
    }.toMap())

    override fun validate(ksonValue: KsonValue, messageSink: MessageSink, context: ValidationContext) {
        schemas.validate(ksonValue, messageSink, context)
        required.validate(ksonValue, messageSink, context)
    }
}

/** What an object with a certain property must also satisfy */
internal sealed interface Dependency {
    /** The object must be valid against [schema] */
    class OnSchema(val schema: JsonSchema) : Dependency

    /** The object must have the properties [names] */
    class OnProperties(val names: Set<String>) : Dependency
}
