package org.kson.tooling.navigation

import org.kson.ast.AstNode
import org.kson.parser.Location
import org.kson.schema.Applies
import org.kson.schema.Decision
import org.kson.schema.Evaluation
import org.kson.schema.IndexedSchemaDocuments
import org.kson.schema.SchemaChoice
import org.kson.schema.Step
import org.kson.schema.Subschema
import org.kson.schema.SchemaNode
import org.kson.schema.Union
import org.kson.value.KsonBoolean
import org.kson.value.KsonObject
import org.kson.value.KsonValue
import org.kson.value.navigation.json_pointer.JsonPointer
import org.kson.value.toKsonValueOrNull
import org.kson.walker.AstNodeWalker
import org.kson.walker.NodeChildren
import org.kson.walker.TreePointer
import org.kson.walker.navigate
import org.kson.walker.nodesAlong

/**
 * A [schema] found by navigation, with the branches taken to reach it.  [declaration] is the schema as written where
 * navigation found it: [schema] itself, or the schema whose `$ref`s lead to it.
 */
internal data class NavigatedSchema(
    val schema: SchemaNode,
    val branchTrail: List<BranchStep> = emptyList(),
    val declaration: SchemaNode
) {
    val value: KsonValue get() = schema.value
    val endsAtUnresolvedRef: Boolean get() = schema.endsAtUnresolvedRef
    val propertySubschemas: PropertySubschemas by lazy { PropertySubschemas(schema.subschemas) }
}

/** The subschemas of a schema that validate the instance's properties. */
internal class PropertySubschemas(subschemas: List<Subschema>) {
    val byName: Map<String, List<Subschema>> =
        subschemas.filter { it.applies is Applies.Property }.groupBy { (it.applies as Applies.Property).name }
    val byPattern: List<Subschema> = subschemas.filter { it.applies is Applies.PatternProperty }
    val forOthers: List<Subschema> = subschemas.filter { it.applies == Applies.OtherProperties }

    /** Returns the subschemas that validate the instance's property named [name]. */
    fun forProperty(name: String): List<Subschema> {
        val named = byName[name].orEmpty() +
            byPattern.filter { patternMatches((it.applies as Applies.PatternProperty).pattern, name) }
        return named.ifEmpty { forOthers }
    }

    /**
     * Whether [pattern] matches [name].  An invalid regex matches nothing — Throwable also catches JavaScript
     * SyntaxError and other platform-specific errors.
     */
    private fun patternMatches(pattern: String, name: String): Boolean =
        try {
            Regex(pattern).containsMatchIn(name)
        } catch (_: Throwable) {
            false
        }
}

/** Navigation took [branch] of [choice], whose [resolved][Subschema.resolved] subschema is [branchSchema]. */
internal data class BranchStep(val choice: Choice, val branch: Branch, val branchSchema: SchemaNode)

/**
 * A `oneOf`, `anyOf` or `if` that navigation met [depth] pointer tokens down.  [openBranches] are the branches the
 * document hasn't ruled out.
 *
 * Equal choices are one choice, as a value takes the same branch of each: equal `if` conditions in two `allOf`
 * members decide alike.
 */
internal data class Choice(
    val schemaChoice: SchemaChoice,
    val depth: Int,
    val openBranches: List<Branch>
) {
    private var record: Lazy<Step?> = lazyOf(null)

    /**
     * The step of the record that decides this choice, where the document has a value at [depth]: the [Union] of a
     * `oneOf` or `anyOf`, or the [Conditional][org.kson.schema.Conditional] of an `if` that compiles.  It is read when
     * first asked for.  It is left out of equality, so that equal choices stay one choice though each has its own
     * record, and `copy` leaves it out too.
     */
    val step: Step? get() = record.value

    constructor(schemaChoice: SchemaChoice, depth: Int, openBranches: List<Branch>, record: Lazy<Step?>) :
        this(schemaChoice, depth, openBranches) {
        this.record = record
    }
}

