package org.kson.schema.validators

import org.kson.parser.Location
import org.kson.parser.LoggedMessage
import org.kson.parser.MessageSink
import org.kson.parser.RelatedMessage
import org.kson.parser.RelatedMessages
import org.kson.parser.messages.MessageType
import org.kson.parser.messages.MessageType.SCHEMA_SUB_SCHEMA_ERROR
import org.kson.parser.messages.MessageType.SCHEMA_SUB_SCHEMA_NO_FURTHER_ERRORS
import org.kson.parser.positionInText

internal class LabelledMessageSink(val label: String, val messageSink: MessageSink)

/**
 * Lists under [heading] the errors that each of [subSchemas] logged and that are not among [reportedSeparately].  The
 * listing is about the value at [anchor], and its summary renders the errors as [subSchemaErrorSummary] does.  Each
 * entry names an error after the sub-schema that logged it, and the messages of the listings that explain an error
 * follow it.  A sub-schema with no error left gets an entry at [anchor] that says so.
 */
internal fun subSchemaErrors(
    heading: MessageType,
    subSchemas: List<LabelledMessageSink>,
    anchor: Location,
    reportedSeparately: Set<LoggedMessage> = emptySet()
): RelatedMessages {
    val remaining = remainingErrors(subSchemas, reportedSeparately)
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
