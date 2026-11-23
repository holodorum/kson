package org.kson.tooling.instancecontext

import org.kson.ast.AstNode
import org.kson.parser.Coordinates
import org.kson.schema.IndexedSchemaDocuments
import org.kson.schema.SchemaDocument
import org.kson.tooling.DiagnosticMessage
import org.kson.tooling.DiagnosticSeverity
import org.kson.tooling.KsonTooling
import org.kson.tooling.ToolingDocument
import org.kson.tooling.navigation.Branch
import org.kson.tooling.navigation.NavigatedSchema
import org.kson.value.KsonList
import org.kson.value.KsonObject
import org.kson.value.KsonString
import org.kson.value.KsonValue
import org.kson.value.navigation.json_pointer.InvalidJsonPointerException
import org.kson.value.navigation.json_pointer.JsonPointer
import org.kson.value.toKsonValueOrNull
import org.kson.walker.AstNodeWalker
import org.kson.walker.NodeChildren
import org.kson.walker.navigateToLocationWithPointer

/**
 * What an attached schema says about one location of a document, named by an instance pointer, in lines read
 * top-down.  The lines come most decisive first, as those past the byte bound are dropped.
 */
internal object InstanceContext {
    private const val MIN_BYTES = 256
    const val MAX_BYTES = 16000
    private const val MAX_POINTER_LENGTH = 4096

    /**
     * The report on [instancePointer] in [document], at most [maxBytes] UTF-8 bytes long, or text starting with
     * `Instance context error:`
     */
    fun inspect(document: ToolingDocument, schema: ToolingDocument, instancePointer: String, maxBytes: Int): String {
        val problem = parameterProblem(instancePointer, maxBytes) ?: schemaProblem(schema)
        if (problem != null) return "Instance context error: $problem"
        val indexedDocuments = IndexedSchemaDocuments(SchemaDocument(checkNotNull(schema.ksonValue)))
        val site = InstanceSite(document, indexedDocuments, JsonPointer(instancePointer).tokens)
        val text = ReportText(indexedDocuments.root, maxBytes)
        val diagnostics = KsonTooling.validateDocument(document, schema)
        return capped(Report(site, text, diagnostics).lines(instancePointer), maxBytes)
    }

    private fun parameterProblem(instancePointer: String, maxBytes: Int): String? = when {
        maxBytes !in MIN_BYTES..MAX_BYTES -> "max_bytes must be from $MIN_BYTES to $MAX_BYTES."
        instancePointer.length > MAX_POINTER_LENGTH -> "instance_pointer exceeds $MAX_POINTER_LENGTH characters."
        instancePointer.isNotEmpty() && !instancePointer.startsWith('/') -> "instance_pointer must be empty or start with \"/\"."
        !isPointer(instancePointer) -> "instance_pointer has \"~\" not followed by 0 or 1; write ~0 for \"~\" and ~1 for \"/\"."
        else -> null
    }

    private fun isPointer(text: String): Boolean = try {
        JsonPointer(text)
        true
    } catch (_: InvalidJsonPointerException) {
        false
    }

    /** Why the report can't rely on [schema]: a partial schema, read past its syntax errors, could mislead */
    private fun schemaProblem(schema: ToolingDocument): String? {
        val syntaxErrors = KsonTooling.validateDocument(schema).any { it.severity == DiagnosticSeverity.ERROR }
        val value = schema.ksonValue
        return when {
            syntaxErrors -> "attached schema has syntax errors; no report is given for a partial schema."
            value == null -> "attached schema could not be parsed."
            value.hasUnpairedSurrogate() -> "attached schema contains unpaired UTF-16 Unicode that cannot be transported as UTF-8."
            else -> null
        }
    }

