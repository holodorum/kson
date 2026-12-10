package org.kson.tooling.navigation

import org.kson.ast.AstNode
import org.kson.ast.ObjectNode
import org.kson.parser.Location
import org.kson.schema.IndexedSchemaDocuments
import org.kson.schema.JsonSchema
import org.kson.schema.SchemaProgress
import org.kson.schema.keywords.AllOf
import org.kson.schema.keywords.AnyOf
import org.kson.schema.keywords.BranchingApplicator
import org.kson.schema.keywords.ChildApplicator
import org.kson.schema.keywords.If
import org.kson.schema.keywords.Keyword
import org.kson.schema.keywords.OneOf
import org.kson.schema.keywords.RefChainEnd
import org.kson.schema.keywords.followRefs
import org.kson.schema.keywords.keyword
import org.kson.uri.UriReference
import org.kson.value.KsonBoolean
import org.kson.value.KsonObject
import org.kson.value.KsonValue
import org.kson.value.navigation.json_pointer.JsonPointer
import org.kson.value.toKsonValueOrNull
import org.kson.walker.AstNodeWalker
import org.kson.walker.TreePointer
import org.kson.walker.nodesAlong

/**
 * A [schema] found by navigation, with the branches taken to reach it.  [schema] holds no `$ref` that can be
 * followed: navigation follows those.
 *
 * @param endsAtUnresolvedRef true when [schema] holds a `$ref` that names nothing or leads back to a schema in
 *   its chain of `$ref`s
 */
internal data class NavigatedSchema(
    val schema: JsonSchema,
    val branchTrail: List<BranchStep> = emptyList(),
    val endsAtUnresolvedRef: Boolean = false
) {
    constructor(chainEnd: RefChainEnd, branchTrail: List<BranchStep>) :
        this(chainEnd.schema, branchTrail, chainEnd is RefChainEnd.Unresolved)

    val resolvedValue: KsonValue get() = schema.source

    /**
     * The keywords to navigate by: [schema]'s own, or, when [endsAtUnresolvedRef], the keywords beside its `$ref`,
     * which validation never applies
     */
    val keywords: List<Keyword> get() = if (endsAtUnresolvedRef) schema.keywordsBesideRef else schema.keywords
}

/** Navigation took [branch] of [choice]. */
internal data class BranchStep(val choice: Choice, val branch: Branch)

/**
 * A `oneOf`, `anyOf` or `if` that navigation met [depth] pointer tokens down, read under [baseUri].  [schemas] are
 * the values of the `oneOf` or `anyOf` branches, or of the `if` condition alone.  [openBranches] are the branches
 * the document hasn't ruled out.
 *
 * Equal choices are one choice, as a value takes the same branch of each: equal `if` conditions in two `allOf`
 * members decide alike.
 */
internal data class Choice(
    val schemas: List<KsonValue>,
    val baseUri: UriReference,
    val depth: Int,
    val openBranches: List<Branch>
)

internal sealed interface Branch {
    data class Index(val index: Int) : Branch
    data object Then : Branch
    data object Else : Branch
}

internal val KsonValue.isFalseSchema: Boolean
    get() = this is KsonBoolean && !value

