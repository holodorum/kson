@file:OptIn(ExperimentalJsExport::class)
@file:JsExport

package org.kson.tooling

import org.kson.tooling.instancecontext.InstanceContext
import org.kson.tooling.navigation.CaretPath
import org.kson.tooling.navigation.KsonValuePathBuilder
import org.kson.tooling.navigation.NavigatedSchema
import org.kson.tooling.navigation.SchemaInformation
import org.kson.tooling.navigation.SchemaNavigator
import org.kson.ast.AstNode
import org.kson.ast.ObjectNode
import org.kson.parser.Coordinates
import org.kson.parser.Location
import org.kson.parser.TokenType
import org.kson.schema.IndexedSchemaDocuments
import org.kson.schema.RefResolution
import org.kson.schema.SchemaDocument
import org.kson.validation.SourceContext
import org.kson.value.KsonBoolean
import org.kson.value.KsonString
import org.kson.value.KsonValue
import org.kson.value.toKsonValueOrNull
import org.kson.walker.AstNodeWalker
import org.kson.walker.TreePointer
import org.kson.walker.navigate
import org.kson.walker.navigateToLocationWithPointer
import org.kson.walker.nodesAlong
import kotlin.js.ExperimentalJsExport
import kotlin.js.JsExport

/**
 * Tooling utilities for IDE features like hover information and completions.
 *
 * This module provides schema-aware navigation and introspection capabilities
 * for building IDE integrations.
 */
object KsonTooling {

    /**
     * Get schema information for a position in a document.
     *
     * Finds the KsonValue at the given position and retrieves schema information
     * for it. Filters schemas based on validation — only returns info from schemas
     * compatible with the existing document properties (for oneOf/anyOf combinators).
     * When multiple valid schemas exist, their information is combined with separators.
     * When the open branches of a `oneOf`, `anyOf` or `if` describe the value differently, each branch's
     * information is headed by its title, or else by its position.
     * For an object, each schema's information also lists the properties the schema declares.
     *
     * @param document The pre-parsed document being edited
     * @param schema The pre-parsed schema for the document, read error-tolerantly so a localized parse error still drives results
     * @param line The zero-based line number
     * @param column The zero-based column number
     * @return Formatted text, or null if no schema info available
     */
    fun getSchemaInfoAtLocation(
        document: ToolingDocument,
        schema: ToolingDocument,
        line: Int,
        column: Int
    ): String? {
        val parsedSchema = schema.partialKsonValue ?: return null
        val documentPointer = KsonValuePathBuilder(document, Coordinates(line, column)).buildTreePointerToPosition() ?: return null
        val validSchemas = resolveSchemas(IndexedSchemaDocuments(SchemaDocument(parsedSchema)), document, documentPointer)
        val hoveredNode = document.rootAstNode?.let { AstNodeWalker.navigate(it, documentPointer) }

        return SchemaInformation.getSchemaInfo(validSchemas, objectHover = hoveredNode is ObjectNode)
    }

    /**
     * Get schema location for a position in a document.
     *
     * Finds the KsonValue at the given position and returns its location in the
     * schema document. Filters schemas based on validation — only returns locations
     * for schemas compatible with the existing document properties.  A `true` or `false`
     * schema is only returned when nothing else defines the property.
     *
     * @param document The pre-parsed document being edited
     * @param schema The pre-parsed schema for the document, read error-tolerantly so a localized parse error still drives results
     * @param line The zero-based line number
     * @param column The zero-based column number
     * @return List of Range objects with zero-based coordinates, or empty list if no schema info available
     */
    fun getSchemaLocationAtLocation(
        document: ToolingDocument,
        schema: ToolingDocument,
        line: Int,
        column: Int
    ): List<Range> {
        val parsedSchema = schema.partialKsonValue ?: return emptyList()
        val documentPointer = KsonValuePathBuilder(document, Coordinates(line, column)).buildTreePointerToPosition() ?: return emptyList()
        val validSchemas = resolveSchemas(IndexedSchemaDocuments(SchemaDocument(parsedSchema)), document, documentPointer)

        val definitions = validSchemas.filterNot { it.value is KsonBoolean }.ifEmpty { validSchemas }
        return definitions.map {
            Range(
                it.value.location.start.line,
                it.value.location.start.column,
                it.value.location.end.line,
                it.value.location.end.column
            )
        }
    }

