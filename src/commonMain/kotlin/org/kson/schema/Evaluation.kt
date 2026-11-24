package org.kson.schema

import org.kson.parser.LoggedMessage
import org.kson.parser.MessageSink
import org.kson.schema.validators.SchemaApplicator
import org.kson.schema.validators.SchemaAssertion
import org.kson.validation.SourceContext
import org.kson.validation.ValidationMode
import org.kson.value.KsonValue

/**
 * The record of [schema] evaluated against [instance]: a [Step] for each of the schema's keywords, in the order
 * validation applies them.  Every subschema that applies is evaluated, whatever the others find, and the record goes
 * on past a `type` the instance fails.
 */
internal class Evaluation(val schema: JsonSchema, val instance: KsonValue, val steps: List<Step>) {
    // worked out when first read, as validation reads only some of them
    private var validCache: Boolean? = null
    private var partialOkCache: Boolean? = null

    /** Whether [instance] is valid against [schema] as a finished document */
    val valid: Boolean
        get() = validCache ?: steps.all { it.valid }.also { validCache = it }

    /** Whether [ValidationMode.PARTIAL] validation finds nothing wrong with [instance] */
    val partialOk: Boolean
        get() = partialOkCache ?: steps.all { it.partialOk }.also { partialOkCache = it }
}

/** What one keyword of a schema found in the instance */
internal sealed interface Step {
    /** Whether the keyword holds for a finished document */
    val valid: Boolean

    /** Whether [ValidationMode.PARTIAL] validation finds nothing wrong with the keyword */
    val partialOk: Boolean
}

/** The [failures] that [assertion] found */
internal class Asserted(val assertion: SchemaAssertion, val failures: List<LoggedMessage>) : Step {
    override val valid: Boolean get() = failures.isEmpty()
    override val partialOk: Boolean get() = valid || !assertion.whenUnfinished.reportedIn(ValidationMode.PARTIAL)
}

/** `allOf`: the evaluation of each of its [members] that compiles */
internal class AllOf(val members: List<Evaluation>) : Step {
    override val valid: Boolean get() = members.all { it.valid }
    override val partialOk: Boolean get() = members.all { it.partialOk }
}

/** `anyOf`, or `oneOf` if [exclusive]: the evaluation of each of its [branches] that compiles, in declared order */
internal class Union(val exclusive: Boolean, val branches: List<Evaluation>) : Step {
    override val valid: Boolean get() = if (exclusive) branches.count { it.valid } == 1 else branches.any { it.valid }

    // a half-typed document may match several `oneOf` branches until the disambiguating value is typed
    override val partialOk: Boolean get() = branches.any { it.partialOk }
}

/** `not`: the evaluation of the subschema the instance must fail, as a finished document */
internal class Not(val negated: Evaluation) : Step {
    override val valid: Boolean get() = !negated.valid

    // a half-typed value that satisfies the subschema may still diverge from it once finished
    override val partialOk: Boolean get() = true
}

/**
 * `if`, `then` and `else`: the evaluation of the [condition], and of whichever of the outcomes [then] and [otherwise]
 * are declared, both evaluated whatever the condition finds
 */
internal class Conditional(val condition: Evaluation, val then: Evaluation?, val otherwise: Evaluation?) : Step {
    override val valid: Boolean get() = outcomeIn(ValidationMode.FULL)?.valid ?: true
    override val partialOk: Boolean get() = outcomeIn(ValidationMode.PARTIAL)?.partialOk ?: true

    /** The outcome that validating in [mode] applies, or null if that outcome isn't declared */
    fun outcomeIn(mode: ValidationMode): Evaluation? = when (mode) {
        ValidationMode.FULL -> if (condition.valid) then else otherwise
        ValidationMode.PARTIAL -> partialOutcome()
    }

    /**
     * As for a finished document, except where the condition holds only because partial validation skips a check such
     * as `required`: such a value gets the `else` too, provided the `else` finds nothing wrong with it or is missing.
     */
    private fun partialOutcome(): Evaluation? = when {
        !condition.partialOk -> otherwise
        condition.valid -> then
        otherwise?.partialOk != false -> otherwise
        else -> then
    }
}

/** An [applicator] whose subschemas aren't recorded, so that validating [instance] with it decides the step */
internal class Opaque(val applicator: SchemaApplicator, val instance: KsonValue) : Step {
    override val valid: Boolean by lazy { reportsNothing(ValidationMode.FULL) }
    override val partialOk: Boolean by lazy { reportsNothing(ValidationMode.PARTIAL) }

    private fun reportsNothing(mode: ValidationMode): Boolean {
        val messageSink = MessageSink()
        applicator.validate(instance, messageSink, SourceContext(mode = mode))
        return !messageSink.hasMessages()
    }
}