    /** The whole [lines] that fit in [maxBytes] UTF-8 bytes, ending with a notice when some do not */
    private fun capped(lines: List<String>, maxBytes: Int): String {
        val text = lines.joinToString("\n")
        if (text.encodeToByteArray().size <= maxBytes) return text
        fun section(kept: Int): String =
            lines.take(kept + 1).lastOrNull { it.startsWith("#") }?.trimStart('#', ' ') ?: "Instance context"
        fun notice(kept: Int) = "[Truncated at max_bytes=$maxBytes: ${lines.size - kept} more lines omitted, " +
            "starting in section \"${section(kept)}\"; raise max_bytes (at most $MAX_BYTES).]"
        val sizes = lines.map { it.encodeToByteArray().size + 1 }
        var kept = 0
        var used = 0
        while (kept < lines.size && used + sizes[kept] + notice(kept + 1).encodeToByteArray().size <= maxBytes) {
            used += sizes[kept]
            kept++
        }
        return (lines.take(kept) + notice(kept)).joinToString("\n")
    }
}

/** Whether a string or property name in this value holds half of a UTF-16 surrogate pair without the other half */
private fun KsonValue.hasUnpairedSurrogate(): Boolean = when (this) {
    is KsonString -> value.hasUnpairedSurrogate()
    is KsonObject -> propertyLookup.any { (key, value) -> key.hasUnpairedSurrogate() || value.hasUnpairedSurrogate() }
    is KsonList -> elements.any { it.hasUnpairedSurrogate() }
    else -> false
}

private fun String.hasUnpairedSurrogate(): Boolean {
    var index = 0
    while (index < length) {
        val pair = this[index].isHighSurrogate() && index + 1 < length && this[index + 1].isLowSurrogate()
        if (!pair && this[index].isSurrogate()) return true
        index += if (pair) 2 else 1
    }
    return false
}

