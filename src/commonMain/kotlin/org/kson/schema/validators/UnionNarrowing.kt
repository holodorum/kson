package org.kson.schema.validators

import org.kson.value.KsonObject
import org.kson.value.KsonValue
import org.kson.parser.LoggedMessage
import org.kson.parser.MessageSink
import org.kson.parser.RelatedMessages
import org.kson.parser.messages.Message
import org.kson.parser.messages.MessageType
import org.kson.parser.messages.MessageType.SCHEMA_OTHER_SUB_SCHEMA_ERRORS
import org.kson.parser.messages.MessageType.SCHEMA_SUB_SCHEMA_ERRORS
import org.kson.parser.messages.withoutSchemaTitle
import org.kson.schema.JsonObjectSchema
import org.kson.schema.JsonSchema
import org.kson.schema.Pins
import org.kson.validation.SourceContext
import org.kson.validation.ValidationMode

/**
 * Reports a document that matched no branch of a `oneOf` / `anyOf`, led by the branches that
 * matter by what the pins decide for an object document:
 *  - [Pins.None]: each rejected property gets one enum error listing the pinned values,
 *    and these lead instead of any branch.  With no such property, every branch leads.
 *  - [Pins.Pinned]: the chosen branches lead.
 *  - [Pins.Candidates]: the candidates that lead are those that know a property the document has and
 *    not every branch knows, or all of them if none do.  A branch *knows* a property it declares or
 *    requires, read through `$ref` and `allOf` by [JsonObjectSchema.knownProperties].
 *
 * Only discriminators decide in [ValidationMode.FULL] ([Pins.ofDiscriminators]), as a
 * lone optional pin is more likely a setting than a choice of branch.  That is a heuristic: a shared
 * optional setting qualifies too.  In [ValidationMode.PARTIAL] all pins decide
 * ([Pins.ofAll]), which can move the report from the object holding a half-typed
 * value onto the value itself.
 *
 * Every branch leads for a non-object document.
 *
 * Narrowing is a heuristic, so in [ValidationMode.FULL] it only orders the report: the leading
 * branches come first and every other branch is still listed.  A [ValidationMode.PARTIAL] report
 * stays narrow, keeping a half-typed value's error on the value.  At least one error is always
 * emitted.
 *
 * A [ValidationMode.FULL] report lists the branches in [LoggedMessage.related] listings of one error, not in errors of
 * their own: the no-match error when nothing is reported separately or the leading branches have errors besides, and
 * otherwise the first error reported separately.
 */
internal fun reportUnionMatchFailure(
    branches: List<JsonSchema>,
    ksonValue: KsonValue,
    messageSink: MessageSink,
    matchAttemptMessageSinks: List<LabelledMessageSink>,
    noMatchMessage: Message,
    sourceContext: SourceContext
) {
    // Find the branches the document most likely meant, or an enum error when no branch accepts a
    // pinned value
    val enumErrors = MessageSink()
    val leading = leadingBranches(branches, ksonValue, sourceContext.mode, enumErrors)
        .map { matchAttemptMessageSinks[it] }

    // Errors all the likely branches agree on are reported once, right where they occur
    val shared = errorsSharedBy(leading, sourceContext.mode)
    val reportedSeparately = enumErrors.loggedMessages().toSet() + shared.reported
    reportedSeparately.forEach { messageSink.log(it) }
    // the errors reported separately, also as each branch logged them
    val alreadyReported = reportedSeparately + shared.logged

    val anchor = ksonValue.location.trimToFirstLine()
    fun listing(heading: MessageType, subSchemas: List<LabelledMessageSink>) =
        messageSink.error(anchor, heading.create(subSchemaErrorSummary(subSchemas, emptySet())))

    // A draft report stays short
    if (sourceContext.mode == ValidationMode.PARTIAL) {
        if (reportedSeparately.isEmpty()) {
            messageSink.error(anchor, noMatchMessage)
            listing(SCHEMA_SUB_SCHEMA_ERRORS, leading)
        }
        return
    }

    // Then whatever else the likely branches complain about.  A union without branches only gets its no-match error.
    val leadingHaveUnreportedErrors = leading.any { (it.messageSink.loggedMessages() - alreadyReported).isNotEmpty() }
    val listings = mutableListOf<RelatedMessages>()
    val explained = if (reportedSeparately.isEmpty() || leadingHaveUnreportedErrors) {
        if (leading.isNotEmpty()) listings += subSchemaErrors(SCHEMA_SUB_SCHEMA_ERRORS, leading, anchor, alreadyReported)
        LoggedMessage(anchor, noMatchMessage)
    } else {
        reportedSeparately.first()
    }
    // And finally the remaining branches, so nothing is hidden: narrowing only decides the order
    val others = matchAttemptMessageSinks - leading.toSet()
    if (others.isNotEmpty()) {
        val heading = if (leading.isEmpty()) SCHEMA_SUB_SCHEMA_ERRORS else SCHEMA_OTHER_SUB_SCHEMA_ERRORS
        listings += subSchemaErrors(heading, others, anchor)
    }
    messageSink.log(explained.copy(related = listings))
}

