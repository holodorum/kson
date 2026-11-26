package org.kson.schema.validators

import org.kson.parser.Location
import org.kson.parser.LoggedMessage
import org.kson.parser.MessageSink
import org.kson.parser.RelatedMessage
import org.kson.parser.RelatedMessages
import org.kson.parser.messages.MessageType
import org.kson.parser.messages.MessageType.SCHEMA_SUB_SCHEMA_ERROR
import org.kson.parser.messages.MessageType.SCHEMA_SUB_SCHEMA_NO_FURTHER_ERRORS
import org.kson.parser.messages.schemaTitle
import org.kson.parser.messages.withoutSchemaTitle
import org.kson.parser.positionInText

internal class LabelledMessageSink(val label: String, val messageSink: MessageSink)

/**
 * Lists under [heading] the errors that each of [subSchemas] logged and that are not among [reportedSeparately].  The
 * listing is about the value at [anchor].  Each entry names an error after the sub-schema that logged it, and the
 * messages of the listings that explain an error follow it.  An error that names its schema by the sub-schema's label
 * leaves that title out, so that the listing names the sub-schema once, and errors that then read the same are listed
 * once.  A sub-schema with no error left gets an entry at [anchor] that says so, as it may be the closest match.
 *
 * The listing's summary renders the same as nested bullets: one bullet per sub-schema, each of its errors on an
 * indented sub-bullet with a base-1 `(line:column)` location after its first line.  The further lines of an error, such
 * as a nested union's listing of its branches, are indented beneath its sub-bullet.
 */
internal fun subSchemaErrors(
    heading: MessageType,
    subSchemas: List<LabelledMessageSink>,
    anchor: Location,
    reportedSeparately: Set<LoggedMessage> = emptySet()
): RelatedMessages {
    val listed = subSchemas.map { listed(it.label, it.messageSink.loggedMessages() - reportedSeparately, anchor) }
    val summary = heading.create(listed.joinToString("\n") { it.bullet })
    return RelatedMessages(anchor, summary, listed.flatMap { it.entries })
}

/** What a listing says about one sub-schema: its [bullet] in the summary, and its [entries] */
private class Listed(val bullet: String, val entries: List<RelatedMessage>)

/** What a listing about the value at [anchor] says about the sub-schema [label], given the [errors] left to list */
private fun listed(label: String, errors: List<LoggedMessage>, anchor: Location): Listed {
    if (errors.isEmpty()) {
        val noFurtherErrors = SCHEMA_SUB_SCHEMA_NO_FURTHER_ERRORS.create(label).toString()
        return Listed("- $noFurtherErrors", listOf(RelatedMessage(anchor, noFurtherErrors)))
    }
    val errorsUnderLabel = errors.underLabel(label)
    val bullet = errorsUnderLabel.joinToString("\n", prefix = "- $label:\n") {
        val lines = it.fullText().lines()
        "    - ${lines.first()} ${it.location.positionInText()}" +
            lines.drop(1).joinToString("") { line -> "\n      $line" }
    }
    val entries = errorsUnderLabel
        .flatMap { listOf(RelatedMessage(it.location, it.message.toString())) + it.relatedMessages() }
        .map { it.copy(text = SCHEMA_SUB_SCHEMA_ERROR.create(label, it.text).toString()) }
    return Listed(bullet, entries)
}

/** Returns this error as a listing names it under the label [label] of the sub-schema that logged it */
private fun LoggedMessage.underLabel(label: String): LoggedMessage =
    if (message.schemaTitle == label) copy(message = message.withoutSchemaTitle()) else this

/** Returns these errors as a listing names them under [label], each once */
private fun List<LoggedMessage>.underLabel(label: String): List<LoggedMessage> =
    MessageSink().also { sink -> forEach { sink.log(it.underLabel(label)) } }.loggedMessages()
