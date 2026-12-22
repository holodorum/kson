package org.kson.schema

import org.kson.parser.MessageSink
import org.kson.schema.keywords.Keyword
import org.kson.schema.readers.LocatedValue
import org.kson.schema.readers.ValueReader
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

            // a `$ref` can name an `$id` anywhere in the document, so every subschema is located before any is read
            override val subschemaPaths: List<List<ReferenceToken>>
                get() = SubschemaPathRecorder().also { readKeywords(properties, MessageSink(), it) }.paths
        }
    }

    /** Reads [value] as a subschema, finding its subschemas and `$ref` target through [lookup] */
    fun read(value: KsonValue, lookup: SchemaLookup): Subschema = when (value) {
        is KsonBoolean -> JsonBooleanSchema(value.value)
        is KsonObject -> readObject(propertiesThatApply(value.propertyLookup), lookup)
        else -> NotASchema.Unreadable(value)
    }

    private fun readObject(properties: Map<String, KsonValue>, lookup: SchemaLookup): Subschema {
        // a `$ref` applies the schema it names, so an object whose `$ref` names none cannot be loaded as a schema
        danglingRef(properties, lookup)?.let { return it }
        val messageSink = MessageSink()
        val keywords = readKeywords(properties, messageSink, lookup)
        return JsonObjectSchema(messageSink.loggedMessages(), keywords)
    }

    private fun danglingRef(properties: Map<String, KsonValue>, lookup: SchemaLookup): NotASchema.DanglingRef? {
        val ref = properties[$$"$ref"] as? KsonString ?: return null
        val resolution = lookup.schemaNamedBy(ref.value) as? SchemaResolution.Failed ?: return null
        return NotASchema.DanglingRef(ref, resolution.failure)
    }

    private fun readKeywords(
        properties: Map<String, KsonValue>,
        messageSink: MessageSink,
        lookup: SchemaLookup
    ): List<Keyword> = keywords.mapNotNull { (name, read) ->
        properties[name]?.let { read(LocatedValue(it, listOf(ReferenceToken(name)), messageSink, lookup)) }
    }
}

/**
 * Finds out where the subschemas of a schema object are.  Reading the object's keywords with this lookup records the
 * path of each subschema a reader asks for in [paths].  The reader gets a placeholder, not the real subschema.
 */
private class SubschemaPathRecorder : SchemaLookup {
    val paths = mutableListOf<List<ReferenceToken>>()

    override fun subschema(path: List<ReferenceToken>): Subschema {
        paths += path
        return JsonBooleanSchema(true)
    }

    override fun schemaNamedBy(ref: String) = SchemaResolution.Failed(RefResolution.NotFound)
}

/** A value in a schema document, with the `$id`, `$ref` and subschema paths that apply to it in a draft */
internal interface SchemaValue {
    val value: KsonValue

    val id: KsonString?

    val ref: KsonString?

    val subschemaPaths: List<List<ReferenceToken>>
}
