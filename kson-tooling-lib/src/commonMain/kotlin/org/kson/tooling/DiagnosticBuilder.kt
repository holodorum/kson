package org.kson.tooling

import org.kson.AstParseResult
import org.kson.CoreCompileConfig
import org.kson.KsonCore
import org.kson.ast.AstNode
import org.kson.ast.KsonRootImpl
import org.kson.ast.KsonValueNodeError
import org.kson.ast.ListElementNodeImpl
import org.kson.ast.ListNode
import org.kson.ast.ObjectNode
import org.kson.ast.ObjectPropertyNodeImpl
import org.kson.parser.Location
import org.kson.parser.LoggedMessage
import org.kson.parser.MessageSink
import org.kson.parser.messages.MessageSeverity
import org.kson.parser.messages.MessageType
import org.kson.schema.AuthoringRegion
import org.kson.schema.JsonSchema
import org.kson.validation.SourceContext
import org.kson.value.toKsonValueOrNull

/**
 * Validates a KSON document and returns [DiagnosticMessage]s.
 *
 * If a schema is provided and parses, validation includes any schema violations in addition to the document's own
 * diagnostics, also for a document with syntax errors (see [schemaMessages]). If the schema has problems of its own,
 * it cannot validate anything: a [MessageType.SCHEMA_UNUSABLE] is reported on the document.
 */
internal object DiagnosticBuilder {

    fun build(content: String, schemaContent: String?, sourceContext: SourceContext): List<DiagnosticMessage> {
        if (schemaContent == null) {
            return documentDiagnostics(content, sourceContext)
        }

        val schemaParseResult = KsonCore.parseSchema(schemaContent)
        val jsonSchema = schemaParseResult.jsonSchema
        return if (jsonSchema != null && schemaParseResult.messages.isEmpty()) {
            documentDiagnostics(content, sourceContext, jsonSchema)
        } else {
            listOf(schemaUnusableDiagnostic(schemaParseResult.messages)) + documentDiagnostics(content, sourceContext)
        }
    }

    private fun documentDiagnostics(
        content: String,
        sourceContext: SourceContext,
        jsonSchema: JsonSchema? = null
    ): List<DiagnosticMessage> {
        val parseResult = KsonCore.parseToAst(content, CoreCompileConfig(sourceContext = sourceContext))
        val schemaMessages = jsonSchema?.let { schemaMessages(it, parseResult, sourceContext) }.orEmpty()
        return (parseResult.messages + schemaMessages).map { toDiagnosticMessage(it) }
    }

    /**
     * What [jsonSchema] finds wrong with the document [parseResult] parsed. A document with syntax errors is validated
     * as far as it parsed, leaving out what more input at its syntax errors may still put right.
     */
    private fun schemaMessages(
        jsonSchema: JsonSchema,
        parseResult: AstParseResult,
        sourceContext: SourceContext
    ): List<LoggedMessage> {
        val messageSink = MessageSink()
        val ksonValue = parseResult.ksonValue
        if (ksonValue != null) {
            jsonSchema.validate(ksonValue, messageSink, sourceContext)
        } else {
            val root = (parseResult.ast as? KsonRootImpl)?.rootNode ?: return emptyList()
            val parsedPart = root.toKsonValueOrNull() ?: return emptyList()
            jsonSchema.validateUnfinished(parsedPart, messageSink, syntaxErrorRegions(parseResult, root))
        }
        return messageSink.loggedMessages()
    }

    /**
     * A region at each syntax error that [parseResult] found in the document whose root value is [root]. A region
     * that directly follows an object or list that nothing closes continues it, as KSON ends a plain object or dash
     * list where no further entry of it starts. A deceptive indentation error's region is the whole entry or value
     * whose indentation it marks, as where that belongs is in doubt. An unclosed object or list keeps what it read,
     * so its region lies where its closer is missing (see [whereCloserIsMissing]).
     */
    private fun syntaxErrorRegions(parseResult: AstParseResult, root: AstNode): List<AuthoringRegion> =
        parseResult.messages.filter { it.message.type.severity == MessageSeverity.ERROR }.map { error ->
            if (error.message.type in unclosedContainer) {
                // the error spans the object or list the parser read
                return@map AuthoringRegion(whereCloserIsMissing(root, error.location))
            }
            val start = error.location.startOffset
            val misplaced =
                if (error.message.type in deceptiveIndentation) outermostNodeStartingAt(root, start) else null
            val tokenBefore = parseResult.lexedTokens.lastOrNull { it.lexeme.location.endOffset <= start }
            val continued = tokenBefore?.let { unclosedContainerEndingAt(root, it.lexeme.location.endOffset) }
            AuthoringRegion(misplaced?.location ?: error.location, continued?.location)
        }

    /** The errors for an object or list that no `}`, `]` or `>` closes */
    private val unclosedContainer = setOf(MessageType.OBJECT_NO_CLOSE, MessageType.LIST_NO_CLOSE)

    /**
     * Where the unclosed object or list at [container], in the document whose root value is [root], is missing its
     * closer.  Lacking it, the object or list reads on to the end of the document, or to a closer meant for what holds
     * it, so an entry it read from a line no deeper than the entry holding it looks meant for what holds it: the
     * closer is missing before the first such entry, in the object or list or in one it ends with.  Without such an
     * entry the closer is missing at its end, a point that it holds, as does the value it read last, which may still
     * be being typed.
     */
    private fun whereCloserIsMissing(root: AstNode, container: Location): Location {
        val end = Location(container.end, container.end, container.endOffset, container.endOffset)
        val misplaced = misplacedEntry(root, entryColumn = null, container) ?: return end
        return Location.merge(misplaced.location, end)
    }

