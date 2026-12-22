package org.kson.schema

import org.kson.parser.LoggedMessage
import org.kson.parser.messages.MessageType.SCHEMA_STRING_REQUIRED
import org.kson.schema.keywords.Keyword
import org.kson.schema.keywords.Ref
import org.kson.schema.readers.KeywordReader
import org.kson.schema.readers.KeywordReading
import org.kson.schema.readers.path
import org.kson.uri.UriReference
import org.kson.value.KsonBoolean
import org.kson.value.KsonObject
import org.kson.value.KsonString
import org.kson.value.KsonValue
import org.kson.value.navigation.json_pointer.ReferenceToken

/** A draft of JSON Schema */
internal abstract class Draft {
    /** The URI that names this draft in a schema document's `$schema` */
    abstract val uri: UriReference

    /** The meta-schemas a schema can reference without supplying them */
    abstract val metaSchemas: List<SchemaDocument>

    /** The reader of each keyword in this draft, by the keyword's name.  Keywords are read in this order. */
    protected abstract val keywords: Map<String, KeywordReader>

    /** Returns the properties of a schema object that apply in this draft */
    protected open fun propertiesThatApply(properties: Map<String, KsonValue>): Map<String, KsonValue> = properties

    fun schemaValue(value: KsonValue): SchemaValue {
        val properties = propertiesThatApply((value as? KsonObject)?.propertyLookup.orEmpty())
        return object : SchemaValue {
            override val value: KsonValue = value

            override val id: KsonString? = properties[$$"$id"] as? KsonString

            override val ref: KsonString? = properties[$$"$ref"] as? KsonString

            override val subschemaPaths: List<List<ReferenceToken>>
                get() = keywords.flatMap { (name, reader) ->
                    properties[name]?.let(reader::subschemaPaths).orEmpty().map { path(name) + it }
                }
        }
    }

    /** Reads [value] as a subschema, finding its subschemas and `$ref` target through [lookup] */
    fun read(value: KsonValue, lookup: SchemaLookup): Subschema = when (value) {
        is KsonBoolean -> JsonBooleanSchema(value.value)
        is KsonObject -> readObject(propertiesThatApply(value.propertyLookup), lookup)
        else -> NotASchema.Unreadable(value)
    }

    private fun readObject(properties: Map<String, KsonValue>, lookup: SchemaLookup): Subschema {
        val reference = properties[$$"$ref"] as? KsonString ?: return readKeywords(properties, lookup, ref = null)
        return when (val resolution = lookup.schemaNamedBy(reference.value)) {
            is SchemaResolution.Found -> readKeywords(properties, lookup, Ref(reference, resolution.target))
            is SchemaResolution.Failed -> NotASchema.DanglingRef(reference, resolution.failure)
        }
    }

    private fun readKeywords(properties: Map<String, KsonValue>, lookup: SchemaLookup, ref: Ref?): JsonObjectSchema {
        val found = mutableListOf<Keyword>()
        val errors = mutableListOf<LoggedMessage>()
        // these two place the schema among others, so they are resolved before its keywords are read
        for (name in listOf($$"$ref", $$"$id")) {
            val value = properties[name] ?: continue
            if (value !is KsonString) errors += LoggedMessage(value.location, SCHEMA_STRING_REQUIRED.create(name))
        }
        if (ref != null) found += ref
        for ((name, reader) in keywords) {
            val value = properties[name] ?: continue
            val reading = KeywordReading(name, value, lookup, reader.subschemaPaths(value).toSet())
            reader.read(value, reading)?.let { found += it }
            errors += reading.errors
        }
        return JsonObjectSchema(errors, found)
    }
}

/** A value in a schema document, with the `$id`, `$ref` and subschema paths that apply to it in a draft */
internal interface SchemaValue {
    val value: KsonValue

    val id: KsonString?

    val ref: KsonString?

    val subschemaPaths: List<List<ReferenceToken>>
}