    /**
     * Resolve a $ref reference within a schema document at the given position.
     *
     * Checks if the cursor is positioned on a $ref string value, and if so,
     * resolves it to the target location within the same schema document.
     * As in validation, a reference names a schema there by its `$id` or by a JSON Pointer.
     *
     * @param schema The pre-parsed schema document, read error-tolerantly so a localized parse error still drives results
     * @param line The zero-based line number
     * @param column The zero-based column number
     * @return List of Range objects pointing to the referenced schema location(s), or empty list if not a ref or not found
     */
    fun resolveRefAtLocation(
        schema: ToolingDocument,
        line: Int,
        column: Int
    ): List<Range> {
        val parsedSchema = schema.partialKsonValue ?: return emptyList()
        val schemaAst = schema.rootAstNode ?: return emptyList()
        val documentPointer = KsonValuePathBuilder(schema, Coordinates(line, column)).buildTreePointerToPosition() ?: return emptyList()

        // Return early if we are not in a $ref string
        if( documentPointer.pointer.tokens.lastOrNull() != $$"$ref") { return emptyList() }

        // Navigate to the node at the cursor position
        val nodeAtPosition = AstNodeWalker.navigate(schemaAst, documentPointer) ?: return emptyList()
        // TODO - Currently we lookup the whole ref string. With sublocations we might be able to find the 'sublocation' to look up.
        val ref = (nodeAtPosition.toKsonValueOrNull() as? KsonString)?.value ?: return emptyList()

        // Resolve the reference and return its location
        val indexedDocuments = IndexedSchemaDocuments(SchemaDocument(parsedSchema))
        val pathToHolder = AstNodeWalker.nodesAlong(schemaAst, documentPointer).dropLast(1)
            .map { it.toKsonValueOrNull() ?: return emptyList() }
        val baseUri = indexedDocuments.rootSchema.innerBaseUriAlong(pathToHolder)
        val target = (indexedDocuments.resolveRef(ref, baseUri) as? RefResolution.Found)
            ?.target ?: return emptyList()

        return listOf(
            Range(
                target.value.location.start.line,
                target.value.location.start.column,
                target.value.location.end.line,
                target.value.location.end.column
            )
        )
    }

    /**
     * Get completion suggestions for a position in a document.
     *
     * Finds the KsonValue at the given position and retrieves completion
     * suggestions based on the schema.
     *
     * @param document The pre-parsed document being edited
     * @param schema The pre-parsed schema for the document, read error-tolerantly so a localized parse error still drives results
     * @param line The zero-based line number
     * @param column The zero-based column number
     * @return List of completion items, or empty list if no completions available
     */
    fun getCompletionsAtLocation(
        document: ToolingDocument,
        schema: ToolingDocument,
        line: Int,
        column: Int
    ): List<CompletionItem> {
        val parsedSchema = schema.partialKsonValue ?: return emptyList()
        val caret = Coordinates(line, column)
        val caretPath = KsonValuePathBuilder(document, caret).buildCaretPath(includePropertyKeys = false) ?: return emptyList()
        val indexedDocuments = IndexedSchemaDocuments(SchemaDocument(parsedSchema))
        val validSchemas = resolveSchemas(indexedDocuments, document, caretPath.pointer, caretPath.placeholderLocation)

        val completions = SchemaInformation.getCompletions(caretPath.pointer, validSchemas, document.rootAstNode)

        // A caret resting past the end of a complete, committed value (e.g. `key: 'value'|`) is done
        // choosing a value, so further value suggestions there are noise.  Property suggestions
        // (filling out an object) and value suggestions for an empty or still-being-edited slot
        // (including the caret between a string's quotes) are left untouched.
        val offered = if (caretIsPastCommittedValue(document, caretPath)) {
            completions.filterNot { it.kind == CompletionKind.VALUE }
        } else {
            completions
        }
        return PropertySnippetBuilder.addSnippetEdits(offered, document, caret, indexedDocuments)
    }

