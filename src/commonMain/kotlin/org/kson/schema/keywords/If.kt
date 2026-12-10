package org.kson.schema.keywords

import org.kson.value.KsonValue
import org.kson.parser.MessageSink
import org.kson.schema.JsonSchema
import org.kson.schema.isValid
import org.kson.schema.takeUnlessNoSchema
import org.kson.validation.SourceContext
import org.kson.validation.ValidationMode

/**
 * The `if` keyword with the `then` and `else` beside it, which have no effect without it: [then] applies to an
 * instance that is valid by [condition], and [else] to one that is not.  The [condition] decides which, and
 * constrains nothing itself.
 *
 * @param then the `then` schema, or null when the schema has none
 * @param else the `else` schema, or null when the schema has none
 */
class If internal constructor(val condition: JsonSchema, val then: JsonSchema?, val `else`: JsonSchema?) : Applicator {

    override fun validate(ksonValue: KsonValue, messageSink: MessageSink, sourceContext: SourceContext) {
        val ifHolds = condition.takeUnlessNoSchema()?.isValid(ksonValue, MessageSink(), sourceContext) ?: return
        val branch = when (sourceContext.mode) {
            ValidationMode.FULL -> if (ifHolds) then else `else`
            ValidationMode.PARTIAL -> partialValidationBranch(ksonValue, sourceContext, ifHolds)
        }
        branch?.validate(ksonValue, messageSink, sourceContext)
    }

    /**
     * The branch full validation applies, except where the `if` holds only because partial validation skips
     * constraints such as `required` (`if: {required: [kind]}` holds for a value without `kind`).  Such a value gets
     * the `else`, as under full validation, provided the `else` accepts it or is missing.
     *
     * @param ifHolds whether the `if` holds under partial validation
     */
    private fun partialValidationBranch(
        ksonValue: KsonValue,
        sourceContext: SourceContext,
        ifHolds: Boolean
    ): JsonSchema? = when {
        !ifHolds -> `else`
        condition.isValid(ksonValue, MessageSink(), sourceContext.copy(mode = ValidationMode.FULL)) -> then
        `else`?.isValid(ksonValue, MessageSink(), sourceContext) != false -> `else`
        else -> then
    }
}
