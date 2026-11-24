package org.kson.schema

import org.kson.parser.LoggedMessage
import org.kson.parser.MessageSink
import org.kson.parser.messages.MessageType
import org.kson.schema.validators.LabelledMessageSink
import org.kson.schema.validators.TypeValidator
import org.kson.schema.validators.reportUnionMatchFailure
import org.kson.validation.SourceContext
import org.kson.validation.ValidationMode
import org.kson.value.KsonValue

/**
 * Reports to [messageSink] what validating this record's instance in [mode] finds wrong: the messages the validators
 * report, at the same locations and in the same order.
 */
internal fun Evaluation.report(messageSink: MessageSink, mode: ValidationMode) {
    for (step in steps) {
        step.report(messageSink, mode, instance)
        // the wrong type: nothing else can meaningfully be checked
        if (step is Asserted && step.assertion is TypeValidator && !step.valid) return
    }
}

/** Whether validating this record's instance in [mode] finds nothing wrong */
internal fun Evaluation.passes(mode: ValidationMode): Boolean =
    if (mode == ValidationMode.FULL) valid else partialOk

private fun Step.report(messageSink: MessageSink, mode: ValidationMode, instance: KsonValue) {
    when (this) {
        is Asserted -> if (assertion.whenUnfinished.reportedIn(mode)) messageSink.log(failures)
        is AllOf -> members.forEach { it.report(messageSink, mode) }
        is Union -> report(messageSink, mode, instance)
        is Not -> report(messageSink, mode, instance)
        is Conditional -> outcomeIn(mode)?.report(messageSink, mode)
        is Opaque -> applicator.validate(instance, messageSink, SourceContext(mode = mode))
    }
}

private fun Union.report(messageSink: MessageSink, mode: ValidationMode, instance: KsonValue) {
    val matched = branches.filter { it.passes(mode) }
    when {
        matched.isEmpty() -> reportNoMatch(messageSink, mode, instance)
        // a half-typed document may match several `oneOf` branches until the disambiguating value is typed
        matched.size > 1 && exclusive && mode == ValidationMode.FULL -> messageSink.error(
            instance.location.trimToFirstLine(),
            MessageType.SCHEMA_ONE_OF_MULTIPLE_MATCHES.create(
                matched.joinToString(", ") { it.schema.descriptionWithDefault() }
            )
        )
    }
}

private fun Union.reportNoMatch(messageSink: MessageSink, mode: ValidationMode, instance: KsonValue) {
    val attempts = branches.map { branch ->
        LabelledMessageSink(branch.schema.descriptionWithDefault(), MessageSink().also { branch.report(it, mode) })
    }
    val noMatch = if (exclusive) MessageType.SCHEMA_ONE_OF_VALIDATION_FAILED else MessageType.SCHEMA_ANY_OF_VALIDATION_FAILED
    reportUnionMatchFailure(
        branches.map { it.schema }, instance, messageSink, attempts, noMatch.create(), SourceContext(mode = mode)
    )
}

private fun Not.report(messageSink: MessageSink, mode: ValidationMode, instance: KsonValue) {
    if (mode == ValidationMode.FULL && negated.valid) {
        messageSink.error(instance.location, MessageType.SCHEMA_NOT_VALIDATION_FAILED.create())
    }
}

private fun MessageSink.log(messages: List<LoggedMessage>) = messages.forEach { error(it.location, it.message) }
