package org.kson.schema

import org.kson.parser.MessageSink
import org.kson.schema.validators.TypeValidator
import org.kson.schema.validators.reportUnionMatchFailure
import org.kson.value.KsonList

/**
 * Reports to [messageSink] what validating this record's instance finds wrong that no more input in the evaluator's
 * authoring regions can put right.  A value that holds none of the regions is reported on as [report] does, and a
 * value inside one of them not at all.  A value that holds one is reported on keyword by keyword, leaving out what
 * more input there may still add to it or change in it.
 */
internal fun Evaluation.reportUnfinished(messageSink: MessageSink) {
    if (evaluator.isTyped(instance)) return
    if (!evaluator.holdsTyped(instance)) return report(messageSink)
    for (step in steps) {
        step.reportUnfinished(messageSink, this)
        // the wrong type: nothing else can meaningfully be checked
        if (step is Asserted && step.assertion is TypeValidator && !step.valid) return
    }
}

private fun Step.reportUnfinished(messageSink: MessageSink, evaluation: Evaluation) {
    when (this) {
        is Asserted -> reportUnfinished(messageSink, evaluation)
        is AllOf -> members.forEach { it.reportUnfinished(messageSink) }
        is Union -> reportUnfinished(messageSink, evaluation)
        // more input may still make the value fail the subschema of `not`, or give it an item `contains` looks for
        is Not, is Contains -> Unit
        is Conditional -> reportUnfinished(messageSink)
        is Properties -> reportUnfinished(messageSink, evaluation.evaluator)
        is Items -> reportUnfinished(messageSink, evaluation)
        is PropertyNames -> names.forEach { it.reportUnfinished(messageSink) }
        is Dependencies -> reportUnfinished(messageSink)
        is Ref -> reportUnfinished(messageSink)
    }
}

/** Reports the assertion's failures once they rule the instance out, which more input may still prevent */
private fun Asserted.reportUnfinished(messageSink: MessageSink, evaluation: Evaluation) {
    if (decision(Question.CONDITION, evaluation) == Decision.NO_MATCH) messageSink.log(failures)
}

/**
 * Reports the union as validation reports one that no branch matches, among the branches the instance could still
 * mean (see [Union.open]), unless more input could still make one of them pass
 */
private fun Union.reportUnfinished(messageSink: MessageSink, evaluation: Evaluation) {
    // with every branch ruled out, validation reports them all
    val stillMeant = open.mapNotNull(::branchAt).ifEmpty { branches }
    val attempts = stillMeant.map { it.attempt(Evaluation::reportUnfinished) }
    if (attempts.any { !it.messageSink.hasMessages() }) return
    val typed = evaluation.evaluator.authoring.map { it.location }
    reportUnionMatchFailure(stillMeant.map { it.schema }, evaluation.instance, messageSink, attempts, noMatch, typed)
}

/** Reports the outcome that the condition decides on, and neither while more input may still decide it */
private fun Conditional.reportUnfinished(messageSink: MessageSink) {
    when (condition.condition) {
        Decision.MATCH -> then?.reportUnfinished(messageSink)
        Decision.NO_MATCH -> otherwise?.reportUnfinished(messageSink)
        Decision.UNDECIDED -> Unit
    }
}

private fun Properties.reportUnfinished(messageSink: MessageSink, evaluator: SchemaEvaluator) {
    declared.forEach { it.reportUnfinished(messageSink) }
    patterned.forEach { it.reportUnfinished(messageSink) }
    // a name inside an authoring region may still turn out to be one the schema allows
    messageSink.log(rejected.filterNot { evaluator.isTyped(it.location) })
    additional.forEach { it.reportUnfinished(messageSink) }
}

private fun AdditionalProperty.reportUnfinished(messageSink: MessageSink) {
    val failures = MessageSink().also { evaluation.reportUnfinished(it) }.loggedMessages()
    if (failures.isNotEmpty()) reportFailures(messageSink, failures)
}

/**
 * Reports on the items as validation does, except where `items` gives a schema for each index: there it leaves out
 * the items of the tuple after an authoring region between items, as the parser drops an item it can't read, which
 * moves the items after it to a lower index.  An item after the tuple stays after it, however far it moved.
 */
private fun Items.reportUnfinished(messageSink: MessageSink, evaluation: Evaluation) {
    val list = evaluation.instance as KsonList
    val firstGap = evaluation.evaluator.authoring.map { it.location }
        .filter { region -> region in list.location && list.elements.none { region in it.location } }
        .minOfOrNull { it.startOffset }
    fun atItsIndex(item: Evaluation) =
        tuple.isEmpty() || firstGap == null || item.instance.location.startOffset < firstGap
    leading.filter(::atItsIndex).forEach { it.reportUnfinished(messageSink) }
    messageSink.log(rejected)
    additional.forEach { it.reportUnfinished(messageSink) }
}

/** Reports the dependent schemas, as more input may still add the properties a dependency requires */
private fun Dependencies.reportUnfinished(messageSink: MessageSink) {
    for (dependency in dependencies.filterIsInstance<SchemaDependency>()) {
        val failures = MessageSink().also { dependency.evaluation.reportUnfinished(it) }.loggedMessages()
        dependency.reportFailures(messageSink, failures)
    }
}

private fun Ref.reportUnfinished(messageSink: MessageSink) {
    if (target != null) target.reportUnfinished(messageSink) else messageSink.log(unresolved)
}
