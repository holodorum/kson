package org.kson.tooling.instancecontext

import org.kson.ast.AstNode
import org.kson.schema.SchemaDocument
import org.kson.schema.SchemaNode
import org.kson.value.EmbedBlock
import org.kson.value.KsonBoolean
import org.kson.value.KsonList
import org.kson.value.KsonNull
import org.kson.value.KsonNumber
import org.kson.value.KsonObject
import org.kson.value.KsonString
import org.kson.value.KsonValue
import org.kson.value.navigation.json_pointer.JsonPointer

/**
 * How the report writes what it refers to: instance pointers, schema pointers into the [attached] schema, and excerpts
 * of JSON.  An excerpt may be as long at every bound up to the default of 8000 bytes, and lengthens in proportion above
 * it.  [cut] tells whether any excerpt had to be cut to fit.
 */
internal class ReportText(private val attached: SchemaDocument, private val maxBytes: Int) {
    var cut = false
        private set

    fun instance(at: List<String>): String =
        "instance_pointer=" + JsonText.string(JsonPointer.fromTokens(at).pointerString)

    /**
     * The pointer to [schema].  Only a pointer into the attached schema is written as a `schema_pointer`; a schema in
     * another document, such as a meta-schema, is named by that document's URI with the pointer as its fragment.
     */
    fun schemaPointer(schema: SchemaNode): String {
        val pointer = schema.pointer.pointerString
        if (schema.document === attached) return "schema_pointer=" + JsonText.string(pointer)
        return "schema_pointer unavailable (not in the attached schema: " +
            JsonText.string("${schema.document.retrievalUri}#$pointer") + ")"
    }

    /** [value] as JSON of [defaultChars] characters at the default bound, marked where it had to be cut */
    fun excerpt(value: KsonValue, defaultChars: Int): String {
        val excerpt = JsonText.excerpt(value, defaultChars * maxOf(maxBytes, DEFAULT_BYTES) / DEFAULT_BYTES)
        if (!excerpt.whole) cut = true
        return excerpt.text
    }

    /** That excerpts marked `…` are not JSON, and how to see more of them where a larger bound allows it */
    fun cutNotice(): String = "Excerpts marked … were cut to fit and are not valid JSON" +
        if (maxBytes < InstanceContext.MAX_BYTES) "; max_bytes=${InstanceContext.MAX_BYTES} allows longer ones." else "."

    /** What kind of value [value] is, with its size or, for a scalar, the value itself */
    fun describe(value: KsonValue?): String = when (value) {
        is KsonObject -> "object with " + counted(value.propertyLookup.size, "key")
        is KsonList -> "array with " + counted(value.elements.size, "item")
        is KsonString -> "string " + excerpt(value, 80)
        is KsonNumber -> "number " + JsonText.literal(value)
        is KsonBoolean -> "boolean " + value.value
        is KsonNull -> "null"
        is EmbedBlock -> "embed block"
        null -> "value with syntax errors"
    }

    fun position(node: AstNode): String = node.location.start.let { "line ${it.line + 1}, column ${it.column + 1}" }

    private companion object {
        const val DEFAULT_BYTES = 8000
    }
}

