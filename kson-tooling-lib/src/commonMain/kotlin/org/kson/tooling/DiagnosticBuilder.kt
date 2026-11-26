package org.kson.tooling

import org.kson.AstParseResult
import org.kson.CoreCompileConfig
import org.kson.KsonCore
import org.kson.ast.AstNode
import org.kson.ast.KsonRootImpl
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
     * whose indentation it marks, as where that belongs is in doubt.
     */
    private fun syntaxErrorRegions(parseResult: AstParseResult, root: AstNode): List<AuthoringRegion> =
        parseResult.messages.filter { it.message.type.severity == MessageSeverity.ERROR }.map { error ->
            val start = error.location.startOffset
            val misplaced =
                if (error.message.type in deceptiveIndentation) outermostNodeStartingAt(root, start) else null
            val tokenBefore = parseResult.lexedTokens.lastOrNull { it.lexeme.location.endOffset <= start }
            val continued = tokenBefore?.let { unclosedContainerEndingAt(root, it.lexeme.location.endOffset) }
            AuthoringRegion(misplaced?.location ?: error.location, continued?.location)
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
        val entries = when (node) {
            is ObjectNode -> node.properties
            is ListNode -> node.elements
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
            ?: node.takeIf { entry.location.endOffset == offset && it.location.endOffset == offset }
    }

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
                DiagnosticRelatedInformation(it.text, toRange(it.location))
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
