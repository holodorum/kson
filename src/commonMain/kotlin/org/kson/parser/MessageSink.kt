package org.kson.parser

import org.kson.stdlibx.collections.toImmutableList
import org.kson.parser.messages.Message
import org.kson.parser.messages.MessageSeverity
import org.kson.parser.messages.MessageType

/**
 * A [message] about what is at [location], and the [related] listings that explain it, such as what each branch of
 * a failed `oneOf` found wrong.
 *
 * Two logged messages are equal when they say the same about the same place: what explains a message does not make
 * it a different one.
 */
data class LoggedMessage(
    val location: Location,
    val message: Message,
    val related: List<RelatedMessages> = emptyList()
) {
    /** [message], then each of [related] as text, for readers that show only text */
    fun fullText(): String = message.toString() + related.joinToString("") { "\n${it.text()}" }

    /** The messages of [related], each once, for readers that show them beside [message] */
    fun relatedMessages(): List<RelatedMessage> = related.flatMap { it.messages() }.distinct()

    override fun equals(other: Any?): Boolean =
        other is LoggedMessage && location == other.location && message == other.message

    override fun hashCode(): Int = 31 * location.hashCode() + message.hashCode()

    companion object {
        /**
         * Print a user-friendly version of a [List] of [LoggedMessage].
         *
         * Note: locations are output as base-1 indexed firstLine/firstColumn/lastLine/lastColumn numbers
         * following [the gnu standard](https://www.gnu.org/prep/standards/html_node/Errors.html)
         * for this sort of output
         */
        fun print(loggedMessages: List<LoggedMessage>): String {
            return loggedMessages.joinToString("\n") { loggedMessage ->
                val location = loggedMessage.location
                val severityLabel = when (loggedMessage.message.type.severity) {
                    MessageSeverity.ERROR -> "Error"
                    MessageSeverity.WARNING -> "Warning"
                }
                "$severityLabel:${location.start}" +
                        " - ${location.end}, ${
                            loggedMessage.fullText()
                        }"
            }
        }
    }
}

/**
 * A listing that explains a [LoggedMessage], such as what each branch of a failed `oneOf` found.  The listing is about
 * the value at [location].  [summary] is its heading followed by what it lists, as text for readers that show only
 * text, and [entries] are what it lists for readers that show them beside the message.  [path] names the branches of
 * outer unions the listing was found in, outermost first.
 */
data class RelatedMessages(
    val location: Location,
    val summary: Message,
    val entries: List<RelatedMessage>,
    val path: List<String> = emptyList()
) {
    /** The heading, named after [path] and followed by where [location] starts, then what the listing lists */
    fun text(): String {
        val lines = summary.toString().lines()
        return "${named(lines.first())} ${location.positionInText()}" + lines.drop(1).joinToString("") { "\n$it" }
    }

    /** The [entries], each named after [path]: a reader that shows them beside the message needs no heading */
    fun messages(): List<RelatedMessage> = entries.map { it.copy(text = named(it.text)) }

    /** This listing as found in the branch [label] of an outer union */
    fun foundIn(label: String): RelatedMessages = copy(path = listOf(label) + path)

    private fun named(text: String): String =
        path.foldRight(text) { label, named -> MessageType.SCHEMA_SUB_SCHEMA_ERROR.create(label, named).toString() }
}

/**
 * One message of a [RelatedMessages], which [text] says about what is at [location].  Where it is about a schema
 * declared in the root document of the schema being applied, such as a union's branch, [schemaLocation] is where that
 * schema is in that document.
 */
data class RelatedMessage(val location: Location, val text: String, val schemaLocation: Location? = null)

/** Where this location starts, as a listing writes it in its text: `(line:column)`, counting from 1 */
internal fun Location.positionInText(): String = "(${start.line + 1}:${start.column + 1})"

/**
 * Collects messages (errors and warnings) during parsing and validation
 */
class MessageSink {
    private val messages = LinkedHashMap<LoggedMessage, LoggedMessage>()

    fun error(location: Location, message: Message) {
        log(LoggedMessage(location, message))
    }

    /**
     * Logs [message].  A message equal to one logged before is not logged again: the earlier one keeps its place and
     * gains whatever of [message]'s [LoggedMessage.related] it lacks.
     */
    fun log(message: LoggedMessage) {
        val logged = messages[message]
        messages[message] = logged?.copy(related = (logged.related + message.related).distinct()) ?: message
    }

    fun hasErrors(): Boolean {
        return messages.keys.any { it.message.type.severity == MessageSeverity.ERROR }
    }

    fun hasMessages(): Boolean {
        return messages.isNotEmpty()
    }

    /**
     * Return the list of all [LoggedMessage]s sent to this [MessageSink],
     * in the order they were logged
     */
    fun loggedMessages(): List<LoggedMessage> {
        return messages.values.toList().toImmutableList()
    }
}
