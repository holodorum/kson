package org.kson.schema.readers

import org.kson.parser.MessageSink
import org.kson.parser.messages.Message
import org.kson.schema.Reference
import org.kson.schema.SchemaLookup
import org.kson.schema.Subschema
import org.kson.schema.SchemaResolution
import org.kson.value.KsonString
import org.kson.value.KsonValue
import org.kson.value.navigation.json_pointer.ReferenceToken

/**
 * A [value] in a schema, with what a [ValueReader] needs to know about where it is
 *
 * @param path the path to this value from the schema object that has it, which starts with the name of a keyword
 * @param messageSink receives what is wrong with this value
 * @param lookup finds the schemas below that schema object, and the ones its references name
 */
internal class LocatedValue(
    val value: KsonValue,
    private val path: List<ReferenceToken>,
    private val messageSink: MessageSink,
    private val lookup: SchemaLookup
) {
    /** The name of the keyword whose value this is, or is part of */
    private val keyword: String get() = path.first().name

    /** The [value] that this list or object holds at [token], its index or property name */
    fun child(token: String, value: KsonValue) =
        LocatedValue(value, path + ReferenceToken(token), messageSink, lookup)

    /** This value as a schema, or the error in its place.  Reports the errors in it either way. */
    fun schemaOrError(): Subschema = lookup.subschema(path).also { schema ->
        schema.errors.forEach { messageSink.error(it.location, it.message) }
    }

    /** This value as a reference to a schema, or null if it is not a string or names no schema */
    fun reference(): Reference? = (value as? KsonString)?.let { ref ->
        (lookup.schemaNamedBy(ref.value) as? SchemaResolution.Found)?.let { Reference(ref, it.target) }
    }

    /** Reports this value with [error], and gives null for a reader to give in turn */
    fun report(error: ErrorMessage): Nothing? {
        messageSink.error(value.location, error(keyword))
        return null
    }
}

/** Makes the message that reports a value, given the name of the keyword the value is in */
internal typealias ErrorMessage = (keyword: String) -> Message