internal sealed interface Branch {
    data class Index(val index: Int) : Branch
    data object Then : Branch
    data object Else : Branch
}

internal val KsonValue.isFalseSchema: Boolean
    get() = this is KsonBoolean && !value

/**
 * Navigates a document's [TreePointer] through a schema, returning all sub-schemas at the
 * target location fully flattened (combinators exploded, unions and conditionals narrowed by
 * the record of the schema holding them against the document).
 *
 * The navigator is built on two primitives:
 * - [stepInto]: structural per-token descent through a single schema, no combinator
 *   awareness.
 * - [flatten]: doc-aware decomposition of a schema's top-level branches.
 *
 * Both choose among the [subschemas][SchemaNode.subschemas] that core returns for a schema, by the part of the
 * instance each validates.
 * Every level applies `flatten` before stepping, including the root and the target,
 * so no post-navigation expansion pass is needed.
 *
 * Mirrors the shape of `TreeNavigator` in the walker package (see
 * [org.kson.walker.navigate]) — one entry point, small internal
 * helpers — so the pattern is recognizable.
 *
 * With [carryDeadEnds], navigation carries a dead end to the result as itself: a `false` schema, which allows nothing
 * below it, or a schema [ending at an unresolved `$ref`][NavigatedSchema.endsAtUnresolvedRef], whose keywords it
 * leaves unread.  Without it, nothing is found below a `false` schema, and the keywords beside an unresolved `$ref`
 * are read, as hover and completions expect.
 *
 * With [narrow], branches the document rules out are dropped: a `oneOf` or `anyOf` branch it can no longer mean, and
 * the `then` or `else` its `if` rules out.  Without it, every branch is kept, as for an empty document, and the record
 * that would rule some out is made only if a [Choice.step] is read.
 */
