package org.kson.tooling.instancecontext

import org.kson.schema.Applies
import org.kson.schema.SchemaNode
import org.kson.schema.Subschema
import org.kson.schema.UnresolvedRef
import org.kson.tooling.navigation.Branch
import org.kson.tooling.navigation.Choice
import org.kson.tooling.navigation.NavigatedSchema
import org.kson.value.KsonList
import org.kson.value.KsonObject
import org.kson.value.KsonValue

/** The most conditionals the Conditions section lists, numbered `C1` up */
internal const val MAX_CONDITIONALS = 8

/**
 * The `## Conditions` section: a numbered block for each of the [conditionals] that decide what applies at the
 * location, then one for each `dependencies` entry of its object.  A block says whether its rule holds now, and shows
 * what the rule requires as the schema's own JSON, resolved through `$ref`.
 */
internal class ConditionsSection(
    private val site: InstanceSite,
    private val text: ReportText,
    private val branches: Branches,
    private val conditionals: List<ConditionalRule>
) {
    private val guardTerms = GuardTerms(site, text)

    fun lines(): List<String> {
        val lines = mutableListOf("## Conditions")
        conditionals.take(MAX_CONDITIONALS).forEachIndexed { index, rule -> lines += conditionalBlock(index + 1, rule) }
        if (conditionals.size > MAX_CONDITIONALS) {
            lines += "[${conditionals.size - MAX_CONDITIONALS} more conditional rules omitted]"
        }
        val dependencies = dependencies()
        dependencies.take(MAX_DEPENDENCIES).forEachIndexed { index, (owner, entry) -> lines += dependencyBlock(index + 1, owner, entry) }
        if (dependencies.size > MAX_DEPENDENCIES) lines += "[${dependencies.size - MAX_DEPENDENCIES} more dependencies omitted]"
        if (conditionals.isEmpty() && dependencies.isEmpty()) lines += "No conditional rules here."
        return lines
    }

    private fun conditionalBlock(number: Int, rule: ConditionalRule): List<String> {
        val terms = guardTerms.of(rule.guard.value, rule.objectTokens)
        val lines = mutableListOf(
            "C$number: if ${text.schemaPointer(rule.guard)} on ${text.instance(rule.objectTokens)} ${state(rule, terms)}.",
            "  Guard: " + text.excerpt(rule.guard.value, 600),
            when {
                terms == null -> "  The guard is shown as written; its conditions are not broken down further."
                terms.isEmpty() -> "  It holds for any value."
                else -> "  It holds when " + terms.joinToString(" and ", transform = guardTerms::describe) + "."
            }
        )
        val shown = mutableListOf<SchemaNode>()
        rule.then?.let { lines += branchLines(rule, it, "Then", "holds", shown) }
        rule.otherwise?.let { lines += branchLines(rule, it, "Else", "fails", shown) }
        lines += whereReferences(shown)
        return lines
    }

    /** Whether [rule]'s guard holds now, and so which branch applies, or why that is not known */
    private fun state(rule: ConditionalRule, terms: List<Term>?): String {
        val standing = site.standing(rule.owner)
        val choice = rule.choice
        return when {
            standing is Standing.NotApplying ->
                "is not evaluated, as it sits under ${branches.name(standing.step)}, which does not apply now"
            choice == null -> "is not evaluated"
            choice.keptOpenByEditor -> byValidation(rule, choice.applying == listOf(Branch.Then), terms)
            else -> decided(rule, choice)
        }
    }

    /** The state of [rule], whose [choice] the editor decides as validation does, or which nothing decides yet */
    private fun decided(rule: ConditionalRule, choice: Choice): String {
        val hasThen = rule.then != null
        val hasElse = rule.otherwise != null
        return when (choice.applying) {
            listOf(Branch.Then) -> if (hasThen) "holds now, so then applies" else "holds now (it has no then)"
            listOf(Branch.Else) -> if (hasElse) "does not hold now, so else applies" else "does not hold now (it has no else)"
            else -> "is undetermined now (${undetermined(rule)})" + when {
                hasThen && hasElse -> ", so then and else are both candidates"
                hasThen -> ", so then is a candidate"
                else -> ", so else is a candidate"
            }
        }
    }

    /** Why nothing decides [rule]: its object is not there yet, or its guard is no schema */
    private fun undetermined(rule: ConditionalRule): String =
        if (site.valueAt(rule.objectTokens) == null) {
            "${text.instance(rule.objectTokens)} does not exist yet"
        } else {
            "its guard cannot be evaluated against the current values"
        }

    /**
     * The state of an `if` that validation decides while the editor waits for values its guard tests: whether it
     * [holds], because of which absent keys, and which branch applies, so that its requirements are problems now
     */
    private fun byValidation(rule: ConditionalRule, holds: Boolean, terms: List<Term>?): String {
        val absent = guardTerms.absentDeciding(terms, holds)
        val because = if (absent.isEmpty()) "" else ", because ${guardTerms.absentClause(absent)} and " + when {
            holds && absent.size > 1 -> "absent keys meet \"properties\""
            holds -> "an absent key meets \"properties\""
            absent.size > 1 -> "the guard requires them"
            else -> "the guard requires it"
        }
        val (arm, branch) = if (holds) "then" to rule.then else "else" to rule.otherwise
        val outcome = when {
            branch == null -> "; it has no $arm"
            holds && branch.resolved.value.requiredKeys().isNotEmpty() -> "; then applies, so its required keys are problems while missing"
            else -> "; $arm applies"
        }
        val verdict = if (holds) "holds" else "does not hold"
        return "$verdict now under ${text.validation(rule.owner.schema)}$because$outcome. " +
            "The editor treats then and else as not yet chosen"
    }

    /**
     * The lines for [branch], the `then` or `else` of [rule], and for each key it requires, with its declaration.  The
     * schemas these lines show are added to [shown].
     */
    private fun branchLines(
        rule: ConditionalRule,
        branch: Subschema,
        label: String,
        guardState: String,
        shown: MutableList<SchemaNode>
    ): List<String> {
        val lines = mutableListOf(
            "  $label ${text.declared(branch)} (when the guard $guardState): " + text.excerpt(branch.resolved.value, 1200)
        )
        shown += branch.resolved
        val required = branch.resolved.value.requiredKeys()
        for (key in required.take(MAX_REQUIRED_KEYS)) {
            val declaration = propertyOf(branch.resolved, key) ?: propertyOf(rule.owner.schema, key)
            lines += if (declaration == null) {
                "  $label requires ${JsonText.string(key)}; it is not declared in ${branch.keyword} or " +
                    "${text.schemaPointer(rule.owner.schema)}."
            } else {
                shown += declaration.resolved
                "  $label requires ${JsonText.string(key)}: ${text.declared(declaration)}: " +
                    text.excerpt(declaration.resolved.value, 1200)
            }
        }
        if (required.size > MAX_REQUIRED_KEYS) {
            lines += "  [${required.size - MAX_REQUIRED_KEYS} more keys ${branch.keyword} requires are not listed]"
        }
        return lines
    }

    private fun propertyOf(schema: SchemaNode, key: String): Subschema? =
        schema.subschemas.firstOrNull { it.applies == Applies.Property(key) }

    /**
     * `Where` lines for the `$ref`s inside the [shown] schemas and inside what they lead to, each target shown once and
     * none of [shown] again; past [MAX_REFERENCES], a notice says that more were left out
     */
    private fun whereReferences(shown: MutableList<SchemaNode>): List<String> {
        val lines = mutableListOf<String>()
        val pending = ArrayDeque(shown.toList())
        val unresolved = mutableSetOf<String>()
        while (pending.isNotEmpty()) {
            for ((ref, reference) in referencesIn(pending.removeFirst())) {
                val target = reference.resolved
                val seen = if (target.endsAtUnresolvedRef) ref in unresolved else shown.any { it.value === target.value }
                if (seen) continue
                if (lines.size == MAX_REFERENCES) return lines + "  [Further references are not expanded here]"
                lines += when (target.unresolvedRef) {
                    is UnresolvedRef.MissingTarget -> "  Where ${JsonText.string(ref)} does not resolve in the attached schema."
                    is UnresolvedRef.Cycle -> "  Where ${JsonText.string(ref)} leads into a cycle of references, which names no schema."
                    null -> {
                        shown += target
                        pending += target
                        "  Where ${JsonText.string(ref)} is ${text.schemaPointer(target)}: " + text.excerpt(target.value, 1200)
                    }
                }
                if (target.endsAtUnresolvedRef) unresolved += ref
            }
        }
        return lines
    }

    /**
     * The `$ref`s inside [schema], each with the subschema that leads where it names, found without following any.  A
     * `$ref` that hides the keywords beside it leads its subschema elsewhere; one that keeps them names a subschema of
     * the schema holding it.
     */
    private fun referencesIn(schema: SchemaNode): List<Pair<String, Subschema>> {
        val found = mutableListOf<Pair<String, Subschema>>()
        var budget = REFERENCE_SEARCH_BUDGET
        fun search(node: SchemaNode) {
            for (subschema in node.subschemas) {
                if (budget-- <= 0) return
                val ref = subschema.declared.value.ref()
                when {
                    subschema.keyword == "\$ref" -> found += checkNotNull(node.value.ref()) to subschema
                    ref != null && subschema.resolved !== subschema.declared -> found += ref to subschema
                    else -> search(subschema.declared)
                }
            }
        }
        search(schema)
        return found
    }

    /**
     * The `dependencies` entries of the location's schemas, and those of its object's schemas that its key triggers
     * or that require it, each with the schema that has it
     */
    private fun dependencies(): List<Pair<NavigatedSchema, Map.Entry<String, KsonValue>>> {
        fun entries(owner: NavigatedSchema) =
            (owner.value.keyword("dependencies") as? KsonObject)?.propertyLookup?.entries.orEmpty().map { owner to it }
        fun applying(schemas: List<NavigatedSchema>) = schemas.filter { site.standing(it) !is Standing.NotApplying }
        val key = site.tokens.lastOrNull()
        val ofObject = if (key == null) emptyList() else applying(site.candidatesAt(site.tokens.dropLast(1)))
            .flatMap(::entries).filter { (_, entry) -> entry.key == key || key in entry.value.strings() }
        return (applying(site.candidates).flatMap(::entries) + ofObject)
            .fold(emptyList()) { kept, next -> if (kept.any { it.second.value === next.second.value }) kept else kept + next }
    }

    private fun dependencyBlock(number: Int, owner: NavigatedSchema, entry: Map.Entry<String, KsonValue>): List<String> {
        val (trigger, dependency) = entry
        val objectTokens = if (site.candidates.any { it === owner }) site.tokens else site.tokens.dropLast(1)
        val present = (site.valueAt(objectTokens) as? KsonObject)?.propertyLookup?.containsKey(trigger) == true
        val rule = if (dependency is KsonList) {
            "requires ${dependency.elements.joinToString(", ", transform = JsonText::literal)}."
        } else {
            val subschema = owner.schema.subschemas.first { it.applies == Applies.IfPresent(trigger) }
            "${text.declared(subschema)}: " + text.excerpt(subschema.resolved.value, 1200)
        }
        return listOf(
            "D$number: dependency ${text.schemaPointer(owner.schema, listOf("dependencies", trigger))} on " +
                "${text.instance(objectTokens)}: key ${JsonText.string(trigger)} is " +
                if (present) "present now, so it applies." else "absent now, so it does not apply.",
            "  When ${JsonText.string(trigger)} is present: $rule"
        )
    }

    private companion object {
        const val MAX_DEPENDENCIES = 8
        const val MAX_REQUIRED_KEYS = 16
        const val MAX_REFERENCES = 6
        const val REFERENCE_SEARCH_BUDGET = 2000
    }
}
