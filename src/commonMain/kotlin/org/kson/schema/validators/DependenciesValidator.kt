package org.kson.schema.validators

import org.kson.value.KsonObject
import org.kson.value.KsonString
import org.kson.value.KsonObjectProperty
import org.kson.parser.LoggedMessage
import org.kson.parser.messages.MessageType
import org.kson.schema.JsonSchema

internal class DependenciesValidator(internal val dependencies: Map<String, DependencyValidator>)
    : SchemaApplicator

/** What an object that has a property must also satisfy */
internal sealed interface DependencyValidator
internal data class DependencyValidatorArray(val dependency: Set<KsonString>) : DependencyValidator {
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
internal data class DependencyValidatorSchema(val dependency: JsonSchema) : DependencyValidator