internal class SchemaNavigator(
    private val indexedDocuments: IndexedSchemaDocuments,
    private val incompleteRegion: Location? = null,
    private val carryDeadEnds: Boolean = false,
    private val narrow: Boolean = true
) {

    /**
     * Navigate schema by document path tokens.
     *
     * This function translates document paths to schema paths:
     * - For object properties: navigates to the property's subschemas under `properties` and `patternProperties`
     * - For array indices: navigates to the item schema validation applies at that index (see [itemSchema])
     * - Falls back to "additionalProperties" when neither `properties` nor `patternProperties` matches the property
     * - Resolves `$ref` references to their target schemas
     * - Handles combinators (allOf, anyOf, oneOf) and conditionals (if/then/else), flattening
     *   them at every level so callers receive fully decomposed branches
     *
     * Returns a list because a single document path can match multiple schema locations:
     * - Property defined in multiple combinator branches
     * - Multiple patternProperties matching
     * - Both `then` and `else` branches active when the `if` can't be evaluated
     *
     * Example:
     * ```kotlin
     * // Document path: ["users", "0", "name"]
     * // Schema navigation: properties/users → items → properties/name
     * val indexedDocuments = IndexedSchemaDocuments(SchemaDocument(schemaRoot))
     * val schemas = SchemaNavigator(indexedDocuments).navigate(TreePointer(JsonPointer.fromTokens(listOf("users", "0", "name"))))
     * ```
     *
     * Narrowing treats the document as authoritative: a branch is dropped where the document
     * rules it out at that level.  A caller editing a value in place (e.g. completion) passes the
     * span of that half-authored value as [incompleteRegion]; what it holds so far is read as still
     * being typed, so an incomplete value never disqualifies a branch.
     *
     * The document is walked on its AST, the tree [documentPointer] was built on (see [TreePointer]).
     * A token reads the same for a list index and a property named by a number, so the node it is
     * read in tells which it is (see [arrayIndex]).  The node reached at each level is converted with
     * [toKsonValueOrNull] to narrow by, so whatever did parse in a broken document still narrows.
     *
     * @param documentPointer Pointer through the document's AST (e.g. from [KsonValuePathBuilder])
     * @param documentAst Root of the document's AST, walked along [documentPointer]
     * @return List of [NavigatedSchema] containing all sub-schemas at that location (empty if not found)
     */
    fun navigate(
        documentPointer: TreePointer<AstNode>,
        documentAst: AstNode? = null
    ): List<NavigatedSchema> {
        val root = NavigatedSchema(indexedDocuments.resolvedRootSchema, declaration = indexedDocuments.rootSchema)

        // the bare tokens step the schema by name; the document is walked along the tagged pointer
        val tokens = documentPointer.pointer.tokens
        val docNodes = documentAst?.let { AstNodeWalker.nodesAlong(it, documentPointer) }.orEmpty()
        // the node each token is read in: the root, then the node the token before it stepped to
        val containers = listOfNotNull(documentAst) + docNodes
        var current = flatten(root, evaluationOf(root.schema, documentValueOf(documentAst)), depth = 0)

        for ((index, token) in tokens.withIndex()) {
            current = step(current, token, containers.getOrNull(index), docNodes.getOrNull(index), depth = index + 1)
            if (current.isEmpty()) break
        }

        return current
    }

    /**
     * Returns, for each of [names], what [navigate] finds at that property of the object at [objectPointer].  The
     * object is navigated to once, not once per name.
     */
    fun navigateToProperties(
        objectPointer: TreePointer<AstNode>,
        names: List<String>,
        documentAst: AstNode? = null
    ): Map<String, List<NavigatedSchema>> {
        val objectSchemas = navigate(objectPointer, documentAst)
        val objectNode = documentAst?.let { AstNodeWalker.navigate(it, objectPointer) }
        val depth = objectPointer.pointer.tokens.size + 1
        return names.associateWith { name ->
            val propertyNode = documentAst?.let { AstNodeWalker.navigate(it, objectPointer.child(name)) }
            step(objectSchemas, name, objectNode, propertyNode, depth)
        }
    }

    /**
     * Returns the schemas one pointer token below [schemas].  The token is a list index if it is a number and
     * [container] is not an object, and a property name otherwise.
     */
    private fun step(
        schemas: List<NavigatedSchema>,
        token: String,
        container: AstNode?,
        node: AstNode?,
        depth: Int
    ): List<NavigatedSchema> {
        val arrayIndex = arrayIndex(token, container)
        val docValue = documentValueOf(node)
        return schemas.flatMap { stepInto(it, token, arrayIndex) }
            .flatMap { flatten(it, evaluationOf(it.schema, docValue), depth) }
    }

    /**
     * The value of [node], which the records of its level are made against, converted when first read: null without
     * a node, and for one that doesn't convert
     */
    private fun documentValueOf(node: AstNode?): Lazy<KsonValue?> = lazy { node?.toKsonValueOrNull() }

    /**
     * The record of [schema] against [docValue], the document value at its level, made when first read: only where
     * flattening has a choice to read it for.  Null without a document value, or where [schema] doesn't compile.
     */
    private fun evaluationOf(schema: SchemaNode, docValue: Lazy<KsonValue?>): Lazy<Evaluation?> =
        lazy { docValue.value?.let { schema.evaluate(it, incompleteRegion) } }

    /**
     * Returns the list index [token] names, or null when [token] is a property name.  In an object [container], as
     * [AstNodeWalker] reads one, every token is a property name, so also in an unclosed object; anywhere else, even
     * without a [container], [JsonPointer.arrayIndex] decides.
     */
    private fun arrayIndex(token: String, container: AstNode?): Int? {
        val inObject = container != null && AstNodeWalker.getChildren(container) is NodeChildren.Object
        return if (inObject) null else JsonPointer.arrayIndex(token)
    }

    /** Returns the subschema among [subschemas] that validates the list item at [index], or null if none does. */
    private fun itemSchema(subschemas: List<Subschema>, index: Int): Subschema? =
        subschemas.firstOrNull { (it.applies as? Applies.Item)?.index == index }
            ?: subschemas.firstOrNull { subschema ->
                (subschema.applies as? Applies.ItemsFrom)?.let { it.start <= index } == true
            }

    /**
     * Structural step by one pointer token, to the subschemas that validate the list item at [arrayIndex], or the
     * property named [token] when [arrayIndex] is null (see [PropertySubschemas.forProperty]).  No combinator /
     * conditional logic — [flatten] handles branching.
     */
    private fun stepInto(navigated: NavigatedSchema, token: String, arrayIndex: Int?): List<NavigatedSchema> {
        if (carryDeadEnds && (navigated.value.isFalseSchema || navigated.endsAtUnresolvedRef)) return listOf(navigated)
        val stepped = if (arrayIndex != null) {
            listOfNotNull(itemSchema(navigated.schema.subschemas, arrayIndex))
        } else {
            navigated.propertySubschemas.forProperty(token)
        }
        return stepped.map { NavigatedSchema(it.resolved, navigated.branchTrail, it.declared) }
    }

    /**
     * Flatten a schema's top-level branches, narrowing each by [evaluation], the record of
     * [navigated] against the document value at this level (the object/array/scalar that
     * contains these combinators).  Handles:
     *   - oneOf / anyOf: a branch is emitted only when the record leaves it open (see
     *     [Union.open]).  Because narrowing happens where the combinator lives, sibling
     *     discriminators (e.g. a `const` on a property other than the one being navigated to)
     *     are visible and the branches the record rules out are dropped right here, with full
     *     ancestor context.  Without a record, all branches are emitted (nothing to narrow against).
     *   - allOf, and a `$ref` that keeps the keywords beside it: unconditional expansion,
     *     every branch emitted (all must hold).
     *   - if / then / else: see [conditionalBranches].  A condition that holds emits `then`,
     *     one that fails emits `else`, and one the document doesn't decide yet emits both.
     *
     * Recurses into each branch so nested combinators/conditionals are fully flattened,
     * each narrowed by the branch's own evaluation, which the record of [navigated] holds.
     *
     * The parent [navigated] is preserved at the head of the result so its title, description,
     * and constraints remain available.
     */
    private fun flatten(
        navigated: NavigatedSchema,
        evaluation: Lazy<Evaluation?>,
        depth: Int,
        inProgress: MutableList<KsonValue> = mutableListOf()
    ): List<NavigatedSchema> {
        if (carryDeadEnds && navigated.endsAtUnresolvedRef) return listOf(navigated)
        val schemaObj = navigated.value as? KsonObject ?: return listOf(navigated)

        // A combinator branch can `$ref` back to a node already being flattened on this path, and
        // expanding it consumes no pointer token, so stop at a node we're already inside.  A node's
        // value alone identifies it (see [SchemaNode.baseUri]).
        if (inProgress.any { it === schemaObj }) {
            return listOf(navigated)
        }
        inProgress.add(schemaObj)

        val subschemas = navigated.schema.subschemas
        val results = mutableListOf(navigated)

        fun addBranch(branch: KeptBranch) {
            val trail = navigated.branchTrail + listOfNotNull(branch.step)
            val navigatedBranch = NavigatedSchema(branch.subschema.resolved, trail, branch.subschema.declared)
            results.addAll(flatten(navigatedBranch, branch.evaluation, depth, inProgress))
        }

        for (alternatives in subschemas.filter { it.applies is Applies.Alternative }.groupBy { it.keyword }.values) {
            openBranches(alternatives, evaluation, depth).forEach(::addBranch)
        }

        inPlaceSchemas(subschemas, evaluation).forEach(::addBranch)

        conditionalBranches(subschemas, evaluation, depth).forEach(::addBranch)

        inProgress.removeAt(inProgress.size - 1)
        return results
    }

    /**
     * A subschema that [flatten] keeps and flattens in turn: the [subschema], the [step] taking it if it is a branch of
     * a choice, and the [evaluation] of what it resolves to against the same document value
     */
    private class KeptBranch(val subschema: Subschema, val step: BranchStep?, val evaluation: Lazy<Evaluation?>)

    /**
     * Returns the branches in [alternatives], the subschemas of one `oneOf` or `anyOf`, that the document leaves open,
     * each with the step that takes it.  [evaluation], the record of the schema holding them, says which are open (see
     * [Union.open]) and holds the evaluation of each.  Without a record, or without narrowing, every branch is open.
     */
    private fun openBranches(
        alternatives: List<Subschema>,
        evaluation: Lazy<Evaluation?>,
        depth: Int
    ): List<KeptBranch> {
        val union = lazy { evaluation.value?.union(alternatives.first().keyword) }
        val open = if (narrow) union.value?.open else null
        val openBranches = alternatives
            .associateWith { Branch.Index((it.applies as Applies.Alternative).index) }
            .filterValues { open == null || it.index in open }
        val choice = Choice(checkNotNull(alternatives.first().choice), depth, openBranches.values.toList(), union)
        return openBranches.map { (subschema, branch) ->
            val branchEvaluation = lazy { union.value?.branchAt(branch.index)?.resolved }
            KeptBranch(subschema, BranchStep(choice, branch, subschema.resolved), branchEvaluation)
        }
    }

    /**
     * The schemas that apply in place, each with its evaluation from [evaluation], the record of the schema holding
     * them: the target of a `$ref` that keeps the keywords beside it, from the record's `$ref`, then each `allOf`
     * member, from the record's `allOf` at the member's position
     */
    private fun inPlaceSchemas(subschemas: List<Subschema>, evaluation: Lazy<Evaluation?>): List<KeptBranch> {
        var allOfPosition = 0
        return subschemas.filter { it.applies == Applies.InPlace }.map { subschema ->
            val inPlaceEvaluation = if (subschema.keyword == "allOf") {
                val position = allOfPosition++
                lazy { evaluation.value?.allOf?.memberAt(position)?.resolved }
            } else {
                lazy { evaluation.value?.ref?.target?.resolved }
            }
            KeptBranch(subschema, step = null, inPlaceEvaluation)
        }
    }

    /**
     * The `then`/`else` branches an `if` conditional contributes, as [evaluation], the record of the schema holding
     * the `if`, decides its condition (see [Evaluation.condition]): a condition that holds yields `then`, one that
     * fails yields `else`, and one the document doesn't decide yet yields both, as do an `if` without a record and one
     * that doesn't compile, and every `if` without narrowing.  Empty when there is no `if`.  Ordering (`then` before
     * `else`) matches the flattened result order.  Each takes its evaluation from the same record.
     *
     * Each step lists the outcomes left open, even one whose keyword the schema leaves out: the document
     * may still take it, and it constrains nothing.
     */
    private fun conditionalBranches(
        subschemas: List<Subschema>,
        evaluation: Lazy<Evaluation?>,
        depth: Int
    ): List<KeptBranch> {
        val condition = subschemas.firstOrNull { it.applies == Applies.Condition } ?: return emptyList()
        val conditional = lazy { evaluation.value?.conditional }
        val decision = if (narrow) conditional.value?.condition?.condition else null
        val openBranches = when (decision ?: Decision.UNDECIDED) {
            Decision.MATCH -> listOf(Branch.Then)
            Decision.NO_MATCH -> listOf(Branch.Else)
            Decision.UNDECIDED -> listOf(Branch.Then, Branch.Else)
        }
        val choice = Choice(checkNotNull(condition.choice), depth, openBranches, conditional)
        fun outcome(applies: Applies, branch: Branch, outcomeEvaluation: () -> Evaluation?) =
            subschemas.firstOrNull { it.applies == applies }?.takeIf { branch in openBranches }
                ?.let { KeptBranch(it, BranchStep(choice, branch, it.resolved), lazy(outcomeEvaluation)) }
        return listOfNotNull(
            outcome(Applies.Then, Branch.Then) { conditional.value?.then?.resolved },
            outcome(Applies.Else, Branch.Else) { conditional.value?.otherwise?.resolved }
        )
    }
}
