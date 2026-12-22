package org.kson.schema

import org.kson.parser.MessageSink
import org.kson.schema.keywords.Keyword
import org.kson.schema.keywords.Ref
import org.kson.schema.readers.LocatedValue
import org.kson.schema.readers.ValueReader
import org.kson.schema.readers.string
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

    /** The keywords of this draft by name, each with the reader of its value.  They are read in this order. */
    protected abstract val keywords: Map<String, ValueReader<Keyword>>

    /** Returns the properties of a schema object that apply in this draft */
    protected open fun propertiesThatApply(properties: Map<String, KsonValue>): Map<String, KsonValue> = properties

    fun schemaValue(value: KsonValue): SchemaValue {
        val properties = propertiesThatApply((value as? KsonObject)?.propertyLookup.orEmpty())
        return object : SchemaValue {
            override val value: KsonValue = value

            override val id: KsonString? = properties[$$"$id"] as? KsonString

            override val ref: KsonString? = properties[$$"$ref"] as? KsonString

            /** The paths that reading the keywords asks for a subschema at */
            override val subschemaPaths: List<List<ReferenceToken>>
                get() = buildList {
                    readKeywords(properties, MessageSink()) { path -> JsonBooleanSchema(true).also { add(path) } }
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
        val reference = properties[$$"$ref"] as? KsonString ?: return readSchema(properties, lookup, ref = null)
        return when (val resolution = lookup.schemaNamedBy(reference.value)) {
            is SchemaResolution.Found -> readSchema(properties, lookup, Ref(reference, resolution.target))
            is SchemaResolution.Failed -> NotASchema.DanglingRef(reference, resolution.failure)
        }
    }

    private fun readSchema(properties: Map<String, KsonValue>, lookup: SchemaLookup, ref: Ref?): JsonObjectSchema {
        val messageSink = MessageSink()
        // these two place the schema among others, so they are resolved before its keywords are read
        for (name in listOf($$"$ref", $$"$id")) {
            properties[name]?.let { string(LocatedValue(it, listOf(ReferenceToken(name)), messageSink, lookup::subschema)) }
        }
        val keywords = listOfNotNull(ref) + readKeywords(properties, messageSink, lookup::subschema)
        return JsonObjectSchema(messageSink.loggedMessages(), keywords)
    }

    private fun readKeywords(
        properties: Map<String, KsonValue>,
        messageSink: MessageSink,
        schemaAt: (path: List<ReferenceToken>) -> Subschema
    ): List<Keyword> = keywords.mapNotNull { (name, read) ->
        properties[name]?.let { read(LocatedValue(it, listOf(ReferenceToken(name)), messageSink, schemaAt)) }
    }
}

/** A value in a schema document, with the `$id`, `$ref` and subschema paths that apply to it in a draft */
internal interface SchemaValue {
    val value: KsonValue

    val id: KsonString?

    val ref: KsonString?

    val subschemaPaths: List<List<ReferenceToken>>
}
