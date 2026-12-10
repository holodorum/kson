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
}

/**
 * The reading of the schema object [schemaObject] at [place], under [baseUri].  It gives a [KeywordReader] the
 * values of the schema object, the schemas below it and the [keywords] read before it, and collects the [errors].
 */
internal class SchemaReading(
    private val place: SchemaPlace,
    schemaObject: KsonObject,
    private val baseUri: UriReference,
    private val indexedDocuments: IndexedSchemaDocuments
) {
    private val properties = schemaObject.propertyLookup
    private val messageSink = MessageSink()
    private val keywordsRead = mutableListOf<Keyword>()

    /** The keywords read so far, in the order they were read */
    val keywords: List<Keyword> get() = keywordsRead

    /** What the readers found wrong, and what was found wrong in the subschemas they read, in reading order */
    val errors: List<LoggedMessage> get() = messageSink.loggedMessages()

    /** The value of the property [name] of the schema object, or null when it has none */
    operator fun get(name: String): KsonValue? = properties[name]

    operator fun contains(name: String): Boolean = name in properties

    fun error(location: Location, message: Message) = messageSink.error(location, message)

    /** The schema at [tokens] below the schema object.  Its errors become errors of this reading. */
    fun subschema(vararg tokens: String): JsonSchema {
        val schema = indexedDocuments.schemaAt(place.below(tokens.toList()))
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
        readers.forEach { keywordsRead.addAll(it.read(this)) }
        return keywords
    }
}
