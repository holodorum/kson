package org.kson.tooling.instancecontext

import org.kson.ast.AstNode
import org.kson.schema.Conditional
import org.kson.schema.IndexedSchemaDocuments
import org.kson.schema.Union
import org.kson.tooling.ToolingDocument
import org.kson.tooling.navigation.Branch
import org.kson.tooling.navigation.BranchStep
import org.kson.tooling.navigation.Choice
import org.kson.tooling.navigation.NavigatedSchema
import org.kson.tooling.navigation.SchemaNavigator
import org.kson.value.navigation.json_pointer.JsonPointer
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

    /**
     * Whether [schema] applies now, is under a branch still open among others, or is ruled out by a step on its trail
     * whose branch doesn't apply
     */
    fun standing(schema: NavigatedSchema): Standing = when {
        schema.branchTrail.any { it.branch !in it.choice.applying } -> Standing.NotApplying
        schema.branchTrail.any { it.choice.applying.size > 1 } -> Standing.Candidate
        else -> Standing.Applying
    }

    private fun pointerTo(at: List<String>) = TreePointer<AstNode>(JsonPointer.fromTokens(at))
}

internal fun isContainer(node: AstNode): Boolean = AstNodeWalker.getChildren(node) !is NodeChildren.Leaf

/** How a navigated schema stands against the document */
internal sealed interface Standing {
    data object Applying : Standing

    /** Under a branch on its trail that is open among others */
    data object Candidate : Standing

    /** Under a branch on its trail that is ruled out */
    data object NotApplying : Standing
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

