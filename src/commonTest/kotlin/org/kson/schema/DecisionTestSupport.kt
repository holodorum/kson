package org.kson.schema

import org.kson.KsonCore
import org.kson.parser.Location
import org.kson.parser.MessageSink
import org.kson.value.KsonObject
import org.kson.value.KsonValue
import kotlin.test.assertNotNull

/** Helpers for tests of what a schema decides about an instance in a document that may not be finished */
internal object DecisionTestSupport {
    fun value(source: String): KsonValue = assertNotNull(KsonCore.parseToAst(source).ksonValue, "should parse: $source")

    /** Compiles [root] as a schema document's root.  An error inside it goes unreported and constrains nothing. */
    fun compile(root: KsonValue): JsonSchema? =
        SchemaParser.parseSchemaRoot(IndexedSchemaDocuments(SchemaDocument(root)), MessageSink())

    fun schema(source: String): JsonSchema = assertNotNull(compile(value(source)), "should compile: $source")

    /** Evaluates [document] against [schema] while the scalar at [authoring], if any, is being typed */
    fun evaluate(schema: JsonSchema, document: KsonValue, authoring: Location? = null): Evaluation =
        evaluate(schema, document, listOfNotNull(authoring).map { AuthoringRegion(it) })

    /** Evaluates [document] against [schema] while more input may still go in each of [authoring] */
    fun evaluate(schema: JsonSchema, document: KsonValue, authoring: List<AuthoringRegion>): Evaluation =
        SchemaEvaluator(authoring).evaluate(schema, document)

    fun condition(schema: JsonSchema, document: KsonValue, authoring: Location? = null): Decision =
        evaluate(schema, document, authoring).condition

    /** Whether [document] rules [schema] out as a union branch, while the scalar at [authoring] is being typed */
    fun rulesOutBranch(schema: JsonSchema, document: KsonValue, authoring: Location? = null): Boolean =
        evaluate(schema, document, authoring).branch == Decision.NO_MATCH

    /** The location of the value of [property] in [document] */
    fun locationOf(property: String, document: KsonValue): Location =
        (document as KsonObject).propertyLookup.getValue(property).location

    /** Every step of this record and of the evaluations it holds, depth first, evaluating whatever was deferred */
    fun Evaluation.allSteps(): Sequence<Step> = sequence {
        for (step in steps) {
            yield(step)
            val children = when (step) {
                is Asserted -> emptyList()
                is AllOf -> step.members
                is Union -> step.branches
                is Not -> listOf(step.negated)
                is Conditional -> listOfNotNull(step.condition, step.then, step.otherwise)
                is Properties -> step.declared + step.patterned + step.additional.map { it.evaluation }
                is Items -> step.leading + step.additional
                is Contains -> step.items
                is PropertyNames -> step.names
                is Dependencies -> step.dependencies.filterIsInstance<SchemaDependency>().map { it.evaluation }
                is Ref -> listOfNotNull(step.target)
            }
            for (child in children) yieldAll(child.allSteps())
        }
    }
}
