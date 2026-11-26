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
 * listing is about the value at [anchor], and its summary renders the errors as [subSchemaErrorSummary] does.  Each
 * entry names an error after the sub-schema that logged it, and the messages of the listings that explain an error
 * follow it.  An error that names its schema by the sub-schema's label leaves that title out, in its entry and in the
 * summary, so that the listing names the sub-schema once, and errors that then read the same are listed once.  A
 * sub-schema with no error left gets an entry at [anchor] that says so.
 */
internal fun subSchemaErrors(
    heading: MessageType,
    subSchemas: List<LabelledMessageSink>,
    anchor: Location,
    reportedSeparately: Set<LoggedMessage> = emptySet()
): RelatedMessages {
    val remaining = remainingErrors(subSchemas, reportedSeparately)
        .map { (label, errors) -> label to errors.underLabel(label) }
    val entries = remaining.flatMap { (label, errors) ->
        if (errors.isEmpty()) {
            listOf(RelatedMessage(anchor, SCHEMA_SUB_SCHEMA_NO_FURTHER_ERRORS.create(label).toString()))
        } else {
            errors.flatMap { listOf(RelatedMessage(it.location, it.message.toString())) + it.relatedMessages() }
                .map { it.copy(text = SCHEMA_SUB_SCHEMA_ERROR.create(label, it.text).toString()) }
        }
    }
    return RelatedMessages(anchor, heading.create(bullets(remaining)), entries)
}

/**
 * The errors [subSchemas] logged, less any [reportedSeparately], rendered as nested bullets: one
 * bullet per sub-schema, each of its errors on an indented sub-bullet with a base-1 `(line:column)`
 * location after its first line.  The further lines of an error, such as a nested union's listing of its branches, are
 * indented beneath its sub-bullet.  A sub-schema with no error left still gets a bullet saying so, as
 * it may be the closest match.
 */
internal fun subSchemaErrorSummary(
    subSchemas: List<LabelledMessageSink>,
    reportedSeparately: Set<LoggedMessage>
): String = bullets(remainingErrors(subSchemas, reportedSeparately))

/** Pairs the label of each of [subSchemas] with the errors it logged that are not among [reportedSeparately] */
private fun remainingErrors(
    subSchemas: List<LabelledMessageSink>,
    reportedSeparately: Set<LoggedMessage>
): List<Pair<String, List<LoggedMessage>>> =
    subSchemas.map { it.label to (it.messageSink.loggedMessages() - reportedSeparately) }

private fun bullets(remaining: List<Pair<String, List<LoggedMessage>>>): String =
    remaining.joinToString("\n") { (label, errors) ->
        if (errors.isEmpty()) {
            "- ${SCHEMA_SUB_SCHEMA_NO_FURTHER_ERRORS.create(label)}"
        } else {
            errors.joinToString("\n", prefix = "- $label:\n") {
                val lines = it.fullText().lines()
                "    - ${lines.first()} ${it.location.positionInText()}" +
                    lines.drop(1).joinToString("") { line -> "\n      $line" }
            }
        }
    }

/** Returns this error as a listing names it under the label [label] of the sub-schema that logged it */
private fun LoggedMessage.underLabel(label: String): LoggedMessage =
    if (message.schemaTitle == label) copy(message = message.withoutSchemaTitle()) else this

/** Returns these errors as a listing names them under [label], each once */
private fun List<LoggedMessage>.underLabel(label: String): List<LoggedMessage> =
    MessageSink().also { sink -> forEach { sink.log(it.underLabel(label)) } }.loggedMessages()
