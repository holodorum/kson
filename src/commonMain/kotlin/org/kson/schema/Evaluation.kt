package org.kson.schema

import org.kson.parser.LoggedMessage
import org.kson.parser.MessageSink
import org.kson.schema.validators.SchemaApplicator
import org.kson.schema.validators.SchemaAssertion
import org.kson.validation.SourceContext
import org.kson.validation.ValidationMode
import org.kson.value.KsonValue

/**
 * The record of a schema evaluated against [instance]: a [Step] for each of the schema's keywords, in the order
 * validation applies them.  The record goes on past a `type` the instance fails.
 */
internal class Evaluation(val instance: KsonValue, val steps: List<Step>) {
    // worked out when first read, as validation reads only some of them
    private var validCache: Boolean? = null
    private var partialOkCache: Boolean? = null

    /** Whether [instance] is valid against the schema as a finished document */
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
