package org.kson.schema

import org.kson.parser.LoggedMessage
import org.kson.parser.MessageSink
import org.kson.parser.RelatedMessage
import org.kson.parser.RelatedMessages
import org.kson.parser.behavior.StringUnquoted
import org.kson.parser.messages.Message
import org.kson.parser.messages.MessageType
import org.kson.parser.messages.asListArg
import org.kson.schema.validators.RequiredValidator
import org.kson.schema.validators.TypeValidator
import org.kson.schema.validators.inShortAbout
import org.kson.schema.validators.toDisplayString
import org.kson.value.KsonString
import org.kson.value.KsonValue

/**
 * What validation reports for this conditional, a step of [owner], where its `if` holds only because the instance lacks
 * properties the `if` tests, so that the document doesn't decide it yet (see [Evaluation.condition]), and the instance
 * fails `then`.  What `then` finds wrong with the instance itself, such as a missing property it requires, isn't
 * reported as if the author had chosen `then`: one error names the properties the `if` waits for instead, with a line
 * for what each case finds.  What `then` finds wrong with the parts of the instance is reported as validation finds it.
 * Where [owner]'s own `required` reports the properties missing, nothing is reported, as setting them comes first.
 *
 * Null, so that the outcome is reported as validation finds it, where the `if` is decided, or doesn't hold, or the
 * instance passes `then`, and where no property the instance lacks explains why the `if` is undecided: as when it lacks
 * a property of a property it has, or the `if` tests it through `anyOf`, `oneOf` or `not`, or its name can't be written
 * in the error.
 */
internal fun Conditional.undecidedReport(owner: Evaluation): List<LoggedMessage>? {
    val failedThen = appliedOutcome?.takeIf { condition.valid && !it.valid } ?: return null
    val unset = awaitedProperties() ?: return null
    if (owner.requiresItself(unset)) return emptyList()
    val itself = MessageSink()
    val parts = MessageSink()
    failedThen.reportApart(itself, parts)
    val aboutItself = itself.loggedMessages().withOneErrorPerMissingRequiredList()
    if (aboutItself.isEmpty()) return parts.loggedMessages()
    return listOf(undecidedError(owner, unset, failedThen, aboutItself)) + parts.loggedMessages()
}

/**
 * The properties the instance lacks that the `if`, which holds, waits for, so that the document doesn't decide it yet;
 * null where there are none, and where the name of one can't be written in an error
 */
private fun Conditional.awaitedProperties(): List<String>? {
    val unset = condition.unsetProperties().takeIf { it.isNotEmpty() && it.all(::canBeWritten) } ?: return null
    return unset.takeIf { condition.condition == Decision.UNDECIDED }
}

/**
 * The error that names the [unset] properties the `if` waits for.  Its lines say what [failedThen] finds wrong with the
 * instance itself, [aboutItself], and, where the values the `if` pins tell when `else` applies, what `else` finds wrong
 * with it.  The listings that explain those errors follow, named after their case.
 */
private fun Conditional.undecidedError(
    owner: Evaluation,
    unset: List<String>,
    failedThen: Evaluation,
    aboutItself: List<LoggedMessage>
): LoggedMessage {
    val message = MessageType.SCHEMA_IF_UNDECIDED.create(unset.asListArg())
    val property = unset.singleOrNull()
    val thenPins = property?.let { condition.schema.pinsOf(it) }.orEmpty()
    val thenValues = thenPins.written()
    val thenCase = if (property == null || thenValues.isEmpty()) {
        MessageType.SCHEMA_IF_CASE_WHILE_UNSET.create(unset.asListArg())
    } else {
        MessageType.SCHEMA_IF_CASE_VALUES.create(property, thenValues.asListArg())
    }
    val cases = mutableListOf(caseLine(thenCase, aboutItself, failedThen))
    val explaining = aboutItself.flatMap { it.related }.map { it.foundIn(thenCase.toString()) }.toMutableList()
    val failedElse = otherwise?.takeIf { property != null && thenValues.isNotEmpty() && !it.valid }
    if (property != null && failedElse != null) {
        val elseErrors = MessageSink().also { failedElse.reportApart(it, parts = null) }.loggedMessages()
            .withOneErrorPerMissingRequiredList()
        // an `else` that is itself an `if` waiting for the same properties says what its own cases find
        val chained = elseErrors.singleOrNull()?.takeIf { it.message == message }
        if (chained != null) {
            cases += chained.relatedMessages()
        } else {
            val elseValues = (owner.schema.pinsOf(property) - thenPins).written()
            val elseCase = if (elseValues.isEmpty()) {
                MessageType.SCHEMA_IF_CASE_OTHERWISE.create()
            } else {
                MessageType.SCHEMA_IF_CASE_VALUES.create(property, elseValues.asListArg())
            }
            cases += caseLine(elseCase, elseErrors, failedElse)
            explaining += elseErrors.flatMap { it.related }.map { it.foundIn(elseCase.toString()) }
        }
    }

    val anchor = condition.instance.location.trimToFirstLine()
    val summary = MessageType.SCHEMA_IF_CASES.create(unset.asListArg(), cases.map { it.text }.asListArg())
    return LoggedMessage(anchor, message, listOf(RelatedMessages(anchor, summary, cases)) + explaining)
}