    /**
     * The first entry that looks read into the wrong object or list (see [whereCloserIsMissing]), in one of the
     * objects and lists inside [container] that end where it ends, looked for from [node] down through the entries
     * that hold that end.  [entryColumn] is where the entry holding [node] starts, or null for the root value, which
     * no entry holds.
     */
    private fun misplacedEntry(node: AstNode, entryColumn: Int?, container: Location): AstNode? {
        val read = node.asRead()
        val entries = when (read) {
            is ObjectNode -> read.properties
            is ListNode -> read.elements
            else -> return null
        }
        val endsWhereContainerEnds =
            read.location.startOffset >= container.startOffset && read.location.endOffset == container.endOffset
        val misplaced = entryColumn?.takeIf { endsWhereContainerEnds }?.let { column ->
            val openingLine = read.location.start.line
            entries.firstOrNull { it.location.start.line > openingLine && it.location.start.column <= column }
        }
        val holdingTheEnd = entries.lastOrNull { container.endOffset in it.location.startOffset..it.location.endOffset }
            ?: return misplaced
        val value = when (holdingTheEnd) {
            is ObjectPropertyNodeImpl -> holdingTheEnd.value
            is ListElementNodeImpl -> holdingTheEnd.value
            else -> null
        }
        return misplaced ?: value?.let { misplacedEntry(it, holdingTheEnd.location.start.column, container) }
    }

    /** The errors that mark an entry or value whose indentation contradicts where KSON reads it to be */
    private val deceptiveIndentation = setOf(
        MessageType.PLAIN_OBJECT_PROPERTY_OVER_INDENTED,
        MessageType.PLAIN_OBJECT_PROPERTY_UNDER_INDENTED,
        MessageType.PLAIN_LIST_ELEMENT_OVER_INDENTED,
        MessageType.PLAIN_LIST_ELEMENT_UNDER_INDENTED,
        MessageType.PLAIN_OBJECT_PROPERTY_NESTING_ISSUE,
        MessageType.PLAIN_LIST_ELEMENT_NESTING_ISSUE
    )

    /** The outermost entry or value in [node] that starts at [offset] */
    private fun outermostNodeStartingAt(node: AstNode, offset: Int): AstNode? {
        if (node.location.startOffset == offset) return node
        val parts: List<AstNode> = when (node) {
            is ObjectNode -> node.properties
            is ListNode -> node.elements
            is ObjectPropertyNodeImpl -> listOf(node.value)
            is ListElementNodeImpl -> listOf(node.value)
            else -> emptyList()
        }
        val holder = parts.firstOrNull { offset in it.location.startOffset..<it.location.endOffset } ?: return null
        return outermostNodeStartingAt(holder, offset)
    }

    /**
     * The innermost object or list in [node] that ends at [offset] with its last entry: no `}`, `]`, `>`, end-dot or
     * end-dash closes it
     */
    private fun unclosedContainerEndingAt(node: AstNode, offset: Int): AstNode? {
        val container = node.asRead()
        val entries = when (container) {
            is ObjectNode -> container.properties
            is ListNode -> container.elements
            else -> return null
        }
        val entry = entries.lastOrNull { it.location.startOffset < offset }?.takeIf { it.location.endOffset >= offset }
            ?: return null
        val value = when (entry) {
            is ObjectPropertyNodeImpl -> entry.value
            is ListElementNodeImpl -> entry.value
            else -> null
        }
        return value?.let { unclosedContainerEndingAt(it, offset) }
            ?: container.takeIf { entry.location.endOffset == offset && it.location.endOffset == offset }
    }

    /** This node as KSON read it: an unclosed object or list is the object or list the parser read */
    private fun AstNode.asRead(): AstNode = (this as? KsonValueNodeError)?.partialValue ?: this

    private fun schemaUnusableDiagnostic(schemaProblems: List<LoggedMessage>): DiagnosticMessage {
        val firstProblem = schemaProblems.first()
        val problemStart = firstProblem.location.start
        val message = MessageType.SCHEMA_UNUSABLE.create(
            "${problemStart.line + 1}:${problemStart.column + 1}",
            firstProblem.message.toString()
        ).toString()
        return DiagnosticMessage(
            message = message,
            severity = toDiagnosticSeverity(MessageType.SCHEMA_UNUSABLE.severity),
            // anchor the external schema problem to the beginning of this document
            range = Range(0, 0, 0, 0),
            relatedInformation = emptyList(),
            messageWithRelatedInformation = message
        )
    }

    private fun toDiagnosticMessage(logged: LoggedMessage): DiagnosticMessage {
        return DiagnosticMessage(
            message = logged.message.toString(),
            severity = toDiagnosticSeverity(logged.message.type.severity),
            range = toRange(logged.location),
            relatedInformation = logged.relatedMessages().map {
                DiagnosticRelatedInformation(it.text, toRange(it.location), it.schemaLocation?.let(::toRange))
            },
            messageWithRelatedInformation = logged.fullText()
        )
    }

    private fun toRange(location: Location): Range =
        Range(location.start.line, location.start.column, location.end.line, location.end.column)

    private fun toDiagnosticSeverity(severity: MessageSeverity): DiagnosticSeverity {
        return when (severity) {
            MessageSeverity.ERROR -> DiagnosticSeverity.ERROR
            MessageSeverity.WARNING -> DiagnosticSeverity.WARNING
        }
    }
}
