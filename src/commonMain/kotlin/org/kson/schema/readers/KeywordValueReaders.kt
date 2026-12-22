package org.kson.schema.readers

import org.kson.parser.messages.MessageType.*
import org.kson.schema.keywords.Dependency

// The readers for the values of particular keywords, which report some values with messages of their own

/** Reads the value of `type`: the name of a type, or a list of them */
internal val typeNames: ValueReader<List<String>> = listOr(
    list(stringWithError { SCHEMA_TYPE_ARRAY_ENTRY_ERROR.create() }),
    stringWithError { SCHEMA_TYPE_TYPE_ERROR.create() }.into { name -> listOf(name) }
)

/** Reads the value of `required`: a list of property names */
internal val requiredNames: ValueReader<List<String>> =
    list(stringWithError { keyword -> SCHEMA_STRING_ARRAY_ENTRY_ERROR.create(keyword) })

private val dependentName: ValueReader<String> =
    stringWithError { keyword -> SCHEMA_DEPENDENCIES_ARRAY_STRING_REQUIRED.create(keyword) }

/** Reads the value of `dependentRequired`: for each property, the names of the properties it requires */
internal val dependentNames: ValueReader<Map<String, Set<String>>> =
    objectOf(list(dependentName) { SCHEMA_DEPENDENT_REQUIRED_LIST_REQUIRED.create() }.into { names -> names.toSet() })

/** Reads the value of `dependencies`: for each property, the names of the properties it requires, or a schema */
internal val dependencies: ValueReader<Map<String, Dependency>> = objectOf(
    listOr(
        list(dependentName).into { names -> Dependency.OnProperties(names.toSet()) },
        schema.into { schema -> Dependency.OnSchema(schema) }
    )
)
