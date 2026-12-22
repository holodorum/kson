package org.kson.schema.readers

import org.kson.parser.Location
import org.kson.parser.LoggedMessage
import org.kson.parser.MessageSink
import org.kson.parser.messages.Message
import org.kson.parser.messages.MessageType.*
import org.kson.schema.JsonSchema
import org.kson.schema.SchemaLookup
import org.kson.schema.Subschema
import org.kson.schema.asSchemaInteger
import org.kson.schema.keywords.Keyword
import org.kson.value.*
import org.kson.value.navigation.json_pointer.ReferenceToken

/** Reads a keyword from its value alone: a draft gives the keyword its name, and it finds its adjacent keywords later */
internal fun interface KeywordReader {
    /** Returns the keyword that [value] gives, or null if it gives none */
    fun read(value: KsonValue, reading: KeywordReading): Keyword?

    /**
     * The paths from [value] to the subschemas in it, where an empty path is [value] itself.  For example, the reader
     * of `properties` declares `a` in `{ a: {} }`.  [read] can read only the subschemas declared here.
     */
    fun subschemaPaths(value: KsonValue): List<List<ReferenceToken>> = emptyList()
}

/** Gives a [KeywordReader] the subschemas in the [value] of the keyword called [name], and collects its [errors] */
internal class KeywordReading(
    val name: String,
    private val value: KsonValue,
    private val lookup: SchemaLookup,
    private val declaredPaths: Set<List<ReferenceToken>>
) {
    private val messageSink = MessageSink()

    /** The errors found by the reader and in the subschemas it read, in reading order */
    val errors: List<LoggedMessage> get() = messageSink.loggedMessages()

    fun error(message: Message, location: Location = value.location) = messageSink.error(location, message)

    /** The subschema at [path] below the keyword's value.  Its errors are added to [errors]. */
    fun subschema(path: List<ReferenceToken>): Subschema {
        check(path in declaredPaths) { "The reader of $name read the subschema at $path without declaring its path" }
        val schema = lookup.subschema(path(name) + path)
        schema.errors.forEach { error(it.message, it.location) }
        return schema
    }

    fun jsonSchema(path: List<ReferenceToken>): JsonSchema? = subschema(path) as? JsonSchema

    /** The keyword's value if it is an object.  Any other value is an error. */
    fun requireObject(): KsonObject? {
        if (value !is KsonObject) error(SCHEMA_OBJECT_REQUIRED.create(name))
        return value as? KsonObject
    }

    /** The keyword's value if it is a list.  Any other value is an error. */
    fun requireList(): KsonList? {
        if (value !is KsonList) error(SCHEMA_ARRAY_REQUIRED.create(name))
        return value as? KsonList
    }

    /** The entries of [list] that are strings.  Each other entry is reported as [notAString] and left out. */
    fun stringEntries(list: KsonList, notAString: Message): List<KsonString> = list.elements.mapNotNull { element ->
        if (element !is KsonString) error(notAString, element.location)
        element as? KsonString
    }
}

/** Reads any value */
internal fun anyValue(keyword: (KsonValue) -> Keyword) = KeywordReader { value, _ -> keyword(value) }

/** Reads a number */
internal fun number(keyword: (Double) -> Keyword) = KeywordReader { value, reading ->
    if (value !is KsonNumber) reading.error(SCHEMA_NUMBER_REQUIRED.create(reading.name))
    (value as? KsonNumber)?.let { keyword(it.value.asDouble) }
}

/** Reads an integer.  A number that is not an integer gives no keyword and no error. */
internal fun integer(keyword: (Long) -> Keyword) = KeywordReader { value, reading ->
    if (value !is KsonNumber) reading.error(SCHEMA_INTEGER_REQUIRED.create(reading.name))
    (value as? KsonNumber)?.let(::asSchemaInteger)?.let(keyword)
}

/** Reads a boolean */
internal fun boolean(keyword: (Boolean) -> Keyword) = KeywordReader { value, reading ->
    if (value !is KsonBoolean) reading.error(SCHEMA_BOOLEAN_REQUIRED.create(reading.name))
    (value as? KsonBoolean)?.let { keyword(it.value) }
}

/** Reads a string */
internal fun string(keyword: (String) -> Keyword) = KeywordReader { value, reading ->
    if (value !is KsonString) reading.error(SCHEMA_STRING_REQUIRED.create(reading.name))
    (value as? KsonString)?.let { keyword(it.value) }
}

/** Reads a string or an embed block */
internal fun stringOrEmbedBlock(keyword: (String) -> Keyword) = KeywordReader { value, reading ->
    when (value) {
        is KsonString -> keyword(value.value)
        is EmbedBlock -> keyword(value.embedContent.value)
        else -> {
            reading.error(SCHEMA_STRING_OR_EMBED_BLOCK_REQUIRED.create(reading.name))
            null
        }
    }
}

/** Reads a list of any values */
internal fun list(keyword: (KsonList) -> Keyword) = KeywordReader { _, reading -> reading.requireList()?.let(keyword) }

/** Reads a schema */
internal fun schema(keyword: (JsonSchema) -> Keyword) = object : KeywordReader {
    override fun read(value: KsonValue, reading: KeywordReading) = reading.jsonSchema(path())?.let(keyword)

    override fun subschemaPaths(value: KsonValue) = listOf(path())
}

/** Reads an object of schemas.  Entries that are not schemas are skipped. */
internal fun schemaMap(keyword: (Map<String, JsonSchema>) -> Keyword) = object : KeywordReader {
    override fun read(value: KsonValue, reading: KeywordReading): Keyword? {
        val schemas = reading.requireObject() ?: return null
        return keyword(schemas.propertyLookup.keys.mapNotNull { name ->
            reading.jsonSchema(path(name))?.let { name to it }
        }.toMap())
    }

    override fun subschemaPaths(value: KsonValue) = schemasInObject(value)
}

/** Reads a list of schemas.  Elements that are not schemas are skipped. */
internal fun schemaList(keyword: (List<JsonSchema>) -> Keyword) = object : KeywordReader {
    override fun read(value: KsonValue, reading: KeywordReading): Keyword? {
        val schemas = reading.requireList() ?: return null
        return keyword(schemas.elements.indices.mapNotNull { reading.jsonSchema(path(it.toString())) })
    }

    override fun subschemaPaths(value: KsonValue) = schemasInList(value)
}

internal fun schemasInObject(value: KsonValue): List<List<ReferenceToken>> =
    (value as? KsonObject)?.propertyLookup.orEmpty().keys.map { path(it) }

internal fun schemasInList(value: KsonValue): List<List<ReferenceToken>> =
    (value as? KsonList)?.elements.orEmpty().indices.map { path(it.toString()) }

internal fun path(vararg tokens: String): List<ReferenceToken> = tokens.map(::ReferenceToken)
