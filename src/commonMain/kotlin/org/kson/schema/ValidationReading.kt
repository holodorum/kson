package org.kson.schema

import org.kson.parser.LoggedMessage
import org.kson.parser.MessageSink
import org.kson.parser.messages.MessageType
import org.kson.parser.messages.schemaTitle
import org.kson.parser.messages.withoutSchemaTitle
import org.kson.schema.validators.LabelledMessageSink
import org.kson.schema.validators.TypeValidator
import org.kson.schema.validators.reportUnionMatchFailure
import org.kson.validation.SourceContext
import org.kson.validation.ValidationMode
import org.kson.value.KsonValue

/** Reports to [messageSink] what validating this record's instance in [mode] finds wrong */
internal fun Evaluation.report(messageSink: MessageSink, mode: ValidationMode) {
    val failures = MessageSink()
    for (step in steps) {
        step.report(failures, mode, instance)
        // the wrong type: nothing else can meaningfully be checked
        if (step is Asserted && step.assertion is TypeValidator && !step.valid) break
    }
    messageSink.log(failures.loggedMessages().withOneErrorPerMissingRequiredList())
}

/**
 * Returns these failures with one `required` error for each place and list of missing properties, as several schemas
 * that require the same properties of one object, such as a variant and the base it extends, would otherwise each
 * report them.  The error kept is the first that names its schema, or else the first.
 */
private fun List<LoggedMessage>.withOneErrorPerMissingRequiredList(): List<LoggedMessage> {
    val kept = mutableListOf<LoggedMessage>()
    val indexOfMissingList = HashMap<LoggedMessage, Int>()
    for (failure in this) {
        val missingList = failure.takeIf { it.message.type == MessageType.SCHEMA_REQUIRED_PROPERTY_MISSING }
            ?.let { it.copy(message = it.message.withoutSchemaTitle()) }
        val index = missingList?.let { indexOfMissingList[it] }
        if (index == null) {
            missingList?.let { indexOfMissingList[it] = kept.size }
            kept += failure
        } else {
            val first = kept[index]
            val named = if (first.message.schemaTitle == null && failure.message.schemaTitle != null) failure else first
            kept[index] = named.copy(related = (first.related + failure.related).distinct())
        }
    }
    return kept
}

/** Whether validating this record's instance in [mode] finds nothing wrong */
internal fun Evaluation.passes(mode: ValidationMode): Boolean =
    if (mode == ValidationMode.FULL) valid else partialOk

private fun Step.report(messageSink: MessageSink, mode: ValidationMode, instance: KsonValue) {
    when (this) {
        is Asserted -> report(messageSink, mode)
        is AllOf -> report(messageSink, mode)
        is Union -> report(messageSink, mode, instance)
        is Not -> report(messageSink, mode, instance)
        is Conditional -> report(messageSink, mode)
        is Properties -> report(messageSink, mode)
        is Items -> report(messageSink, mode)
        is Contains -> report(messageSink, mode, instance)
        is PropertyNames -> report(messageSink, mode)
        is Dependencies -> report(messageSink, mode)
        is Ref -> report(messageSink, mode)
    }
}

private fun Asserted.report(messageSink: MessageSink, mode: ValidationMode) {
    if (assertion.whenUnfinished.reportedIn(mode)) messageSink.log(failures)
}

private fun AllOf.report(messageSink: MessageSink, mode: ValidationMode) =
    members.forEach { it.report(messageSink, mode) }

private fun Union.report(messageSink: MessageSink, mode: ValidationMode, instance: KsonValue) {
    if (!exclusive) {
        if (branches.none { it.passes(mode) }) reportNoMatch(messageSink, mode, instance)
        return
    }
    val matched = branches.filter { it.passes(mode) }
    when {
        matched.isEmpty() -> reportNoMatch(messageSink, mode, instance)
        matched.size > 1 && mode == ValidationMode.FULL -> messageSink.error(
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

private fun Conditional.report(messageSink: MessageSink, mode: ValidationMode) =
    outcomeIn(mode)?.report(messageSink, mode)

private fun Properties.report(messageSink: MessageSink, mode: ValidationMode) {
    declared.forEach { it.report(messageSink, mode) }
    patterned.forEach { it.report(messageSink, mode) }
    messageSink.log(rejected)
    additional.forEach { it.report(messageSink, mode) }
}

/** Reports what is wrong with the property's value under a heading naming the property */
private fun AdditionalProperty.report(messageSink: MessageSink, mode: ValidationMode) {
    if (evaluation.passes(mode)) return
    val name = property.propName
    messageSink.error(
        name.location,
        MessageType.SCHEMA_ADDITIONAL_PROPERTY_SCHEMA_MISMATCH.create(name.value, evaluation.schema.descriptionWithDefault())
    )
    messageSink.log(MessageSink().also { evaluation.report(it, mode) }.loggedMessages())
}

private fun Items.report(messageSink: MessageSink, mode: ValidationMode) {
    leading.forEach { it.report(messageSink, mode) }
    messageSink.log(rejected)
    additional.forEach { it.report(messageSink, mode) }
}

private fun Contains.report(messageSink: MessageSink, mode: ValidationMode, instance: KsonValue) {
    if (mode == ValidationMode.FULL && !valid) {
        messageSink.error(instance.location, MessageType.SCHEMA_CONTAINS_VALIDATION_FAILED.create())
    }
}

private fun PropertyNames.report(messageSink: MessageSink, mode: ValidationMode) =
    names.forEach { it.report(messageSink, mode) }

private fun Dependencies.report(messageSink: MessageSink, mode: ValidationMode) =
    dependencies.forEach { it.report(messageSink, mode) }

private fun Dependency.report(messageSink: MessageSink, mode: ValidationMode) {
    when (this) {
        is RequiredDependency -> if (mode == ValidationMode.FULL) messageSink.log(failures)
        is SchemaDependency -> report(messageSink, mode)
    }
}

/** Reports what is wrong with the object, each message saying which property makes the dependency apply */
private fun SchemaDependency.report(messageSink: MessageSink, mode: ValidationMode) {
    if (evaluation.passes(mode)) return
    val requiredByName = requiredBy.propName.value
    MessageSink().also { evaluation.report(it, mode) }.loggedMessages().forEach { logged ->
        val message = MessageType.SCHEMA_DEPENDENCIES_SCHEMA_ERROR.create(requiredByName, logged.message.toString())
        messageSink.log(logged.copy(message = message))
    }
}

private fun Ref.report(messageSink: MessageSink, mode: ValidationMode) {
    if (target != null) target.report(messageSink, mode) else messageSink.log(unresolved)
}

private fun MessageSink.log(messages: List<LoggedMessage>) = messages.forEach { log(it) }