/**
 * The line for one [case] of an undecided `if`: the case, then the [errors] its [outcome] finds, each in short where it
 * can be, at where the outcome's schema is declared where that is known
 */
private fun caseLine(case: Message, errors: List<LoggedMessage>, outcome: Evaluation): RelatedMessage {
    val instance = outcome.instance
    val line =
        MessageType.SCHEMA_SUB_SCHEMA_ERRORS_LINE.create(case.toString(), errors.map { it.inShortAbout(instance) }.asListArg())
    return RelatedMessage(
        instance.location.trimToFirstLine(),
        line.toString(),
        (outcome.schema as? JsonObjectSchema)?.declaredAt()
    )
}

/**
 * Reports what validation finds wrong with this record's instance, as [report] does but apart: what the schemas of its
 * parts find, by `properties`, `items` and `propertyNames`, to [parts], or nowhere if that is null, and what the rest
 * finds wrong with the instance itself to [itself]
 */
private fun Evaluation.reportApart(itself: MessageSink, parts: MessageSink?) {
    for (step in steps) {
        when (step) {
            is AllOf -> step.members.forEach { it.reportApart(itself, parts) }
            is Ref -> step.target?.reportApart(itself, parts) ?: step.report(itself, this)
            is Properties, is Items, is PropertyNames -> parts?.let { step.report(it, this) }
            else -> step.report(itself, this)
        }
        // the wrong type: nothing else can meaningfully be checked
        if (step is Asserted && step.assertion is TypeValidator && !step.valid) break
    }
}

/** Whether this record's schema itself, by its own `required`, reports each of [properties] missing */
private fun Evaluation.requiresItself(properties: List<String>): Boolean = steps.any { step ->
    val required = (step as? Asserted)?.assertion as? RequiredValidator ?: return@any false
    required.checkedValue(instance)?.let(required::missing)?.containsAll(properties) == true
}

/**
 * The properties the instance lacks that leave [Evaluation.condition] undecided: those the schema declares that decide
 * nothing until the instance has them (see [Properties.unset]), read through `allOf` and `$ref`
 */
private fun Evaluation.unsetProperties(): List<String> = steps.flatMap { step ->
    when (step) {
        is Properties -> step.unset
        is AllOf -> step.members.flatMap { it.unsetProperties() }
        is Ref -> step.target?.unsetProperties().orEmpty()
        else -> emptyList()
    }
}.distinct()

/** The values this schema, read with the schemas it composes, pins [property] to by `const` or `enum`, if any */
private fun JsonSchema.pinsOf(property: String): Set<KsonValue> =
    (this as? JsonObjectSchema)?.pinnedProperties(setOf(property))?.get(property).orEmpty()

/** These values as a KSON document writes them, or none if one of them can't be written in a message */
private fun Set<KsonValue>.written(): List<String> = map { it.asWritten() }.takeIf { it.all(::canBeWritten) }.orEmpty()

/** This value as a KSON document writes it: a string without quotes where KSON reads it so */
private fun KsonValue.asWritten(): String =
    if (this is KsonString && StringUnquoted.isUnquotable(value)) value else toDisplayString()

/** Whether [text] can be written as an item of a list in a message: in backticks, on one line, and not empty */
private fun canBeWritten(text: String): Boolean = text.isNotEmpty() && '\n' !in text && '`' !in text
