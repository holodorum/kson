package org.kson.tooling.instancecontext

import org.kson.value.EmbedBlock
import org.kson.value.KsonBoolean
import org.kson.value.KsonList
import org.kson.value.KsonNull
import org.kson.value.KsonNumber
import org.kson.value.KsonObject
import org.kson.value.KsonString
import org.kson.value.KsonValue

/** The JSON text of a value, cut to fit a length.  [whole] is false when something was cut, and then [text] is not JSON. */
internal class Excerpt(val text: String, val whole: Boolean)

/**
 * Values written as JSON text.  Unicode stays readable: only quotes, backslashes, control characters and unpaired
 * UTF-16 surrogates are escaped, so the text is valid JSON and encodes as UTF-8.  An embed block is written as the
 * string of its content.
 *
 * Not core's [org.kson.ast.renderForJsonString], which escapes every character outside the Basic Multilingual Plane
 * and leaves unpaired surrogates as they are.
 */
internal object JsonText {
    /**
     * The attempts [excerpt] makes, from the whole value down.  Each gives the depth at which containers collapse and
     * the length at which strings are cut.
     */
    private val ATTEMPTS = listOf(
        Int.MAX_VALUE to Int.MAX_VALUE, Int.MAX_VALUE to 120, 6 to 80, 4 to 80, 3 to 60, 2 to 60, 1 to 40
    )

    /** Returns [value] as a JSON string literal. */
    fun string(value: String): String = buildString {
        append('"')
        var index = 0
        while (index < value.length) {
            val char = value[index]
            when {
                char == '"' -> append("\\\"")
                char == '\\' -> append("\\\\")
                char == '\n' -> append("\\n")
                char == '\r' -> append("\\r")
                char == '\t' -> append("\\t")
                char.isHighSurrogate() && index + 1 < value.length && value[index + 1].isLowSurrogate() -> {
                    append(char).append(value[index + 1])
                    index++
                }
                char.code < 0x20 || char.isSurrogate() -> append("\\u").append(char.code.toString(16).padStart(4, '0'))
                else -> append(char)
            }
            index++
        }
        append('"')
    }

    /** Returns [value] as compact JSON. */
    fun literal(value: KsonValue): String =
        Writer(collapseDepth = Int.MAX_VALUE, stringLimit = Int.MAX_VALUE, budget = Int.MAX_VALUE)
            .also { it.write(value, 0) }.text

    /**
     * Returns [value] as compact JSON of at most about [maxChars] characters.  When the whole value does not fit, long
     * strings are cut and nested containers collapse to their size, deepest first, until it fits.  If even the most
     * collapsed form is too long, only the first members are kept.  Each cut is marked with `…`, so an excerpt that was
     * cut is not JSON.
     */
    fun excerpt(value: KsonValue, maxChars: Int): Excerpt {
        // each attempt cuts more than the one before, which was too long, so only the first can be whole
        for ((index, attempt) in ATTEMPTS.withIndex()) {
            val writer = Writer(attempt.first, attempt.second, maxChars)
            if (writer.write(value, 0)) return Excerpt(writer.text, whole = index == 0)
        }
        return Excerpt(firstMembers(value, maxChars), whole = false)
    }

    /** Returns the members of [value] that fit in [maxChars], each collapsed, followed by a count of the rest. */
    private fun firstMembers(value: KsonValue, maxChars: Int): String {
        val members = when (value) {
            is KsonObject -> value.propertyLookup.entries.map { (key, member) -> string(key) + ":" + collapsed(member) }
            is KsonList -> value.elements.map(::collapsed)
            else -> return collapsed(value)
        }
        val (open, close, unit) = if (value is KsonObject) Triple("{", "}", "key") else Triple("[", "]", "item")
        val text = StringBuilder(open)
        var shown = 0
        for (member in members) {
            val rest = counted(members.size - shown - 1, unit)
            if (text.length + member.length + rest.length + 4 > maxChars) break
            if (shown > 0) text.append(',')
            text.append(member)
            shown++
        }
        if (shown < members.size) text.append(if (shown > 0) ",…+" else "…+").append(counted(members.size - shown, unit))
        return text.append(close).toString()
    }

    private fun collapsed(value: KsonValue): String =
        Writer(collapseDepth = 0, stringLimit = 40, budget = Int.MAX_VALUE).also { it.write(value, 0) }.text

    /**
     * Writes compact JSON into one buffer.  It collapses containers [collapseDepth] deep, cuts strings longer than
     * [stringLimit], and gives up once the text is longer than [budget] characters.
     */
    private class Writer(private val collapseDepth: Int, private val stringLimit: Int, private val budget: Int) {
        private val out = StringBuilder()
        val text: String get() = out.toString()

        /** Writes [value], which sits [depth] containers deep.  Returns false once the text is longer than the budget. */
        fun write(value: KsonValue, depth: Int): Boolean {
            when (value) {
                is KsonObject -> if (!writeObject(value, depth)) return false
                is KsonList -> if (!writeList(value, depth)) return false
                is KsonString -> writeString(value.value)
                is EmbedBlock -> writeString(value.embedContent.value)
                is KsonNumber -> out.append(value.value.asString)
                is KsonBoolean -> out.append(value.value)
                is KsonNull -> out.append("null")
            }
            return out.length <= budget
        }

        private fun writeObject(value: KsonObject, depth: Int): Boolean {
            val entries = value.propertyLookup.entries
            if (depth >= collapseDepth && entries.isNotEmpty()) {
                out.append("{…").append(counted(entries.size, "key")).append('}')
                return true
            }
            out.append('{')
            for ((index, entry) in entries.withIndex()) {
                if (index > 0) out.append(',')
                out.append(string(entry.key)).append(':')
                if (!write(entry.value, depth + 1)) return false
            }
            out.append('}')
            return true
        }

        private fun writeList(value: KsonList, depth: Int): Boolean {
            if (depth >= collapseDepth && value.elements.isNotEmpty()) {
                out.append("[…").append(counted(value.elements.size, "item")).append(']')
                return true
            }
            out.append('[')
            for ((index, element) in value.elements.withIndex()) {
                if (index > 0) out.append(',')
                if (!write(element, depth + 1)) return false
            }
            out.append(']')
            return true
        }

        private fun writeString(value: String) {
            if (value.length <= stringLimit) {
                out.append(string(value))
            } else {
                // half of a surrogate pair is no character, so a cut keeps the pair whole
                val splitsPair = value[stringLimit - 1].isHighSurrogate() && value[stringLimit].isLowSurrogate()
                out.append(string(value.take(if (splitsPair) stringLimit - 1 else stringLimit))).append('…')
            }
        }
    }
}

/** Returns [size] and [unit], in the plural unless [size] is 1, such as "1 key" or "3 keys". */
internal fun counted(size: Int, unit: String): String = "$size $unit" + if (size == 1) "" else "s"