    /**
     * True when the caret rests past a complete, committed scalar value at the completion target —
     * the `key: 'value'|` position.  [CaretPath.caretPastValueToken] (computed by the path builder
     * from the value's trailing source token) marks that the caret has moved beyond the value's
     * closing token rather than still sitting inside it (e.g. between a string's quotes), and implies
     * a value-authoring context.  We additionally require a parseable committed value at the pointer,
     * so an unparseable or not-yet-committed value is never treated as finished.
     */
    private fun caretIsPastCommittedValue(document: ToolingDocument, caretPath: CaretPath): Boolean {
        if (!caretPath.caretPastValueToken) return false
        val documentAst = document.rootAstNode ?: return false
        return AstNodeWalker.navigate(documentAst, caretPath.pointer)?.toKsonValueOrNull() != null
    }

    /**
     * Parse KSON source into a [ToolingDocument] that can be reused across
     * multiple tooling operations, avoiding redundant parsing.
     *
     * The document is parsed with error tolerance so that partial results
     * are available even for documents with syntax errors.
     *
     * @param content The KSON source text
     * @param filepath The filepath of the document, used to provide context to validators
     * @return A reusable [ToolingDocument]
     */
    fun parse(content: String, filepath: String? = null): ToolingDocument =
        ToolingDocument(content, SourceContext(filepath))

    /**
     * Get document symbols from a pre-parsed [ToolingDocument].
     *
     * @param document The pre-parsed KSON document
     * @return List of document symbols, or empty list if parsing failed
     */
    fun getDocumentSymbols(document: ToolingDocument): List<DocumentSymbol> {
        return document.documentSymbols
    }

    /**
     * Build semantic tokens from a pre-parsed [ToolingDocument].
     *
     * @param document The pre-parsed KSON document
     * @return List of semantic tokens with absolute positions
     */
    fun getSemanticTokens(document: ToolingDocument): List<SemanticToken> {
        return SemanticTokenBuilder.build(document.tokens, document.ast)
    }

    /**
     * Get structural ranges (foldable regions) from a pre-parsed [ToolingDocument].
     *
     * Identifies multi-line objects, arrays (bracket, angle-bracket, and dash),
     * object properties, embed blocks, and comment blocks that can be collapsed
     * in an editor. Single-line constructs are excluded.
     *
     * @param document The pre-parsed KSON document
     * @return List of structural ranges, each spanning at least two lines
     */
    fun getStructuralRanges(document: ToolingDocument): List<StructuralRange> {
        return FoldingRangeBuilder.build(document.rootAstNode, document.tokens)
    }

    /**
     * Get enclosing ranges for a cursor position in a pre-parsed [ToolingDocument].
     *
     * Returns a list of ranges from innermost to outermost that contain
     * the cursor position. Used for smart expand/shrink selection.
     * Includes the full-document range as the outermost entry.
     *
     * @param document The pre-parsed KSON document
     * @param line Zero-based line number
     * @param column Zero-based column number
     * @return List of ranges from innermost to outermost, deduplicated,
     *         with the full-document range as the last element
     */
    fun getEnclosingRanges(document: ToolingDocument, line: Int, column: Int): List<Range> {
        val ksonValue = document.ksonValue
        val ancestors = if (ksonValue != null) {
            SelectionRangeBuilder.build(ksonValue, line, column).toMutableList()
        } else {
            mutableListOf()
        }
        // The lexer always produces at least an EOF token
        val eof = document.tokens.last()
        val documentRange = Range(0, 0, eof.lexeme.location.end.line, eof.lexeme.location.end.column)
        if (ancestors.lastOrNull() != documentRange) {
            ancestors.add(documentRange)
        }
        return ancestors
    }

    /**
     * Validate a KSON document and return diagnostic messages.
     *
     * Internally performs a strict re-parse (without error tolerance) to
     * produce accurate error messages. The [ToolingDocument]'s content and
     * [SourceContext][SourceContext] are used for the
     * strict parse, so validators receive the document's filepath.
     *
     * If a [schema] is provided, the document is validated against it,
     * and any schema validation messages are added to the document's
     * parse messages. A document with syntax errors is validated as far
     * as it parsed, leaving out what more input at its syntax errors may
     * still put right, such as a property it lacks.
     *
     * @param document The pre-parsed document to validate
     * @param schema Optional pre-parsed schema document
     * @return List of diagnostic messages
     */
    fun validateDocument(document: ToolingDocument, schema: ToolingDocument? = null): List<DiagnosticMessage> {
        return DiagnosticBuilder.build(document.content, schema?.content, document.sourceContext)
    }

