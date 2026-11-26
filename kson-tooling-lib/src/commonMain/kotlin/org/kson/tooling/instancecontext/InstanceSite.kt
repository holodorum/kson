package org.kson.tooling.instancecontext

import org.kson.ast.AstNode
import org.kson.schema.Conditional
import org.kson.schema.Decision
import org.kson.schema.IndexedSchemaDocuments
import org.kson.schema.SchemaChoice
import org.kson.schema.Union
import org.kson.tooling.ToolingDocument
import org.kson.tooling.navigation.Branch
import org.kson.tooling.navigation.BranchStep
import org.kson.tooling.navigation.Choice
import org.kson.tooling.navigation.NavigatedSchema
import org.kson.tooling.navigation.SchemaNavigator
import org.kson.value.KsonValue
import org.kson.value.navigation.json_pointer.JsonPointer
import org.kson.value.toKsonValueOrNull
import org.kson.walker.AstNodeWalker
import org.kson.walker.NodeChildren
import org.kson.walker.TreePointer
import org.kson.walker.navigate

/**
 * The location that instance pointer tokens name in [document], which may not exist yet, and the schemas that
 * navigating there finds.
 *
 * Navigation is [SchemaNavigator]'s, as for hover and completion, carrying dead ends so that a `false` schema or an
 * unresolved `$ref` above the location is reported rather than lost.  It keeps every branch, and whether one applies
 * is read from the records of the choices on its trail (see [Choice.applying]).
 */
internal class InstanceSite(
    document: ToolingDocument,
    indexedDocuments: IndexedSchemaDocuments,
    requested: List<String>
) {
    val root: AstNode? = document.rootAstNode
    private val navigator = SchemaNavigator(indexedDocuments, carryDeadEnds = true, narrow = false)

    /**
     * The requested tokens, each `-` read as RFC 6901 reads it in an array: the index after its last item.  Where
     * there is no array or object to read it in, it is index 0.
     */
    val tokens: List<String> = requested.fold(emptyList()) { read, token ->
        val children = nodeAt(read)?.let(AstNodeWalker::getChildren)
        read + if (token == "-" && children !is NodeChildren.Object) {
            "${(children as? NodeChildren.Array)?.elements?.size ?: 0}"
        } else {
            token
        }
    }

    val candidates: List<NavigatedSchema> = navigator.navigate(pointerTo(tokens), root)

    fun nodeAt(at: List<String>): AstNode? = root?.let { AstNodeWalker.navigate(it, pointerTo(at)) }

    fun valueAt(at: List<String>): KsonValue? = nodeAt(at)?.toKsonValueOrNull()

    /** Every schema navigation reaches at [at], with every branch kept */
    fun candidatesAt(at: List<String>): List<NavigatedSchema> =
        if (at == tokens) candidates else navigator.navigate(pointerTo(at), root)

    /**
     * Whether [schema] applies now, is under a branch still open among others, or is ruled out by a step on its trail
     * whose branch doesn't apply
     */
    fun standing(schema: NavigatedSchema): Standing {
        val ruledOut = schema.branchTrail.firstOrNull { it.branch !in it.choice.applying }
        val open = schema.branchTrail.firstOrNull { it.choice.applying.size > 1 }
        return when {
            ruledOut != null -> Standing.NotApplying(ruledOut)
            open != null -> Standing.Candidate(open)
            else -> Standing.Applying
        }
    }

    /**
     * The steps of [schema]'s trail that are not settled into applying now: open, ruled out, or after a step the editor
     * rules out, as the editor never reaches their choices (see [rulesOut]).  Schemas with the same such steps apply
     * together whenever those branches are taken; none means [schema] applies now.
     */
    fun unsettled(schema: NavigatedSchema): List<BranchStep> {
        val firstRuledOut = schema.branchTrail.indexOfFirst(::rulesOut)
        return schema.branchTrail.filterIndexed { index, step ->
            firstRuledOut in 0 until index || step.choice.applying != listOf(step.branch)
        }
    }

    /** Whether [step]'s branch could still be taken: it is open among others */
    fun isOpen(step: BranchStep): Boolean = step.choice.applying.let { step.branch in it && it.size > 1 }

    private fun pointerTo(at: List<String>) = TreePointer<AstNode>(JsonPointer.fromTokens(at))
}

internal fun isContainer(node: AstNode): Boolean = AstNodeWalker.getChildren(node) !is NodeChildren.Leaf

/** How a navigated schema stands against the document */
internal sealed interface Standing {
    data object Applying : Standing

    /** Under [step], the first branch on its trail that is open among others */
    class Candidate(val step: BranchStep) : Standing

    /** Under [step], the first branch on its trail that is ruled out */
    class NotApplying(val step: BranchStep) : Standing
}

/**
 * The branches of this choice that apply now, by its record: those a `oneOf` or `anyOf` leaves open, as for the editor
 * (see [Union.open]), and the outcome that validation picks for an `if` (see [org.kson.schema.Evaluation.valid]).
 * Without a record, where the document has no value or the `if` doesn't compile, every branch is still open.
 */
internal val Choice.applying: List<Branch>
    get() = when (val record = step) {
        is Union -> record.open.map(Branch::Index)
        is Conditional -> listOf(if (record.condition.valid) Branch.Then else Branch.Else)
        else -> openBranches
    }

/**
 * Whether the editor keeps both outcomes of this choice open while validation picks one: an `if` whose condition the
 * document doesn't decide yet (see [org.kson.schema.Evaluation.condition]), as when it lacks a key the guard tests
 */
internal val Choice.keptOpenByEditor: Boolean
    get() = (step as? Conditional)?.condition?.condition == Decision.UNDECIDED

/** Whether the editor rules [step]'s branch out, as validation does: navigation that narrows never goes past it */
internal fun rulesOut(step: BranchStep): Boolean = step.branch !in step.choice.applying && !step.choice.keptOpenByEditor

/**
 * Whether [other] is this very `if`, `anyOf` or `oneOf` at the same depth.  Unlike equal choices, which navigation
 * treats as one, an equal choice elsewhere in the schema may sit under a branch that doesn't apply.
 */
internal fun Choice.isSameAs(other: Choice): Boolean =
    depth == other.depth && schemaChoice.anchor === other.schemaChoice.anchor

/** The schema value that marks where this choice is written: its `if` condition, or its first alternative */
internal val SchemaChoice.anchor: KsonValue
    get() = when (this) {
        is SchemaChoice.By -> condition.value
        is SchemaChoice.Among -> alternatives.first().value
    }
