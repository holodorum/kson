package org.kson.schema.keywords

import org.kson.value.KsonValue
import org.kson.parser.MessageSink
import org.kson.schema.JsonSchema
import org.kson.schema.ValidationContext
import org.kson.schema.isValid
import org.kson.validation.SourceContext
import org.kson.validation.ValidationMode

/**
 * The `if` keyword: whether an instance is valid against [condition] decides which of the adjacent [Then] and [Else]
 * applies to it.  [condition] itself constrains nothing.
 */
class If internal constructor(val condition: JsonSchema) : Applicator {

    /** The validation outcome of [condition] */
    internal enum class Outcome {
        VALID,
        INVALID,

        /**
         * Valid so far, but not under full validation: `{required: [kind]}` accepts a value without `kind` only while
         * validation is partial.  This is KSON's addition, since JSON Schema has no partial validation.
         *
         * The [Else] applies, as under full validation, if it accepts the instance or is missing.  Otherwise the [Then]
         * does.  An [Else] that accepts the instance has nothing to report, so only the [Then] has work to do here.
         */
        INCOMPLETE
    }

    override fun validate(ksonValue: KsonValue, messageSink: MessageSink, context: ValidationContext) = Unit

    internal fun outcome(ksonValue: KsonValue, sourceContext: SourceContext): Outcome = when {
        !accepts(ksonValue, sourceContext) -> Outcome.INVALID
        sourceContext.mode == ValidationMode.FULL -> Outcome.VALID
        accepts(ksonValue, sourceContext.copy(mode = ValidationMode.FULL)) -> Outcome.VALID
        else -> Outcome.INCOMPLETE
    }

    private fun accepts(ksonValue: KsonValue, sourceContext: SourceContext): Boolean =
        condition.isValid(ksonValue, MessageSink(), sourceContext)
}
