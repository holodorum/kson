package org.kson.schema

import org.kson.parser.Location
import org.kson.parser.LoggedMessage
import org.kson.parser.MessageSink
import org.kson.parser.messages.Message
import org.kson.schema.keywords.Keyword
import org.kson.schema.keywords.Ref
import org.kson.uri.UriReference
import org.kson.value.KsonObject
import org.kson.value.KsonString
import org.kson.value.KsonValue

/**
 * Reads keywords of a draft from a schema object: one keyword, or several that go together, as `if` with `then` and
 * `else`.  It gives none for a keyword the schema object lacks or whose value has the wrong type, and may give none at
 * all, as the reader that checks `$id` does.  A value that should be a schema and is none still gives the keyword,
 * holding a [MalformedSchema].
 */
internal fun interface KeywordReader {
    fun read(reading: SchemaReading): List<Keyword>

    /**
     * The JSON Pointer tokens from a schema object to each subschema under this reader's keyword, where the schema
     * object's [properties] apply.  A value there is a subschema even where [read] reads no keyword from it, as
     * under a `then` without an `if`.  [read] can read a subschema only at one of these paths.
     */
    fun subschemaPaths(properties: Map<String, KsonValue>): List<List<String>> = emptyList()
}

/**
 * The reading of [properties], properties of the schema object [schemaObject] at [place], whose base URI is
 * [baseUri].  It gives a [KeywordReader] the values of [properties], the schemas below them and the [keywords] read
 * before it, and collects the [errors].
 */
internal class SchemaReading(
    private val place: SchemaPlace,
    private val schemaObject: KsonObject,
    private val properties: Map<String, KsonValue>,
    private val baseUri: UriReference,
    private val indexedDocuments: IndexedSchemaDocuments
) {
    private val messageSink = MessageSink()
    private val keywordsRead = mutableListOf<Keyword>()

    /** The paths the reader now reading has declared, which [subschema] holds it to */
    private var declaredPaths: Lazy<Set<List<String>>> = lazyOf(emptySet())

    /** The keywords read so far, in the order they were read */
    val keywords: List<Keyword> get() = keywordsRead

    /** What the readers found wrong, and what was found wrong in the subschemas they read, in reading order */
    val errors: List<LoggedMessage> get() = messageSink.loggedMessages()

    /** The value of the property [name] among [properties], or null when there is none */
    operator fun get(name: String): KsonValue? = properties[name]

    operator fun contains(name: String): Boolean = name in properties

    fun error(location: Location, message: Message) = messageSink.error(location, message)

    /** The schema at [tokens] below the schema object.  Its errors become errors of this reading. */
    fun subschema(vararg tokens: String): JsonSchema {
        val path = tokens.toList()
        check(path in declaredPaths.value) { "A reader read the subschema at $path without declaring its path" }
        val schema = indexedDocuments.schemaAt(place.below(path))
        schema.errors.forEach { error(it.location, it.message) }
        return schema
    }

    /** The `$ref` keyword for [reference].  A reference that names no schema becomes an error of this reading. */
    fun ref(reference: KsonString): Ref {
        val ref = Ref(reference, baseUri, indexedDocuments)
        ref.unresolvedRef?.let { SchemaParser.reportUnresolvedRef(it, messageSink) }
        return ref
    }

    /** Reads with each of [readers] in turn and gives every keyword read */
    fun read(readers: List<KeywordReader>): List<Keyword> {
        readers.forEach { reader ->
            declaredPaths = lazy { reader.subschemaPaths(properties).toSet() }
            keywordsRead.addAll(reader.read(this))
        }
        return keywords
    }

    /** The schema with the [keywords] and the [errors] of this reading and with [keywordsBesideRef] */
    fun schema(keywordsBesideRef: Lazy<List<Keyword>>) =
        JsonObjectSchema(schemaObject, baseUri, errors, keywords, keywordsBesideRef)
}
