package org.kson.schema.validators

import org.kson.parser.LoggedMessage
import org.kson.validation.ValidationMode
import org.kson.value.*

/** A keyword that checks the instance itself, such as `minimum` or `required` */
internal interface SchemaAssertion : CompiledKeyword {
    /** What a failure of this assertion says about a document that may not be finished */
    val whenUnfinished: WhenUnfinished

    /** The ways [value] fails this assertion, each located where it occurs, or nothing if [value] passes */
    fun failures(value: KsonValue): List<LoggedMessage>
}

/** What an assertion's failure says about a document that may not be finished */
internal enum class WhenUnfinished {
    /** The failure stands however the document is finished, so [ValidationMode.PARTIAL] validation reports it */
    VERDICT,

    /**
     * More input can still satisfy the assertion, as a missing required property can still be typed, so the failure
     * only says the document is unfinished.  [ValidationMode.PARTIAL] validation doesn't report it.
     */
    REPAIRABLE;

    /** Whether validating in [mode] reports a failure */
    fun reportedIn(mode: ValidationMode): Boolean = mode == ValidationMode.FULL || this == VERDICT
}

/** The object that object keywords read in [value]: [value] itself, the object view of an embed block, or none */
internal fun objectView(value: KsonValue): KsonObject? = when (value) {
    is KsonObject -> value
    is EmbedBlock -> value.asKsonObject()
    else -> null
}

/** An assertion about numbers, which every other value passes */
internal abstract class JsonNumberValidator : SchemaAssertion {
    final override fun failures(value: KsonValue): List<LoggedMessage> =
        if (value is KsonNumber) numberFailures(value) else emptyList()

    abstract fun numberFailures(node: KsonNumber): List<LoggedMessage>
}

/** An assertion about arrays, which every other value passes */
internal abstract class JsonArrayValidator : SchemaAssertion {
    final override fun failures(value: KsonValue): List<LoggedMessage> =
        if (value is KsonList) arrayFailures(value) else emptyList()

    abstract fun arrayFailures(node: KsonList): List<LoggedMessage>
}

/** An assertion about objects, which reads an embed block as its object view and which every other value passes */
internal abstract class JsonObjectValidator : SchemaAssertion {
    final override fun failures(value: KsonValue): List<LoggedMessage> =
        objectView(value)?.let(::objectFailures) ?: emptyList()

    abstract fun objectFailures(node: KsonObject): List<LoggedMessage>
}

/** An assertion about strings, which reads an embed block's content and which every other value passes */
internal abstract class JsonStringValidator : SchemaAssertion {
    final override fun failures(value: KsonValue): List<LoggedMessage> = when (value) {
        is KsonString -> stringFailures(value)
        is EmbedBlock -> stringFailures(value.embedContent)
        else -> emptyList()
    }

    abstract fun stringFailures(node: KsonString): List<LoggedMessage>

    /**
     * Count Unicode code points in a string, not UTF-16 code units.
     * This is required by JSON Schema specification.
     */
    protected fun countCodePoints(str: String): Int {
        var count = 0
        var index = 0
        while (index < str.length) {
            val char = str[index]
            index += if (char.isHighSurrogate() && index + 1 < str.length && str[index + 1].isLowSurrogate()) {
                // This is a surrogate pair, count as one code point
                2
            } else {
                // Regular character, count as one code point
                1
            }
            count++
        }
        return count
    }
}
