package org.kson.schema

import org.kson.parser.LoggedMessage
import org.kson.parser.MessageSink
import org.kson.parser.messages.Message
import org.kson.parser.messages.MessageType
import org.kson.parser.messages.schemaTitle
import org.kson.parser.messages.withoutSchemaTitle
import org.kson.schema.validators.LabelledMessageSink
import org.kson.schema.validators.TypeValidator
import org.kson.schema.validators.reportUnionMatchFailure
import org.kson.value.KsonValue

/** Reports to [messageSink] what validating this record's instance finds wrong */
internal fun Evaluation.report(messageSink: MessageSink) {
    val failures = MessageSink()
    for (step in steps) {
        step.report(failures, this)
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
internal fun List<LoggedMessage>.withOneErrorPerMissingRequiredList(): List<LoggedMessage> {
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

/** Reports what validation finds wrong with the instance of [evaluation], this step's record, by this step */
internal fun Step.report(messageSink: MessageSink, evaluation: Evaluation) {
    when (this) {
        is Asserted -> report(messageSink)
        is AllOf -> report(messageSink)
        is Union -> report(messageSink, evaluation.instance)
        is Not -> report(messageSink, evaluation.instance)
        is Conditional -> report(messageSink, evaluation)
        is Properties -> report(messageSink)
        is Items -> report(messageSink)
        is Contains -> report(messageSink, evaluation.instance)
        is PropertyNames -> report(messageSink)
        is Dependencies -> report(messageSink)
        is Ref -> report(messageSink)
    }
}

private fun Asserted.report(messageSink: MessageSink) = messageSink.log(failures)

private fun AllOf.report(messageSink: MessageSink) = members.forEach { it.report(messageSink) }

private fun Union.report(messageSink: MessageSink, instance: KsonValue) {
    if (!exclusive) {
        if (branches.none { it.valid }) reportNoMatch(messageSink, instance)
        return
    }
    val matched = branches.filter { it.valid }
    when {
        matched.isEmpty() -> reportNoMatch(messageSink, instance)
        matched.size > 1 -> messageSink.error(
            instance.location.trimToFirstLine(),
            MessageType.SCHEMA_ONE_OF_MULTIPLE_MATCHES.create(
                matched.joinToString(", ") { it.schema.descriptionWithDefault() }
            )
        )
    }
}

private fun Union.reportNoMatch(messageSink: MessageSink, instance: KsonValue) {
    val attempts = branches.map { it.attempt(Evaluation::report) }
    reportUnionMatchFailure(branches.map { it.schema }, instance, messageSink, attempts, noMatch)
}

/** What [read] finds wrong with this record's instance, labelled as a union's report names the branch it tried */
internal fun Evaluation.attempt(read: (Evaluation, MessageSink) -> Unit): LabelledMessageSink = LabelledMessageSink(
    schema.descriptionWithDefault(),
    MessageSink().also { read(this, it) },
    (schema as? JsonObjectSchema)?.declaredAt()
)

/** What a union reports when its instance matches none of its branches */
internal val Union.noMatch: Message
    get() = if (exclusive) {
        MessageType.SCHEMA_ONE_OF_VALIDATION_FAILED.create()
    } else {
        MessageType.SCHEMA_ANY_OF_VALIDATION_FAILED.create()
    }

private fun Not.report(messageSink: MessageSink, instance: KsonValue) {
    if (negated.valid) {
        messageSink.error(instance.location, MessageType.SCHEMA_NOT_VALIDATION_FAILED.create())
    }
}

/** Reports the outcome that validation applies, or, where the document doesn't decide the `if` yet, [undecidedReport] */
private fun Conditional.report(messageSink: MessageSink, evaluation: Evaluation) {
    val undecided = undecidedReport(evaluation)
    if (undecided != null) messageSink.log(undecided) else appliedOutcome?.report(messageSink)
}

private fun Properties.report(messageSink: MessageSink) {
    declared.forEach { it.report(messageSink) }
    patterned.forEach { it.report(messageSink) }
    messageSink.log(rejected)
    additional.forEach { it.report(messageSink) }
}

private fun AdditionalProperty.report(messageSink: MessageSink) {
    if (!evaluation.valid) reportFailures(messageSink, MessageSink().also { evaluation.report(it) }.loggedMessages())
}

/** Reports [failures], what is wrong with the property's value, under a heading naming the property */
internal fun AdditionalProperty.reportFailures(messageSink: MessageSink, failures: List<LoggedMessage>) {
    val name = property.propName
    messageSink.error(
        name.location,
        MessageType.SCHEMA_ADDITIONAL_PROPERTY_SCHEMA_MISMATCH.create(name.value, evaluation.schema.descriptionWithDefault())
    )
    messageSink.log(failures)
}

private fun Items.report(messageSink: MessageSink) {
    leading.forEach { it.report(messageSink) }
    messageSink.log(rejected)
    additional.forEach { it.report(messageSink) }
}

private fun Contains.report(messageSink: MessageSink, instance: KsonValue) {
    if (!valid) {
        messageSink.error(instance.location, MessageType.SCHEMA_CONTAINS_VALIDATION_FAILED.create())
    }
}

private fun PropertyNames.report(messageSink: MessageSink) = names.forEach { it.report(messageSink) }

private fun Dependencies.report(messageSink: MessageSink) = dependencies.forEach { it.report(messageSink) }

private fun Dependency.report(messageSink: MessageSink) {
    when (this) {
        is RequiredDependency -> messageSink.log(failures)
        is SchemaDependency -> report(messageSink)
    }
}

private fun SchemaDependency.report(messageSink: MessageSink) {
    if (!evaluation.valid) reportFailures(messageSink, MessageSink().also { evaluation.report(it) }.loggedMessages())
}

/** Reports [failures], what is wrong with the object, each message saying which property makes the dependency apply */
internal fun SchemaDependency.reportFailures(messageSink: MessageSink, failures: List<LoggedMessage>) {
    val requiredByName = requiredBy.propName.value
    failures.forEach { logged ->
        val message = MessageType.SCHEMA_DEPENDENCIES_SCHEMA_ERROR.create(requiredByName, logged.message.toString())
        messageSink.log(logged.copy(message = message))
    }
}

private fun Ref.report(messageSink: MessageSink) {
    if (target != null) target.report(messageSink) else messageSink.log(unresolved)
}

internal fun MessageSink.log(messages: List<LoggedMessage>) = messages.forEach { log(it) }