/** One report on [site], written section by section */
private class Report(
    private val site: InstanceSite,
    private val text: ReportText,
    private val diagnostics: List<DiagnosticMessage>
) {
    private val conditionals = conditionalsAt(site)
    private val branches = Branches(site, text, conditionals.take(MAX_CONDITIONALS))

    fun lines(requested: String): List<String> {
        val lines = mutableListOf("# Instance context", whereLine(requested), appliesLine())
        lines += problems()
        lines += ConditionsSection(site, text, branches, conditionals).lines()
        lines += AllowedSection(site, text, branches).lines()
        lines += schemas()
        if (site.nodeAt(site.tokens)?.let(::isContainer) == true) lines += rulesBelow()
        if (text.cut) lines.add(3, text.cutNotice())
        return lines
    }

    /** Where the location is: its kind and position, or that it is absent and which value on its path is deepest */
    private fun whereLine(requested: String): String {
        val read = JsonPointer.fromTokens(site.tokens).pointerString
        val name = "instance_pointer=" + JsonText.string(requested) +
            (if (requested.isEmpty()) " (the whole document)" else "") +
            (if (read != requested) " (read as ${text.instance(site.tokens)})" else "")
        val node = site.nodeAt(site.tokens)
        return when {
            node != null -> "$name: ${text.describe(node.toKsonValueOrNull())} at ${text.position(node)}."
            site.root == null -> "$name: absent; the document has no value."
            else -> {
                val (depth, deepest) = (site.tokens.size downTo 0).firstNotNullOf { depth ->
                    site.nodeAt(site.tokens.take(depth))?.let { depth to it }
                }
                val leaf = if (isContainer(deepest)) "" else ", which has no keys or items"
                "$name: absent; the deepest existing value is ${text.instance(site.tokens.take(depth))}, " +
                    "${text.describe(deepest.toKsonValueOrNull())} at ${text.position(deepest)}$leaf."
            }
        }
    }

    /** The pointers of the schemas that apply now, and of those under branches still open */
    private fun appliesLine(): String {
        fun listed(schemas: List<NavigatedSchema>): String {
            val shown = schemas.map { text.schemaPointer(it.schema) }.distinct()
            return shown.take(MAX_APPLYING).joinToString(", ") +
                if (shown.size > MAX_APPLYING) ", … (+${shown.size - MAX_APPLYING} more)" else ""
        }
        val applying = site.candidates.filter { site.standing(it) == Standing.Applying }
        val open = site.candidates.filter { site.standing(it) is Standing.Candidate }
        if (applying.isEmpty() && open.isEmpty()) return "Applies now: no schema reaches this location."
        return "Applies now: " + (if (applying.isEmpty()) "nothing outside open branches" else listed(applying)) +
            (if (open.isEmpty()) "" else "; candidates: " + listed(open)) + "."
    }

    /** The diagnostics inside the nearest object or array at or above the location, and how many are elsewhere */
    private fun problems(): List<String> {
        val (scopeDepth, scope) = (0..site.tokens.size)
            .mapNotNull { depth -> site.nodeAt(site.tokens.take(depth))?.let { depth to it } }
            .lastOrNull { (_, node) -> isContainer(node) } ?: (0 to null)
        val location = scope?.takeIf { scopeDepth > 0 }?.location
        val inside = diagnostics.filter { diagnostic ->
            location == null || with(diagnostic.range) {
                !Coordinates(startLine, startColumn).isBefore(location.start) && !location.end.isBefore(Coordinates(endLine, endColumn))
            }
        }.sortedWith(compareBy({ it.range.startLine }, { it.range.startColumn }))
        val scopeName = text.instance(site.tokens.take(scopeDepth))
        val elsewhere = (diagnostics.size - inside.size).let { if (it > 0) "; $it elsewhere in the document" else "" }
        if (inside.isEmpty()) return listOf("## Problems", "None in $scopeName$elsewhere.")
        return listOf("## Problems", "${inside.size} in $scopeName$elsewhere:") +
            inside.take(MAX_PROBLEMS).map(::problemLine) +
            listOfNotNull("- [${inside.size - MAX_PROBLEMS} more in $scopeName omitted]".takeIf { inside.size > MAX_PROBLEMS })
    }

    private fun problemLine(diagnostic: DiagnosticMessage): String {
        val range = diagnostic.range
        val at = site.root?.let { AstNodeWalker.navigateToLocationWithPointer(it, Coordinates(range.startLine, range.startColumn)) }
        val severity = if (diagnostic.severity == DiagnosticSeverity.ERROR) "error" else "warning"
        return "- $severity at line ${range.startLine + 1}, column ${range.startColumn + 1} " +
            "up to line ${range.endLine + 1}, column ${range.endColumn + 1} " +
            "(${text.instance(at?.pointerFromRoot?.pointer?.tokens.orEmpty())}): ${JsonText.string(diagnostic.message)}"
    }

    private fun Coordinates.isBefore(other: Coordinates) = line < other.line || (line == other.line && column < other.column)

    /** Every schema navigation reaches, those that apply now first, each with its declaration and its JSON */
    private fun schemas(): List<String> {
        val lines = mutableListOf("## Schemas at this location")
        if (site.candidates.isEmpty()) lines += "No schema reaches this location."
        val ordered = site.candidates.sortedBy { schema ->
            when (site.standing(schema)) {
                Standing.Applying -> 0
                is Standing.Candidate -> 1
                is Standing.NotApplying -> 2
            }
        }
        for (schema in ordered.take(MAX_SCHEMAS)) {
            val status = when (val standing = site.standing(schema)) {
                Standing.Applying -> "Applies now" +
                    if (schema.branchTrail.isEmpty()) "" else schema.branchTrail.joinToString(", ", " (", ")", transform = branches::name)
                is Standing.Candidate -> "Candidate (${branches.name(standing.step)})"
                is Standing.NotApplying -> "Not applying (${branches.name(standing.step)}: ${branches.whyNotApplying(standing.step)})"
            }
            lines += "$status: ${text.declared(schema.declaration, schema.schema)}" +
                if (schema.endsAtUnresolvedRef) "; its constraints are unavailable." else ": " + text.excerpt(schema.value, 1200)
        }
        if (site.candidates.size > MAX_SCHEMAS) lines += "[${site.candidates.size - MAX_SCHEMAS} more schemas omitted]"
        return lines
    }

    /** One line per `if` on a present object or array below the location, in document order */
    private fun rulesBelow(): List<String> {
        val (paths, stopped) = containersBelow()
        val rules = mutableListOf<String>()
        var omitted = 0
        for (at in paths) {
            val found = rulesAt(at, site.candidatesAt(at))
                .fold(emptyList<ConditionalRule>()) { kept, next -> if (kept.any { it.guard.value === next.guard.value }) kept else kept + next }
            val listed = found.take(maxOf(0, MAX_RULES_BELOW - rules.size))
            rules += listed.map { ruleLine(at, it) }
            omitted += found.size - listed.size
        }
        return listOf("## Conditional rules below this location") + rules + listOfNotNull(
            "[Stopped after visiting $MAX_CONTAINERS_VISITED objects and arrays below this location]".takeIf { stopped },
            "[$omitted more conditional rules below omitted]".takeIf { omitted > 0 },
            "None on present paths below this location.".takeIf { rules.isEmpty() && omitted == 0 }
        )
    }

    private fun ruleLine(at: List<String>, rule: ConditionalRule): String {
        val requirements = listOfNotNull(rule.then, rule.otherwise).joinToString("") { branch ->
            branch.resolved.value.requiredKeys().takeIf { it.isNotEmpty() }
                ?.let { "; ${branch.keyword} requires " + it.joinToString(", ", transform = JsonText::string) }.orEmpty()
        }
        return "- ${text.instance(at)}: if ${text.schemaPointer(rule.guard)} ${ruleState(at, rule)}; " +
            "guard ${text.excerpt(rule.guard.value, 240)}$requirements."
    }

    /** Whether [rule], on the value at [at], holds now, with the absent keys that decide it where the editor waits */
    private fun ruleState(at: List<String>, rule: ConditionalRule): String {
        val choice = rule.choice
        if (choice == null || site.standing(rule.owner) is Standing.NotApplying) return "is not evaluated now"
        val holds = choice.applying == listOf(Branch.Then)
        return when {
            choice.keptOpenByEditor -> {
                val guardTerms = GuardTerms(site, text)
                val absent = guardTerms.absentDeciding(guardTerms.of(rule.guard.value, at), holds)
                (if (holds) "holds" else "does not hold") + " now under ${text.validation(rule.owner.schema)}" +
                    (if (absent.isEmpty()) "" else " while " + guardTerms.absentClause(absent)) +
                    " (the editor treats then and else as not yet chosen)"
            }
            holds -> "holds now"
            choice.applying == listOf(Branch.Else) -> "does not hold now"
            else -> "is undetermined now"
        }
    }

    /**
     * The paths of the objects and arrays present below the location, in document order, and whether visiting them
     * stopped at its bound before all were found
     */
    private fun containersBelow(): Pair<List<List<String>>, Boolean> {
        val found = mutableListOf<List<String>>()
        val pending = ArrayDeque(listOfNotNull(site.nodeAt(site.tokens)?.let { site.tokens to it }))
        var visited = 0
        while (pending.isNotEmpty()) {
            if (visited == MAX_CONTAINERS_VISITED) return found to true
            val (at, node) = pending.removeFirst()
            visited++
            pending.addAll(0, childrenOf(at, node).filter { (_, child) -> isContainer(child) })
            if (at.size > site.tokens.size) found += at
        }
        return found to false
    }

    private fun childrenOf(at: List<String>, node: AstNode): List<Pair<List<String>, AstNode>> =
        when (val children = AstNodeWalker.getChildren(node)) {
            is NodeChildren.Object -> children.properties.map { at + it.name to it.value }
            is NodeChildren.Array -> children.elements.mapIndexed { index, child -> at + "$index" to child }
            NodeChildren.Leaf -> emptyList()
        }

    private companion object {
        const val MAX_APPLYING = 6
        const val MAX_PROBLEMS = 20
        const val MAX_SCHEMAS = 16
        const val MAX_RULES_BELOW = 32
        const val MAX_CONTAINERS_VISITED = 2000
    }
}
