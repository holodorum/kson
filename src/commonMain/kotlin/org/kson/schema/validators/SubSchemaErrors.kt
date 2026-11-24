package org.kson.schema.validators

import org.kson.parser.Location
import org.kson.parser.LoggedMessage
import org.kson.parser.MessageSink
import org.kson.parser.RelatedMessage
import org.kson.parser.RelatedMessages
import org.kson.parser.messages.MessageType
import org.kson.parser.messages.MessageType.SCHEMA_SUB_SCHEMA_ERROR
import org.kson.parser.messages.MessageType.SCHEMA_SUB_SCHEMA_ERRORS_LINE
import org.kson.parser.messages.MessageType.SCHEMA_SUB_SCHEMA_NO_FURTHER_ERRORS
import org.kson.parser.messages.asListArg
import org.kson.parser.messages.brief
import org.kson.parser.messages.schemaTitle
import org.kson.parser.messages.withoutSchemaTitle
import org.kson.parser.positionInText
import org.kson.value.KsonValue

/**
 * What a sub-schema [label]led by its name found, in [messageSink].  [schemaLocation] is where the sub-schema is
 * declared in the root document of the schema being applied, if it is.
 */
internal class LabelledMessageSink(val label: String, val messageSink: MessageSink, val schemaLocation: Location?)

/**
 * Lists under [heading] the errors that each of [subSchemas] logged and that are not among [reportedSeparately].  The
 * listing is about [value], and lies where its first line starts.  An error that names its schema by the sub-schema's
 * label leaves that title out, so that the listing names the sub-schema once, and errors that then read the same are
 * listed once.  A sub-schema with no error left is listed as saying so, as it may be the closest match.
 *
 * The listing's summary renders the same as nested bullets: one bullet per sub-schema, each of its errors on an
 * indented sub-bullet with a base-1 `(line:column)` location after its first line.  The further lines of an error, such
 * as a nested union's listing of its branches, are indented beneath its sub-bullet.
 *
 * Its entries give each sub-schema one line, at the sub-schema's place in the schema where known: its label, then its
 * errors, each in short where it has a short form and is about [value] or the value of one of its properties, and
 * otherwise in full with where it starts.  The entries of the listings that explain its errors follow, named after the
 * sub-schema.
 */
internal fun subSchemaErrors(
    heading: MessageType,
    subSchemas: List<LabelledMessageSink>,
    value: KsonValue,
    reportedSeparately: Set<LoggedMessage> = emptySet()
): RelatedMessages {
    val anchor = value.location.trimToFirstLine()
    val listed = subSchemas.map { listed(it, it.messageSink.loggedMessages() - reportedSeparately, value, anchor) }
    val summary = heading.create(listed.joinToString("\n") { it.bullet })
    return RelatedMessages(anchor, summary, listed.flatMap { it.entries })
}

/** What a listing says about one sub-schema: its [bullet] in the summary, and its [entries] */
private class Listed(val bullet: String, val entries: List<RelatedMessage>)

/** What a listing about [value], which lies at [anchor], says about [subSchema], given the [errors] left to list */
private fun listed(
    subSchema: LabelledMessageSink,
    errors: List<LoggedMessage>,
    value: KsonValue,
    anchor: Location
): Listed {
    val label = subSchema.label
    if (errors.isEmpty()) {
        val noFurtherErrors = SCHEMA_SUB_SCHEMA_NO_FURTHER_ERRORS.create(label).toString()
        return Listed("- $noFurtherErrors", listOf(RelatedMessage(anchor, noFurtherErrors, subSchema.schemaLocation)))
    }
    val errorsUnderLabel = errors.underLabel(label)
    val bullet = errorsUnderLabel.joinToString("\n", prefix = "- $label:\n") {
        val lines = it.fullText().lines()
        "    - ${lines.first()} ${it.location.positionInText()}" +
            lines.drop(1).joinToString("") { line -> "\n      $line" }
    }
    val line = SCHEMA_SUB_SCHEMA_ERRORS_LINE.create(label, errorsUnderLabel.map { it.inShortAbout(value) }.asListArg())
    val explaining = errorsUnderLabel.flatMap { it.relatedMessages() }
        .map { it.copy(text = SCHEMA_SUB_SCHEMA_ERROR.create(label, it.text).toString()) }
    return Listed(bullet, listOf(RelatedMessage(anchor, line.toString(), subSchema.schemaLocation)) + explaining)
}

/**
 * This error as a line that lists several names it: in short where it has a short form and is about [value] itself or
 * the value of one of its properties, as an error starts where what it is about starts, and otherwise in full, with
 * where it starts where that isn't where [value] starts
 */
internal fun LoggedMessage.inShortAbout(value: KsonValue): String {
    val start = location.start
    val properties = objectView(value)?.propertyMap?.values.orEmpty()
    val ofProperty = properties.firstOrNull { it.propValue.location.start == start }
    val aboutValue = start == value.location.start || properties.any { it.propName.location.start == start }
    val brief = if (aboutValue || ofProperty != null) message.brief(ofProperty?.propName?.value) else null
    return brief ?: if (aboutValue) message.toString() else "$message ${location.positionInText()}"
}

/** Returns this error as a listing names it under the label [label] of the sub-schema that logged it */
private fun LoggedMessage.underLabel(label: String): LoggedMessage =
    if (message.schemaTitle == label) copy(message = message.withoutSchemaTitle()) else this

/** Returns these errors as a listing names them under [label], each once */
private fun List<LoggedMessage>.underLabel(label: String): List<LoggedMessage> =
    MessageSink().also { sink -> forEach { sink.log(it.underLabel(label)) } }.loggedMessages()