/**
 * Finds the errors that every one of [subSchemas] logged.  Several sub-schemas share an error whichever schema each
 * names in it, as they are compared without that title, and it is reported once: as they logged it if it reads the
 * same in each, and otherwise without the title.  A single sub-schema's errors, and those of a
 * [ValidationMode.PARTIAL] report, are compared and reported as logged.  A shared error keeps the listings that explain
 * it in each sub-schema, and each such listing names the sub-schema it was found in.
 */
private fun errorsSharedBy(subSchemas: List<LabelledMessageSink>, mode: ValidationMode): SharedErrors {
    val withoutTitles = mode == ValidationMode.FULL && subSchemas.size > 1
    fun LoggedMessage.compared() = if (withoutTitles) copy(message = message.withoutSchemaTitle()) else this
    val shared = subSchemas.map { subSchema -> subSchema.messageSink.loggedMessages().map { it.compared() }.toSet() }
        .reduceOrNull { shared, next -> shared intersect next } ?: return SharedErrors(emptySet(), emptySet())
    val logged = subSchemas.flatMap { subSchema ->
        subSchema.messageSink.loggedMessages().filter { it.compared() in shared }.map { subSchema to it }
    }
    val messagesLogged = logged.groupBy({ (_, error) -> error.compared() }, { (_, error) -> error.message })
    val reported = MessageSink()
    for ((subSchema, error) in logged) {
        val compared = error.compared()
        val asReported = if (messagesLogged.getValue(compared).distinct().size == 1) error else compared
        reported.log(asReported.copy(related = error.related.map { it.foundIn(subSchema.label) }))
    }
    return SharedErrors(reported.loggedMessages().toSet(), logged.mapTo(mutableSetOf()) { (_, error) -> error })
}

/** The errors that sub-schemas share, each [reported] once, and [logged] as each sub-schema logged them */
private class SharedErrors(val reported: Set<LoggedMessage>, val logged: Set<LoggedMessage>)

/**
 * The indices of the [branches] that lead the report, per [reportUnionMatchFailure]; the enum errors
 * that lead instead are logged to [enumErrors].
 */
private fun leadingBranches(
    branches: List<JsonSchema>,
    ksonValue: KsonValue,
    mode: ValidationMode,
    enumErrors: MessageSink
): List<Int> {
    if (ksonValue !is KsonObject) {
        return branches.indices.toList()
    }
    val document = ksonValue.propertyLookup
    val pins = if (mode == ValidationMode.FULL) {
        Pins.ofDiscriminators(branches, ksonValue)
    } else {
        Pins.ofAll(branches, ksonValue)
    }
    return when (pins) {
        is Pins.None -> {
            pins.rejected.forEach { (property, allowedValues) ->
                reportEnumValueNotAllowed(document.getValue(property), enumErrors, allowedValues)
            }
            if (pins.rejected.isEmpty()) branches.indices.toList() else emptyList()
        }
        is Pins.Pinned -> pins.branches
        is Pins.Candidates -> {
            val known = branches.map { (it as? JsonObjectSchema)?.knownProperties() ?: emptySet() }
            presenceMatchedBranches(known, document.keys).filter { it in pins.branches }.ifEmpty { pins.branches }
        }
    }
}

private fun presenceMatchedBranches(known: List<Set<String>>, present: Set<String>): List<Int> {
    val distinguishing = known.flatten()
        .filterTo(mutableSetOf()) { property -> known.count { property in it } < known.size }
    return known.indices.filter { i -> known[i].any { it in distinguishing && it in present } }
}
