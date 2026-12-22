package org.kson.schema.readers

import org.kson.parser.messages.MessageType.*
import org.kson.schema.JsonSchema
import org.kson.schema.Subschema
import org.kson.schema.keywords.*
import org.kson.value.*

internal object TypeReader : KeywordReader {
    override fun read(value: KsonValue, reading: KeywordReading): Keyword? = when (value) {
        is KsonString -> Type(listOf(value.value))
        is KsonList -> Type(reading.stringEntries(value, SCHEMA_TYPE_ARRAY_ENTRY_ERROR.create()).map { it.value })
        else -> {
            reading.error(SCHEMA_TYPE_TYPE_ERROR.create())
            null
        }
    }
}

internal object PatternReader : KeywordReader {
    override fun read(value: KsonValue, reading: KeywordReading): Keyword? {
        if (value !is KsonString) {
            reading.error(SCHEMA_STRING_REQUIRED.create(reading.name))
            return null
        }
        return runCatching { Regex(value.value) }
            .onFailure { reading.error(SCHEMA_INVALID_REGEX.create(reading.name, value.value)) }
            .getOrNull()?.let(::Pattern)
    }
}

/** Reads a list of schemas for the leading items.  Elements that are not schemas keep their place in the list. */
internal object PrefixItemsReader : KeywordReader {
    override fun read(value: KsonValue, reading: KeywordReading): Keyword? {
        val schemas = reading.requireList() ?: return null
        return PrefixItems(schemas.elements.indices.map { reading.subschema(path(it.toString())) })
    }

    override fun subschemaPaths(value: KsonValue) = schemasInList(value)
}

/** Reads either a schema for every item, or a list of schemas for the leading items, which gives [PrefixItems] */
internal object SchemaOrPrefixItemsReader : KeywordReader {
    private val schemaReader = schema(::Items)

    private fun readerOf(value: KsonValue) = if (value is KsonList) PrefixItemsReader else schemaReader

    override fun read(value: KsonValue, reading: KeywordReading) = readerOf(value).read(value, reading)

    override fun subschemaPaths(value: KsonValue) = readerOf(value).subschemaPaths(value)
}

internal object PropertiesReader : KeywordReader {
    override fun read(value: KsonValue, reading: KeywordReading): Keyword? {
        val schemas = reading.requireObject() ?: return null
        return Properties(schemas.propertyMap.entries.associate { (name, property) ->
            property.propName to reading.subschema(path(name))
        })
    }

    override fun subschemaPaths(value: KsonValue) = schemasInObject(value)
}

internal object PatternPropertiesReader : KeywordReader {
    override fun read(value: KsonValue, reading: KeywordReading): Keyword? {
        val schemas = reading.requireObject() ?: return null
        val byPattern = mutableListOf<Pair<Regex, Subschema>>()
        for ((pattern, property) in schemas.propertyMap.entries) {
            runCatching { Regex(pattern) }
                .onSuccess { regex -> byPattern.add(regex to reading.subschema(path(pattern))) }
                .onFailure {
                    reading.error(SCHEMA_INVALID_REGEX.create(reading.name, pattern), property.propName.location)
                }
        }
        return PatternProperties(byPattern)
    }

    override fun subschemaPaths(value: KsonValue) = schemasInObject(value)
}

internal object RequiredReader : KeywordReader {
    override fun read(value: KsonValue, reading: KeywordReading): Keyword? = reading.requireList()?.let {
        Required(reading.stringEntries(it, SCHEMA_STRING_ARRAY_ENTRY_ERROR.create(reading.name)))
    }
}

internal object DependenciesReader : KeywordReader {
    override fun read(value: KsonValue, reading: KeywordReading): Keyword? {
        val dependencies = reading.requireObject() ?: return null
        val schemas = mutableMapOf<String, JsonSchema>()
        val required = mutableMapOf<String, Set<KsonString>>()
        dependencies.propertyLookup.forEach { (name, dependency) ->
            if (dependency is KsonList) {
                val notAString = SCHEMA_DEPENDENCIES_ARRAY_STRING_REQUIRED.create(reading.name)
                required[name] = reading.stringEntries(dependency, notAString).toSet()
            } else {
                reading.jsonSchema(path(name))?.let { schemas[name] = it }
            }
        }
        return Dependencies(DependentSchemas(schemas), DependentRequired(required))
    }

    override fun subschemaPaths(value: KsonValue) =
        (value as? KsonObject)?.propertyLookup.orEmpty().filterValues { it !is KsonList }.keys.map { path(it) }
}

internal object DependentRequiredReader : KeywordReader {
    override fun read(value: KsonValue, reading: KeywordReading): Keyword? {
        val dependentRequired = reading.requireObject() ?: return null
        val byProperty = dependentRequired.propertyLookup.mapNotNull { (name, names) ->
            if (names !is KsonList) {
                reading.error(SCHEMA_DEPENDENT_REQUIRED_LIST_REQUIRED.create(), names.location)
                return@mapNotNull null
            }
            val notAString = SCHEMA_DEPENDENCIES_ARRAY_STRING_REQUIRED.create(reading.name)
            name to reading.stringEntries(names, notAString).toSet()
        }
        return DependentRequired(byProperty.toMap())
    }
}