/**
 * Navigates a document's [TreePointer] through a schema, returning all sub-schemas at the
 * target location fully flattened (combinators exploded, conditionals narrowed by
 * [evaluateIf] against the document).
 *
 * The navigator is built on two primitives:
 * - [stepInto]: structural per-token descent through a single schema, no combinator
 *   awareness.
 * - [flatten]: doc-aware decomposition of a schema's top-level branches.
 *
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
 * are read.
 *
 * With [narrow], branches the document contradicts are dropped: a `oneOf` or `anyOf` branch it doesn't fit, and
 * the `then` or `else` its `if` rules out.  Without it, every branch is kept, as for an empty document.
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
     * This function translates document paths to schema paths by inserting schema-specific wrappers:
     * - For object properties: navigates to the schemas `properties`, `patternProperties` and
     *   `additionalProperties` apply to that property
     * - For array indices: navigates to the item schema validation applies at that index
     * - Resolves `$ref` references to their target schemas
     * - Handles combinators (allOf, anyOf, oneOf) and conditionals (if/then/else), flattening
     *   them at every level into fully decomposed branches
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
     * val schemaRefs = SchemaNavigator(indexedDocuments).navigate(TreePointer(JsonPointer.fromTokens(listOf("users", "0", "name"))))
     * ```
     *
     * Narrowing treats the document as authoritative: a branch is dropped where the document
     * contradicts it at that level.  Validation errors inside [incompleteRegion], the span of a
     * half-authored value, are forgiven, so an incomplete value never disqualifies a branch.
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
        val rootRef = NavigatedSchema(followRefs(indexedDocuments.rootSchema), emptyList())

        // the bare tokens step the schema by name; the document is walked along the tagged pointer
        val tokens = documentPointer.pointer.tokens
        val docNodes = documentAst?.let { AstNodeWalker.nodesAlong(it, documentPointer) }.orEmpty()
        // the node each token is read in: the root, then the node the token before it stepped to
        val containers = listOfNotNull(documentAst) + docNodes
        var current = flatten(rootRef, documentAst?.takeIf { narrow }?.toKsonValueOrNull(), depth = 0)

        for ((index, token) in tokens.withIndex()) {
            val arrayIndex = arrayIndex(token, containers.getOrNull(index))
            val stepped = current.flatMap { stepInto(it, token, arrayIndex) }
            val docValue = docNodes.getOrNull(index)?.takeIf { narrow }?.toKsonValueOrNull()
            current = stepped.flatMap { flatten(it, docValue, depth = index + 1) }
            if (current.isEmpty()) break
        }

        return current
    }

    /**
     * The list index [token] stands for, or null where it names a property.  In an object [container], a token names
     * a property even when it is a number.  Anywhere else, including where the document has no node to read the
     * token in, as past what it holds, the token is an index if [JsonPointer.arrayIndex] reads one from it.
     */
    private fun arrayIndex(token: String, container: AstNode?): Int? =
        if (container is ObjectNode) null else JsonPointer.arrayIndex(token)

    /**
     * Structural step by one pointer token: the schemas [ref]'s keywords apply to the property [token], or to the
     * item at [arrayIndex] when the token is a list index.  No combinator / conditional logic — [flatten] handles
     * branching.  A `$ref` on a schema stepped into is followed.
     */
    private fun stepInto(ref: NavigatedSchema, token: String, arrayIndex: Int?): List<NavigatedSchema> {
        if (carryDeadEnds && (ref.resolvedValue.isFalseSchema || ref.endsAtUnresolvedRef)) return listOf(ref)
        return ref.keywords.filterIsInstance<ChildApplicator>()
            .flatMap { if (arrayIndex != null) it.forItem(arrayIndex) else it.forProperty(token) }
            .map { NavigatedSchema(followRefs(it), ref.branchTrail) }
    }

    /**
     * Flatten a schema's top-level branches, narrowing each against [docVal] — the
     * document value at this level (the object/array/scalar that contains these
     * combinators).  Handles:
     *   - oneOf / anyOf: a branch is emitted only when it is compatible with [docVal]
     *     (soft validation — see [isCompatibleWithDocument]).  Because narrowing happens
     *     where the combinator lives, sibling discriminators (e.g. a `const` on a property
     *     other than the one being navigated to) are visible and contradicted branches are
     *     dropped right here, with full ancestor context.  When [docVal] is null, all
     *     branches are emitted (nothing to narrow against).
     *   - allOf: unconditional expansion, every branch emitted (all must hold).
     *   - if / then / else: see [evaluateIf].  A matching `if` emits `then`; a
     *     failed `if` emits `else`; an undecidable `if` (no document, unparseable
     *     condition, or failing only because a required discriminator isn't present yet)
     *     emits both branches.
     *
     * Recurses into each branch so nested combinators/conditionals are fully flattened,
     * each narrowed against the same [docVal].
     *
     * The parent [ref] is preserved at the head of the result so its title, description,
     * and constraints remain available.
     */
    private fun flatten(
        ref: NavigatedSchema,
        docVal: KsonValue?,
        depth: Int,
        inProgress: MutableList<JsonSchema> = mutableListOf()
    ): List<NavigatedSchema> {
        if (carryDeadEnds && ref.endsAtUnresolvedRef) return listOf(ref)
        val schema = ref.schema
        if (schema.source !is KsonObject) return listOf(ref)

        // A combinator branch can `$ref` back to a schema already being flattened on this path, and
        // expanding it consumes no pointer token, so stop at a schema we're already inside.
        if (inProgress.any { it === schema }) {
            return listOf(ref)
        }
        inProgress.add(schema)

        val results = mutableListOf<NavigatedSchema>()
        var addedBranches = false

        fun addBranch(branch: JsonSchema, step: BranchStep?) {
            val branchRef = NavigatedSchema(followRefs(branch), ref.branchTrail + listOfNotNull(step))
            results.addAll(flatten(branchRef, docVal, depth, inProgress))
            addedBranches = true
        }

        val keywords = ref.keywords
        for (union in listOfNotNull<BranchingApplicator>(keywords.keyword<OneOf>(), keywords.keyword<AnyOf>())) {
            narrowedBranches(union, schema.baseUri, docVal, depth).forEach { (branch, step) -> addBranch(branch, step) }
            // narrowing still happened even if every branch was dropped
            if (union.branches.isNotEmpty()) addedBranches = true
        }

        keywords.keyword<AllOf>()?.members?.forEach { addBranch(it, step = null) }

        keywords.keyword<If>()?.let { conditional ->
            conditionalBranches(conditional, schema.baseUri, docVal, depth)
                .forEach { (branch, step) -> addBranch(branch, step) }
        }

        if (addedBranches) {
            results.add(0, ref)
        } else {
            results.add(ref)
        }

        inProgress.removeAt(inProgress.size - 1)
        return results
    }

    /**
     * The branches of [union], a `oneOf` or `anyOf`, each with the step taking it, narrowed against the document at
     * this level: a branch is dropped when it contradicts [docVal] (e.g. a discriminating sibling property).
     */
    private fun narrowedBranches(
        union: BranchingApplicator,
        baseUri: UriReference,
        docVal: KsonValue?,
        depth: Int
    ): List<Pair<JsonSchema, BranchStep>> {
        val openBranches = union.branches.indices
            .filter { docVal == null || isCompatibleWithDocument(union.branches[it], docVal) }
            .map { Branch.Index(it) }
        val choice = Choice(union.branches.map { it.source }, baseUri, depth, openBranches)
        return openBranches.map { union.branches[it.index] to BranchStep(choice, it) }
    }

    /**
     * The `then`/`else` branches [conditional] contributes, per [evaluateIf] against [docVal]:
     * a matching `if` yields `then`; a failed `if` yields `else`; an undecidable `if` yields both.
     * Ordering (`then` before `else`) matches the flattened result order.
     *
     * Each step lists the outcomes left open, even one whose keyword the schema leaves out: the document
     * may still take it, and it constrains nothing.
     */
    private fun conditionalBranches(
        conditional: If,
        baseUri: UriReference,
        docVal: KsonValue?,
        depth: Int
    ): List<Pair<JsonSchema, BranchStep>> {
        val openBranches = when (evaluateIf(conditional.condition, docVal)) {
            IfState.MATCH -> listOf(Branch.Then)
            IfState.NO_MATCH -> listOf(Branch.Else)
            IfState.UNDETERMINED -> listOf(Branch.Then, Branch.Else)
        }
        val choice = Choice(listOf(conditional.condition.source), baseUri, depth, openBranches)
        val thenBranch = conditional.then?.takeIf { Branch.Then in openBranches }
            ?.let { it to BranchStep(choice, Branch.Then) }
        val elseBranch = conditional.`else`?.takeIf { Branch.Else in openBranches }
            ?.let { it to BranchStep(choice, Branch.Else) }
        return listOfNotNull(thenBranch, elseBranch)
    }

    /**
     * Whether [docVal] does not contradict [branch], with its `$ref` followed: it either satisfies the schema
     * already or could be made to satisfy it through additive edits, such as adding a missing required property
     * or finishing the value still being typed.
     */
    private fun isCompatibleWithDocument(branch: JsonSchema, docVal: KsonValue): Boolean =
        !SchemaProgress(followRefs(branch).schema).rejects(docVal, forgiving = incompleteRegion)

    /** Classify [condition] against [docVal] into an [IfState]. */
    private fun evaluateIf(condition: JsonSchema, docVal: KsonValue?): IfState {
        if (docVal == null) return IfState.UNDETERMINED
        val progress = SchemaProgress(condition)
        if (progress.accepts(docVal)) return IfState.MATCH
        return if (progress.rejects(docVal, forgiving = incompleteRegion)) {
            IfState.NO_MATCH
        } else {
            IfState.UNDETERMINED
        }
    }

    /** Outcome of evaluating an `if` condition during [SchemaNavigator] flattening. */
    private enum class IfState {
        /** The document satisfies the condition, so `then` applies. */
        MATCH,

        /** The document contradicts the condition, so `else` applies. */
        NO_MATCH,

        /** The condition can't be decided yet, e.g. a discriminator isn't typed, so `then` and `else` both apply. */
        UNDETERMINED
    }
}
