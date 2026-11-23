package org.kson.schema

import org.kson.parser.LoggedMessage
import org.kson.parser.MessageSink
import org.kson.schema.validators.TypeValidator
import org.kson.validation.SourceContext
import org.kson.validation.ValidationMode

/**
 * Reports to [messageSink] what validating this record's instance in [mode] finds wrong: the messages the validators
 * report, at the same locations and in the same order.
 */
internal fun Evaluation.report(messageSink: MessageSink, mode: ValidationMode) {
    for (step in steps) {
        step.report(messageSink, mode)
        // the wrong type: nothing else can meaningfully be checked
        if (step is Asserted && step.assertion is TypeValidator && !step.valid) return
    }
}

/** Whether validating this record's instance in [mode] finds nothing wrong */
internal fun Evaluation.passes(mode: ValidationMode): Boolean =
    if (mode == ValidationMode.FULL) valid else partialOk

private fun Step.report(messageSink: MessageSink, mode: ValidationMode) {
    when (this) {
        is Asserted -> if (assertion.whenUnfinished.reportedIn(mode)) messageSink.log(failures)
        is Opaque -> applicator.validate(instance, messageSink, SourceContext(mode = mode))
    }
}

private fun MessageSink.log(messages: List<LoggedMessage>) = messages.forEach { error(it.location, it.message) }
