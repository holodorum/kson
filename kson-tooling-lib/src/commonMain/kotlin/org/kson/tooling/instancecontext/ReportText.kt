package org.kson.tooling.instancecontext

import org.kson.ast.AstNode
import org.kson.schema.SchemaChoice
import org.kson.schema.SchemaDocument
import org.kson.schema.SchemaNode
import org.kson.schema.Subschema
import org.kson.schema.UnresolvedRef
import org.kson.tooling.navigation.Branch
import org.kson.tooling.navigation.BranchStep
import org.kson.value.EmbedBlock
import org.kson.value.KsonBoolean
import org.kson.value.KsonList
import org.kson.value.KsonNull
import org.kson.value.KsonNumber
import org.kson.value.KsonObject
import org.kson.value.KsonString
import org.kson.value.KsonValue
import org.kson.value.navigation.json_pointer.JsonPointer

/**
 * How the report writes what it refers to: instance pointers, schema pointers into the [attached] schema, schemas
 * reached through `$ref`, and excerpts of JSON.  An excerpt may be as long at every bound up to the default of 8000
 * bytes, and lengthens in proportion above it.  [cut] tells whether any excerpt had to be cut to fit.
 */
internal class ReportText(private val attached: SchemaDocument, private val maxBytes: Int) {
    var cut = false
        private set

    fun instance(at: List<String>): String =
        "instance_pointer=" + JsonText.string(JsonPointer.fromTokens(at).pointerString)

    /** The pointer to [schema], or to the value at the JSON Pointer tokens [below] inside it */
    fun schemaPointer(schema: SchemaNode, below: List<String> = emptyList()): String =
        schemaPointer(schema.document, schema.pointer.tokens + below)

    /** Option [index] of [choice], named by the keyword and pointer of the `anyOf` or `oneOf` list holding it */
    fun option(choice: SchemaChoice.Among, index: Int): String {
        val first = choice.alternatives.first()
        val list = first.pointer.tokens.dropLast(1)
        return "${list.last()} option ${index + 1} of ${schemaPointer(first.document, list)}"
    }

    /**
     * The pointer to [declaration], followed, where its `$ref`s lead elsewhere, by the pointer to [resolved] or by the
     * `$ref` that couldn't be followed
     */
    fun declared(declaration: SchemaNode, resolved: SchemaNode): String {
        val target = when (val unresolved = resolved.unresolvedRef) {
            is UnresolvedRef.MissingTarget -> " → unresolved reference " + JsonText.string(unresolved.ref.value)
            is UnresolvedRef.Cycle -> " → reference cycle at " + JsonText.string(unresolved.ref.value)
            null -> if (resolved.value === declaration.value) "" else " → " + schemaPointer(resolved)
        }
        return schemaPointer(declaration) + target
    }

    fun declared(subschema: Subschema): String = declared(subschema.declared, subschema.resolved)

    /** How the report names validation of [schema], by the draft that defines its keywords */
    fun validation(schema: SchemaNode): String = "${schema.draftName} validation"

    /** [value] as JSON of [defaultChars] characters at the default bound, marked where it had to be cut */
    fun excerpt(value: KsonValue, defaultChars: Int): String {
        val excerpt = JsonText.excerpt(value, defaultChars * maxOf(maxBytes, DEFAULT_BYTES) / DEFAULT_BYTES)
        if (!excerpt.whole) cut = true
        return excerpt.text
    }

    /** That excerpts marked `…` are not JSON, and how to see more of them where a larger bound allows it */
    fun cutNotice(): String = "Excerpts marked … were cut to fit and are not valid JSON" +
        if (maxBytes < InstanceContext.MAX_BYTES) "; max_bytes=${InstanceContext.MAX_BYTES} allows longer ones." else "."

    /** What kind of value [value] is, with its size or, for a scalar, the value itself */
    fun describe(value: KsonValue?): String = when (value) {
        is KsonObject -> "object with " + counted(value.propertyLookup.size, "key")
        is KsonList -> "array with " + counted(value.elements.size, "item")
        is KsonString -> "string " + excerpt(value, 80)
        is KsonNumber -> "number " + JsonText.literal(value)
        is KsonBoolean -> "boolean " + value.value
        is KsonNull -> "null"
        is EmbedBlock -> "embed block"
        null -> "value with syntax errors"
    }

    fun position(node: AstNode): String = node.location.start.let { "line ${it.line + 1}, column ${it.column + 1}" }

    /**
     * The pointer to the value at [tokens] in [document].  Only a pointer into the attached schema is written as a
     * `schema_pointer`; a value in another document, such as a meta-schema, is named by that document's URI with the
     * pointer as its fragment.
     */
    private fun schemaPointer(document: SchemaDocument, tokens: List<String>): String {
        val pointer = JsonPointer.fromTokens(tokens).pointerString
        if (document === attached) return "schema_pointer=" + JsonText.string(pointer)
        return "schema_pointer unavailable (not in the attached schema: " +
            JsonText.string("${document.retrievalUri}#$pointer") + ")"
    }

    private companion object {
        const val DEFAULT_BYTES = 8000
    }
}

/**
 * Names the branches navigation took: a branch of a conditional numbered in the Conditions section by that number,
 * any other by the pointers of its choice and of the value it chooses for.
 */
internal class Branches(
    private val site: InstanceSite,
    private val text: ReportText,
    private val numbered: List<ConditionalRule>
) {
    /** Where navigation took [step]'s branch */
    fun name(step: BranchStep): String {
        val choice = step.choice
        val on = "on " + text.instance(site.tokens.take(choice.depth))
        return when (val branch = step.branch) {
            is Branch.Index -> text.option(choice.schemaChoice as SchemaChoice.Among, branch.index) + " " + on
            Branch.Then, Branch.Else -> {
                val arm = if (branch == Branch.Then) "then" else "else"
                val number = numbered.indexOfFirst { it.isAt(choice) }
                val condition = (choice.schemaChoice as SchemaChoice.By).condition
                if (number >= 0) "C${number + 1} $arm" else "$arm of if ${text.schemaPointer(condition)} $on"
            }
        }
    }

    /**
     * Where [step], one of the steps of [path], stands now: open among others, or ruled out and why.  After a step of
     * [path] that the editor rules out, the editor never reaches [step]'s choice, so only what it would take is said.
     */
    fun state(step: BranchStep, path: List<BranchStep>): String {
        val choice = step.choice
        val reached = path.takeWhile { it !== step }.none(::rulesOut)
        val alternative = step.branch is Branch.Index
        val editor = if (choice.keptOpenByEditor) "; the editor keeps it open" else ""
        return when {
            !reached && alternative -> "one of ${choice.openBranches.size} options"
            !reached -> "when its guard ${if (step.branch == Branch.Then) "holds" else "fails"}"
            step.branch in choice.applying -> if (alternative) "one of ${choice.applying.size} open options" else "undetermined now"
            step.branch == Branch.Then -> "the guard does not hold now$editor"
            step.branch == Branch.Else -> "the guard holds now$editor"
            else -> "ruled out now"
        }
    }

    /** Why [step]'s branch does not apply now */
    fun whyNotApplying(step: BranchStep): String {
        val editor = if (step.choice.keptOpenByEditor) "; the editor keeps it open" else ""
        return when (step.branch) {
            Branch.Then -> "the guard does not hold$editor"
            Branch.Else -> "the guard holds$editor"
            is Branch.Index -> "ruled out by the document"
        }
    }
}
