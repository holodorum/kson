package org.kson.schema.validators

import org.kson.parser.LoggedMessage
import org.kson.validation.ValidationMode
import org.kson.value.*

/** A keyword that checks the instance itself, such as `minimum` or `required` */
internal interface SchemaAssertion : CompiledKeyword {
    /** What this assertion's outcome says about a document that may not be finished */
    val whenUnfinished: WhenUnfinished

    /**
     * Returns the value this assertion checks in [value]: [value] itself unless the assertion says otherwise, or null
     * if the assertion checks nothing in a value of that type
     */
    fun checkedValue(value: KsonValue): KsonValue? = value

    /** The ways [value] fails this assertion, each located where it occurs, or nothing if [value] passes */
    fun failures(value: KsonValue): List<LoggedMessage>
}

/**
 * What an assertion's outcome says about a document that may not be finished: one whose author may add more to it,
 * and may still be typing a scalar value in it
 */
internal enum class WhenUnfinished {
    /** The outcome stands, except while the checked value holds the scalar being typed, which can still change it */
    VERDICT,

    /**
     * The outcome stands even while a scalar inside the checked value is being typed, which changes neither the
     * value's type nor how many items or properties it has
     */
    SETTLED,

    /**
     * A pass stands, but more input can still satisfy a failure, as a missing required property can still be typed,
     * so a failure only says the document is unfinished.  [ValidationMode.PARTIAL] validation doesn't report it.
     */
    REPAIRABLE,

    /**
     * A failure is [REPAIRABLE] and a pass is a [VERDICT]: typing can lengthen a string that is too short, and
     * shorten one that is long enough
     */
    REPAIRABLE_VERDICT,

    /**
     * `uniqueItems`: two equal items that don't hold the scalar being typed fail it however the document is finished.
     * Otherwise the outcome is a [VERDICT].
     */
    UNIQUE_ITEMS;

    /** Whether validating in [mode] reports a failure */
    fun reportedIn(mode: ValidationMode): Boolean =
        mode == ValidationMode.FULL || (this != REPAIRABLE && this != REPAIRABLE_VERDICT)
}

/** The object that object keywords read in [value]: [value] itself, the object view of an embed block, or none */
internal fun objectView(value: KsonValue): KsonObject? = when (value) {
    is KsonObject -> value
    is EmbedBlock -> value.asKsonObject()
    else -> null
}

/** An assertion about numbers, which every other value passes */
internal abstract class JsonNumberValidator : SchemaAssertion {
    final override fun checkedValue(value: KsonValue): KsonNumber? = value as? KsonNumber

    final override fun failures(value: KsonValue): List<LoggedMessage> =
        checkedValue(value)?.let(::numberFailures) ?: emptyList()

    abstract fun numberFailures(node: KsonNumber): List<LoggedMessage>
}

/** An assertion about arrays, which every other value passes */
internal abstract class JsonArrayValidator : SchemaAssertion {
    final override fun checkedValue(value: KsonValue): KsonList? = value as? KsonList

    final override fun failures(value: KsonValue): List<LoggedMessage> =
        checkedValue(value)?.let(::arrayFailures) ?: emptyList()

    abstract fun arrayFailures(node: KsonList): List<LoggedMessage>
}

/** An assertion about objects, which reads an embed block as its object view and which every other value passes */
internal abstract class JsonObjectValidator : SchemaAssertion {
    final override fun checkedValue(value: KsonValue): KsonObject? = objectView(value)

    final override fun failures(value: KsonValue): List<LoggedMessage> =
        checkedValue(value)?.let(::objectFailures) ?: emptyList()

    abstract fun objectFailures(node: KsonObject): List<LoggedMessage>
}

/** An assertion about strings, which reads an embed block's content and which every other value passes */
internal abstract class JsonStringValidator : SchemaAssertion {
    final override fun checkedValue(value: KsonValue): KsonString? = when (value) {
        is KsonString -> value
        is EmbedBlock -> value.embedContent
        else -> null
    }

    final override fun failures(value: KsonValue): List<LoggedMessage> =
        checkedValue(value)?.let(::stringFailures) ?: emptyList()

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
