package org.kson.schema.validators

import org.kson.value.KsonObject
import org.kson.value.KsonString
import org.kson.value.KsonObjectProperty
import org.kson.value.KsonValue
import org.kson.parser.LoggedMessage
import org.kson.parser.MessageSink
import org.kson.parser.messages.MessageType
import org.kson.schema.JsonSchema
import org.kson.validation.SourceContext
import org.kson.validation.ValidationMode

internal class DependenciesValidator(internal val dependencies: Map<String, DependencyValidator>)
    : SchemaApplicator {
    override fun validate(ksonValue: KsonValue, messageSink: MessageSink, sourceContext: SourceContext) {
        val node = objectView(ksonValue) ?: return
        val properties = node.propertyMap
        dependencies.forEach { (name, dependency) ->
            properties[name]?.let {
                dependency.validate(node, it, messageSink, sourceContext)
            }
        }
    }
}

internal sealed interface DependencyValidator {
    /**
     * @param ksonObject the [KsonObject] to check for dependencies
     * @param requiredBy the [KsonObjectProperty] of [KsonObject] that requires these dependencies
     */
    fun validate(ksonObject: KsonObject, requiredBy: KsonObjectProperty, messageSink: MessageSink, sourceContext: SourceContext)
}
internal data class DependencyValidatorArray(val dependency: Set<KsonString>) : DependencyValidator {
    override fun validate(ksonObject: KsonObject, requiredBy: KsonObjectProperty, messageSink: MessageSink, sourceContext: SourceContext) {
        // a not-yet-typed required dependency is mere incompleteness, never a contradiction
        if (sourceContext.mode == ValidationMode.PARTIAL) return
        failures(ksonObject, requiredBy).forEach { messageSink.error(it.location, it.message) }
    }

    /** Returns a failure at [requiredBy]'s name for each [dependency] that [ksonObject] lacks */
    fun failures(ksonObject: KsonObject, requiredBy: KsonObjectProperty): List<LoggedMessage> {
        val propertyNames = ksonObject.propertyMap.keys
        val requiredByName = requiredBy.propName
        return dependency.filter { !propertyNames.contains(it.value) }.map {
            LoggedMessage(requiredByName.location,
                MessageType.SCHEMA_MISSING_REQUIRED_DEPENDENCIES.create(requiredByName.value, it.value))
        }
    }
}
internal data class DependencyValidatorSchema(val dependency: JsonSchema) : DependencyValidator {
    override fun validate(ksonObject: KsonObject, requiredBy: KsonObjectProperty, messageSink: MessageSink, sourceContext: SourceContext) {
        val dependencyErrorsMessageSink = MessageSink()
        dependency.validate(ksonObject, dependencyErrorsMessageSink, sourceContext)
        if (dependencyErrorsMessageSink.loggedMessages().isNotEmpty()) {
            val requiredByName = requiredBy.propName
            dependencyErrorsMessageSink.loggedMessages().forEach { message ->
                messageSink.error(message.location,
                    MessageType.SCHEMA_DEPENDENCIES_SCHEMA_ERROR.create(requiredByName.value, message.message.toString()))
            }
        }
    }
}