    /**
     * Get sibling key ranges for a cursor position in a pre-parsed [ToolingDocument].
     *
     * If the cursor is on a property key, returns the selection ranges of all
     * sibling keys within the same parent object. Returns an empty list if the
     * cursor is not on a key.
     *
     * @param document The pre-parsed KSON document
     * @param line Zero-based line number
     * @param column Zero-based column number
     * @return List of ranges for sibling key symbols
     */
    fun getSiblingKeys(document: ToolingDocument, line: Int, column: Int): List<Range> {
        val symbols = document.documentSymbols
        if (symbols.isEmpty()) return emptyList()
        return SiblingKeyBuilder.build(symbols, line, column)
    }

    /**
     * What a schema requires at one location of a document, in one bounded report for an agent about to edit there.
     *
     * The report gives the schemas that govern the location, the conditional rules there with what decides them now,
     * the keys or values allowed there as JSON insert text, and the diagnostics [validateDocument] gives inside the
     * nearest object or array, each line written to be read without the schema at hand.  It ends with the JSON of those
     * schemas and with the conditional rules on the paths below the location.  Schemas are found as for hover and
     * completions.  Whether one applies now follows validation, which decides an `if` that the editor still keeps open
     * while the document lacks a value its guard tests; the report says so where they differ.  Its text calls the
     * parameters `instance_pointer` and `max_bytes`.
     *
     * @param document The pre-parsed document, which need not have a value at [instancePointer] yet
     * @param schema The pre-parsed schema for the document.  One with syntax errors gets no report, as what is read
     *   past them could mislead.
     * @param instancePointer An RFC 6901 JSON Pointer into [document]: `""` is the whole document, and `-` the next
     *   item of an array
     * @param maxBytes The most UTF-8 bytes the report takes, from 256 to 16000.  Whole lines past it are dropped, with
     *   a notice.  Above 8000, excerpts also lengthen in proportion.
     * @return The report, or text starting with `Instance context error:` when a parameter or the schema is unusable
     */
    fun getInstanceContext(document: ToolingDocument, schema: ToolingDocument, instancePointer: String, maxBytes: Int): String =
        InstanceContext.inspect(document, schema, instancePointer, maxBytes)

    /**
     * Get the RFC 6901 JSON Pointer to the innermost value at a position in a document.
     *
     * The innermost value is the deepest value whose source span contains the position, where the span of a quoted
     * string includes its quotes.  Keys and the space between values belong to no value of their own, so a position
     * there gives the object or array that contains them.  An object or dash list written without braces or brackets
     * starts at its first key or dash, so the indentation of its first line lies outside it.  A position outside every
     * value gives `""`, the pointer to the whole document.
     *
     * @param document The pre-parsed document
     * @param line The zero-based line number
     * @param column The zero-based column number
     * @return The pointer, such as `/servers/0/port`
     */
    fun getInstancePointerAtLocation(document: ToolingDocument, line: Int, column: Int): String {
        val root = document.rootAstNode ?: return ""
        val position = ontoStringContent(document, Coordinates(line, column))
        val found = AstNodeWalker.navigateToLocationWithPointer(root, position) ?: return ""
        return found.pointerFromRoot.pointer.pointerString
    }

    /**
     * Returns [position], moved from the quote of a quoted string onto the string's content.  The AST gives a quoted
     * string the span of its content alone, so a position on one of its quotes would otherwise fall outside it.
     */
    private fun ontoStringContent(document: ToolingDocument, position: Coordinates): Coordinates {
        val quote = document.meaningfulTokens.firstOrNull { token ->
            (token.tokenType == TokenType.STRING_OPEN_QUOTE || token.tokenType == TokenType.STRING_CLOSE_QUOTE) &&
                Location.containsCoordinates(token.lexeme.location, position)
        } ?: return position
        return if (quote.tokenType == TokenType.STRING_OPEN_QUOTE) quote.lexeme.location.end else quote.lexeme.location.start
    }

