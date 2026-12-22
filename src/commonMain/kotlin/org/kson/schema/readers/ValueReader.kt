package org.kson.schema.readers

import org.kson.parser.messages.MessageType.*
import org.kson.schema.Draft
import org.kson.schema.JsonSchema
import org.kson.schema.Reference
import org.kson.schema.Subschema
import org.kson.schema.asSchemaInteger
import org.kson.value.*

/**
 * Reads a value in a schema as a [T], or reports what is wrong with it and gives null.
 *
 * Some readers are ready to use, such as [string] and [schema].  Others are built from readers: `list(schema)` reads a
 * list of schemas, and `list(schema).into(::AllOf)` makes a keyword of it.
 *
 * A reader must read every schema in its value, whatever else is wrong with the value and whether or not those schemas
 * are broken: a [Draft] locates the subschemas of a schema by running the readers of its keywords.
 */
internal typealias ValueReader<T> = (LocatedValue) -> T?

/** Reads a value as this reader does, and makes something else of the result with [transform] */
internal fun <T : Any, R : Any> ValueReader<T>.into(transform: (T) -> R): ValueReader<R> =
    { located -> this(located)?.let(transform) }

/** Reads any value as it is */
internal val any: ValueReader<KsonValue> = { located -> located.value }

internal val boolean: ValueReader<Boolean> = { located ->
    (located.value as? KsonBoolean)?.value ?: located.report { keyword -> SCHEMA_BOOLEAN_REQUIRED.create(keyword) }
}

internal val number: ValueReader<Double> = { located ->
    (located.value as? KsonNumber)?.value?.asDouble
        ?: located.report { keyword -> SCHEMA_NUMBER_REQUIRED.create(keyword) }
}

/** Reads a number as an integer.  Gives null for a number that is not an integer, without reporting it. */
internal val integer: ValueReader<Long> = { located ->
    when (val value = located.value) {
        is KsonNumber -> asSchemaInteger(value)
        else -> located.report { keyword -> SCHEMA_INTEGER_REQUIRED.create(keyword) }
    }
}

internal val string: ValueReader<String> = stringWithError { keyword -> SCHEMA_STRING_REQUIRED.create(keyword) }

/** Reads a string.  Reports any other value with [error]. */
internal fun stringWithError(error: ErrorMessage): ValueReader<String> = { located ->
    (located.value as? KsonString)?.value ?: located.report(error)
}

/** Reads a string, or the content of an embed block */
internal val stringOrEmbedBlock: ValueReader<String> = { located ->
    when (val value = located.value) {
        is KsonString -> value.value
        is EmbedBlock -> value.embedContent.value
        else -> located.report { keyword -> SCHEMA_STRING_OR_EMBED_BLOCK_REQUIRED.create(keyword) }
    }
}

/** Reads a string as a regular expression */
internal val regex: ValueReader<Regex> = { located ->
    string(located)?.let { pattern ->
        runCatching { Regex(pattern) }.getOrNull()
            ?: located.report { keyword -> SCHEMA_INVALID_REGEX.create(keyword, pattern) }
    }
}

/** Reads a schema */
internal val schema: ValueReader<JsonSchema> = { located -> located.schemaOrError() as? JsonSchema }

/**
 * Reads a schema, or gives the error in its place if the value is too broken to be one.  A list or object of these
 * keeps an entry for a broken schema, where one of [schema]s leaves it out.
 */
internal val schemaOrError: ValueReader<Subschema> = { located -> located.schemaOrError() }

/**
 * Reads a string as a reference to a schema.  Gives null for one that names no schema, without reporting it: the
 * [Draft] reports it, since the object it is in cannot be loaded.
 */
internal val reference: ValueReader<Reference> = { located ->
    if (located.value is KsonString) located.reference()
    else located.report { keyword -> SCHEMA_STRING_REQUIRED.create(keyword) }
}

/** Reads a list, leaving out the elements [element] cannot read.  Reports any other value with [error]. */
internal fun <T : Any> list(
    element: ValueReader<T>,
    error: ErrorMessage = { keyword -> SCHEMA_ARRAY_REQUIRED.create(keyword) }
): ValueReader<List<T>> = { located ->
    (located.value as? KsonList)?.elements
        ?.mapIndexedNotNull { index, value -> element(located.child(index.toString(), value)) }
        ?: located.report(error)
}

/** Reads a list with [list], and any other value with [other] */
internal fun <T : Any> listOr(list: ValueReader<T>, other: ValueReader<T>): ValueReader<T> =
    { located -> if (located.value is KsonList) list(located) else other(located) }

/** Reads an object by property name, leaving out the properties whose value [value] cannot read */
internal fun <V : Any> objectOf(value: ValueReader<V>): ValueReader<Map<String, V>> =
    objectEntries(string, value).into { entries -> entries.toMap() }

/** Reads an object, leaving out the properties whose name [name] cannot read or whose value [value] cannot */
internal fun <N : Any, V : Any> objectEntries(
    name: ValueReader<N>,
    value: ValueReader<V>
): ValueReader<List<Pair<N, V>>> = { located ->
    (located.value as? KsonObject)?.propertyMap?.mapNotNull { (propertyName, property) ->
        val readName = name(located.child(propertyName, property.propName))
        // read whatever the name is, so that a schema here is found and its errors are reported
        val readValue = value(located.child(propertyName, property.propValue))
        if (readName != null && readValue != null) readName to readValue else null
    } ?: located.report { keyword -> SCHEMA_OBJECT_REQUIRED.create(keyword) }
}