    /**
     * Navigate to the schemas governing a document path.
     *
     * Navigation flattens combinators and conditionals into individual branches and
     * narrows them doc-aware at every level (see [SchemaNavigator.navigate]),
     * so no separate filtering pass is needed.
     *
     * Navigates [ToolingDocument.rootAstNode], the tree [documentPointer] was built on, so narrowing
     * reads the value the pointer names even past a list element in error, and still sees
     * successfully-parsed sibling values when the document has parse errors at the cursor.
     *
     * [placeholderLocation] is the span of the value the caret is authoring; it is passed to the
     * navigator, which reads it as still being typed so the half-typed value can't disqualify the
     * branches it selects among.  Completion passes it; hover / go-to-def leave it null so the
     * committed leaf narrows.
     */
    private fun resolveSchemas(
        indexedDocuments: IndexedSchemaDocuments,
        document: ToolingDocument,
        documentPointer: TreePointer<AstNode>,
        placeholderLocation: Location? = null
    ): List<NavigatedSchema> {
        return SchemaNavigator(indexedDocuments, placeholderLocation)
            .navigate(documentPointer, document.rootAstNode)
    }
}

/**
 * Represents a completion item to be shown in the IDE.
 */
class CompletionItem(
    val label: String,              // The text to insert
    val detail: String?,            // Short description (e.g., "string")
    val documentation: String?,     // Full markdown documentation
    val kind: CompletionKind,       // Type of completion
    val snippetEdit: SnippetEdit? = null // Inserted instead of the label, by clients that support snippets
)

/** Replaces [range] with [newText], written in LSP snippet syntax. */
data class SnippetEdit(val range: Range, val newText: String)

/**
 * The type of completion item.
 */
enum class CompletionKind {
    PROPERTY,    // Object property name
    VALUE        // Enum value or suggested value
}

/**
 * Ranges are used to describe the start and end Coordinates inside a document
 *
 * @param startLine line where range starts
 * @param startColumn column where range starts
 * @param endLine line where range ends
 * @param endColumn column where range ends
 */
data class Range(val startLine: Int, val startColumn: Int, val endLine: Int, val endColumn: Int)

internal fun KsonValue.toRange(): Range = Range(
    location.start.line, location.start.column,
    location.end.line, location.end.column
)

/**
 * Represents a document symbol for the IDE outline view.
 */
data class DocumentSymbol(
    val name: String,
    val kind: DocumentSymbolKind,
    val range: Range,
    val selectionRange: Range,
    val detail: String?,
    val children: List<DocumentSymbol>
)

/**
 * Kind of a document symbol. Domain-level classification of KSON values.
 */
enum class DocumentSymbolKind {
    OBJECT,
    ARRAY,
    STRING,
    NUMBER,
    BOOLEAN,
    NULL,
    KEY,
    EMBED
}

/**
 * Represents a semantic token with absolute position.
 */
data class SemanticToken(
    val line: Int,
    val column: Int,
    val length: Int,
    val tokenType: SemanticTokenKind
)

/**
 * Kind of a semantic token. Domain-level classification of KSON tokens.
 */
enum class SemanticTokenKind {
    STRING,
    KEY,
    NUMBER,
    KEYWORD,
    OPERATOR,
    COMMENT,
    EMBED_TAG,
    EMBED_CONTENT,
    EMBED_DELIM
}

/**
 * A structural range representing a foldable region in a KSON document.
 */
data class StructuralRange(val startLine: Int, val endLine: Int, val kind: StructuralRangeKind)

/**
 * Kind of structural range.
 */
enum class StructuralRangeKind {
    OBJECT,
    ARRAY,
    EMBED,
    PROPERTY,
    COMMENT
}

/**
 * A diagnostic message from document validation.
 *
 * @param relatedInformation The messages in the listings that explain this one, each once, such as one line for each
 *   branch of a failed `oneOf` saying what it found, at the branch in the schema
 * @param messageWithRelatedInformation [message] followed by those listings as text, for clients that can't show
 *   related information
 */
data class DiagnosticMessage(
    val message: String,
    val severity: DiagnosticSeverity,
    val range: Range,
    val relatedInformation: List<DiagnosticRelatedInformation>,
    val messageWithRelatedInformation: String
)

/**
 * A message in a listing that explains a [DiagnosticMessage], about what is at [range] in the document.  Where it is
 * about a schema declared in the document's schema, such as a union's branch, [schemaRange] is where in the schema.
 */
data class DiagnosticRelatedInformation(val message: String, val range: Range, val schemaRange: Range?)

/**
 * Severity of a diagnostic message.
 */
enum class DiagnosticSeverity {
    ERROR,
    WARNING
}
