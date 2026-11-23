package org.kson.schema

import org.kson.parser.LoggedMessage
import org.kson.schema.validators.RefValidator
import org.kson.schema.validators.SchemaAssertion
import org.kson.schema.validators.WhenUnfinished
import org.kson.schema.validators.areItemsUnique
import org.kson.validation.ValidationMode
import org.kson.value.KsonList
import org.kson.value.KsonObject
import org.kson.value.KsonObjectProperty
import org.kson.value.KsonValue

/**
 * What a schema decides about an instance in a document that may not be finished, as [Evaluation.condition] and
 * [Evaluation.branch] ask: [UNDECIDED] where the document as it stands doesn't decide
 */
enum class Decision {
    MATCH, NO_MATCH, UNDECIDED;

    /** The decision about the opposite, as `not` reads it: what is undecided stays so */
    internal fun opposite(): Decision = when (this) {
        MATCH -> NO_MATCH
        NO_MATCH -> MATCH
        UNDECIDED -> UNDECIDED
    }

    internal companion object {
        /** [MATCH] if a check [holds], else [NO_MATCH] */
        fun of(holds: Boolean): Decision = if (holds) MATCH else NO_MATCH

        /** The decision of a check that more input can still satisfy, so that failing it decides nothing yet */
        fun repairable(holds: Boolean): Decision = if (holds) MATCH else UNDECIDED

        /**
         * Whether all of [decisions] hold: [NO_MATCH] if any is, else [UNDECIDED] if any is, else [MATCH].  Reads
         * [decisions] only up to the first [NO_MATCH].
         */
        fun all(decisions: Sequence<Decision>): Decision {
            var undecided = false
            for (decision in decisions) {
                if (decision == NO_MATCH) return NO_MATCH
                if (decision == UNDECIDED) undecided = true
            }
            return if (undecided) UNDECIDED else MATCH
        }

        /**
         * Whether any of [decisions] holds: [MATCH] if any is, else [UNDECIDED] if any is, else [NO_MATCH].  Reads
         * [decisions] only up to the first [MATCH].
         */
        fun any(decisions: Sequence<Decision>): Decision {
            var undecided = false
            for (decision in decisions) {
                if (decision == MATCH) return MATCH
                if (decision == UNDECIDED) undecided = true
            }
            return if (undecided) UNDECIDED else NO_MATCH
        }

        /**
         * Whether exactly one of [decisions] holds: [NO_MATCH] if two are [MATCH], else [UNDECIDED] if any is, else
         * whether one is [MATCH].  Reads [decisions] only up to a second [MATCH].
         */
        fun exactlyOne(decisions: Sequence<Decision>): Decision {
            var matches = 0
            var undecided = false
            for (decision in decisions) {
                when (decision) {
                    MATCH -> if (++matches > 1) return NO_MATCH
                    UNDECIDED -> undecided = true
                    NO_MATCH -> Unit
                }
            }
            return if (undecided) UNDECIDED else of(matches == 1)
        }
    }
}

/** Which of an evaluation's two decisions a step reads from the evaluations it combines */
internal enum class Question { CONDITION, BRANCH }

/** What a declared property or item the instance doesn't have yet decides: nothing, unless [schema] allows anything */
private fun absentInput(schema: JsonSchema): Decision =
    if (schema.allowsAnything) Decision.MATCH else Decision.UNDECIDED

/**
 * The record of [schema] evaluated against [instance]: a [Step] for each of the schema's keywords that applies to a value
 * of the instance's type, in the order validation applies them, going on past a `type` the instance fails.  A subschema
 * that validation may not need, such as an `anyOf` branch after one that passes, is evaluated when first read.
 *
 * [condition] and [branch] decide about a document that may not be finished, in which [evaluator] knows the regions
 * being typed.  Each is worked out when first read, and validation reads neither.
 *
 * Outside core, a record is made by [SchemaNode.evaluate] and read for its [condition] and through the steps of the
 * keywords that combine subschemas or choose among them: [union], [allOf], [conditional] and [ref].
 */
class Evaluation internal constructor(
    internal val schema: JsonSchema,
    internal val instance: KsonValue,
    internal val steps: List<Step>,
    internal val evaluator: SchemaEvaluator
) {
    // worked out when first read, as validation reads only some of them
    private var validCache: Boolean? = null
    private var partialOkCache: Boolean? = null
    private var conditionCache: Decision? = null
    private var branchCache: Decision? = null

    /** Whether [instance] is valid against [schema] as a finished document */
    internal val valid: Boolean
        get() = validCache ?: steps.all { it.valid }.also { validCache = it }

    /** Whether [ValidationMode.PARTIAL] validation finds nothing wrong with [instance] */
    internal val partialOk: Boolean
        get() = partialOkCache ?: steps.all { it.partialOk }.also { partialOkCache = it }

    /**
     * Whether [instance] passes [schema], as an `if` asks of its condition: [Decision.UNDECIDED] while [instance] is
     * being typed, and otherwise what [steps] decide together
     */
    val condition: Decision
        get() = conditionCache ?: decide(Question.CONDITION).also { conditionCache = it }

    /** Whether a union could still mean [schema] as its branch for [instance]: not if this is [Decision.NO_MATCH] */
    internal val branch: Decision
        get() = branchCache ?: decide(Question.BRANCH).also { branchCache = it }

    /** The decision that [question] asks for */
    internal fun decision(question: Question): Decision = when (question) {
        Question.CONDITION -> condition
        Question.BRANCH -> branch
    }

    /** The step of the schema's `anyOf` or `oneOf`, whichever [keyword] names, or null if it has none that compiles */
    fun union(keyword: String): Union? =
        steps.firstNotNullOfOrNull { step -> (step as? Union)?.takeIf { it.keyword == keyword } }

    /** The step of the schema's `allOf`, or null if it has none that compiles */
    val allOf: AllOf? get() = steps.firstNotNullOfOrNull { it as? AllOf }

    /** The step of the schema's `if`, `then` and `else`, or null if it has no `if` that compiles */
    val conditional: Conditional? get() = steps.firstNotNullOfOrNull { it as? Conditional }

    /** The step of the schema's `$ref`, or null if it has none that compiles */
    val ref: Ref? get() = steps.firstNotNullOfOrNull { it as? Ref }

    /**
     * The evaluation of the schema that a `$ref` hiding the keywords beside it leads to, as [Subschema.resolved]
     * follows such a `$ref`, or null if it leads to no schema.  This evaluation itself where the schema has no such
     * `$ref`.
     */
    val resolved: Evaluation?
        get() {
            val ref = steps.singleOrNull() as? Ref
            return if (ref != null && ref.hidesSiblings) ref.target else this
        }

    private fun decide(question: Question): Decision =
        if (evaluator.isTyped(instance)) {
            Decision.UNDECIDED
        } else {
            Decision.all(steps.asSequence().map { it.decision(question, this) })
        }
}

/** What one keyword of a schema found in the instance */
sealed class Step {
    /** Whether the keyword holds for a finished document */
    internal abstract val valid: Boolean

    /** Whether [ValidationMode.PARTIAL] validation finds nothing wrong with the keyword */
    internal abstract val partialOk: Boolean

    /**
     * What the keyword decides about the instance of [evaluation], the record this step belongs to, reading the
     * decision [question] asks for from the evaluations the keyword combines
     */
    internal abstract fun decision(question: Question, evaluation: Evaluation): Decision
}

/** The [failures] that [assertion] found */
internal class Asserted(val assertion: SchemaAssertion, val failures: List<LoggedMessage>) : Step() {
    override val valid: Boolean get() = failures.isEmpty()
    override val partialOk: Boolean get() = valid || !assertion.whenUnfinished.reportedIn(ValidationMode.PARTIAL)

    override fun decision(question: Question, evaluation: Evaluation): Decision {
        val holds = failures.isEmpty()
        return when (assertion.whenUnfinished) {
            WhenUnfinished.VERDICT -> verdict(holds, evaluation)
            WhenUnfinished.SETTLED -> Decision.of(holds)
            WhenUnfinished.REPAIRABLE -> Decision.repairable(holds)
            WhenUnfinished.REPAIRABLE_VERDICT -> if (holds) verdict(holds = true, evaluation) else Decision.UNDECIDED
            WhenUnfinished.UNIQUE_ITEMS -> when {
                !holds && !areItemsUnique(itemsNotTyped(evaluation)) -> Decision.NO_MATCH
                else -> verdict(holds, evaluation)
            }
        }
    }

    /** Whether the assertion [holds], unless the value it checks holds the scalar being typed */
    private fun verdict(holds: Boolean, evaluation: Evaluation): Decision {
        val checked = assertion.checkedValue(evaluation.instance)
        val typing = checked != null && evaluation.evaluator.holdsTyped(checked)
        return if (typing) Decision.UNDECIDED else Decision.of(holds)
    }

    /** The items of the list the assertion checks that don't hold the scalar being typed */
    private fun itemsNotTyped(evaluation: Evaluation): List<KsonValue> {
        val list = assertion.checkedValue(evaluation.instance) as? KsonList ?: return emptyList()
        return list.elements.filterNot(evaluation.evaluator::holdsTyped)
    }
}

/**
 * `allOf`: the evaluation of each of its members that compiles
 *
 * @param declared the evaluation of every member at its index in the `allOf` list, with null where a member doesn't
 *   compile
 */
class AllOf internal constructor(private val declared: List<Evaluation?>) : Step() {
    /** The evaluations of the members that compile, in declared order */
    internal val members: List<Evaluation> = declared.filterNotNull()

    override val valid: Boolean get() = members.all { it.valid }
    override val partialOk: Boolean get() = members.all { it.partialOk }

    /** The evaluation of the member at [index] in the `allOf` list, or null if the member doesn't compile */
    fun memberAt(index: Int): Evaluation? = declared[index]

    override fun decision(question: Question, evaluation: Evaluation): Decision =
        Decision.all(members.asSequence().map { it.decision(question) })
}

/**
 * `anyOf`, or `oneOf` if [exclusive], applied to [instance]: the evaluation of each of its [branches] that compiles, in
 * declared order, worked out when first read
 *
 * @param declared every branch at its index in the `anyOf` or `oneOf` list, with null where a branch doesn't compile
 */
class Union internal constructor(
    internal val exclusive: Boolean,
    private val declared: List<JsonSchema?>,
    internal val branches: List<Evaluation>,
    private val instance: KsonValue,
    private val evaluator: SchemaEvaluator
) : Step() {
    // worked out when first read, as validation never reads it
    private var openCache: List<Int>? = null

    /** The keyword this union is: `oneOf` if [exclusive], else `anyOf` */
    internal val keyword: String get() = if (exclusive) "oneOf" else "anyOf"

    override val valid: Boolean get() = if (exclusive) branches.count { it.valid } == 1 else branches.any { it.valid }

    // a half-typed document may match several `oneOf` branches until the disambiguating value is typed
    override val partialOk: Boolean get() = branches.any { it.partialOk }

    /**
     * The indices in the `anyOf` or `oneOf` list of the branches the author could still mean, in order.  The pins in
     * [instance] (see [Pins.ofAll]) decide before the branches do:
     *  - [Pins.None]: every branch, as the mistake doesn't say which was meant.
     *  - [Pins.Pinned]: the branches the pins pick, whatever else is wrong in them, and those of the others that
     *    aren't ruled out.
     *  - [Pins.Candidates]: those of the branches the pins leave that aren't ruled out.  If none is left, the branches
     *    the pins ruled out instead, as a mistyped pin is then the likeliest reason nothing fits.
     *
     * A branch is ruled out when its evaluation's [Evaluation.branch] is [Decision.NO_MATCH].  A branch that doesn't
     * compile pins nothing and is never ruled out.
     */
    val open: List<Int>
        get() = openCache ?: leftOpen().also { openCache = it }

    /** The evaluation of the branch at [index] in the `anyOf` or `oneOf` list, or null if the branch doesn't compile */
    fun branchAt(index: Int): Evaluation? =
        if (declared[index] == null) null else branches[declared.subList(0, index).count { it != null }]

    override fun decision(question: Question, evaluation: Evaluation): Decision = when (question) {
        Question.CONDITION -> {
            val decisions = branches.asSequence().map { it.condition }
            if (exclusive) Decision.exactlyOne(decisions) else Decision.any(decisions)
        }
        Question.BRANCH -> Decision.of(open.isNotEmpty())
    }

    private fun leftOpen(): List<Int> {
        fun notRuledOut(indices: List<Int>) = indices.filterNot { branchAt(it)?.branch == Decision.NO_MATCH }
        return when (val pins = Pins.ofAll(declared, instance, evaluator.authoring.map { it.location })) {
            is Pins.None -> declared.indices.toList()
            is Pins.Pinned -> (pins.branches + notRuledOut(pins.others)).sorted()
            is Pins.Candidates -> notRuledOut(pins.branches).ifEmpty { pins.ruledOut }
        }
    }
}

/** `not`: the evaluation of the subschema the instance must fail as a finished document, worked out when first read */
internal class Not(private val negation: Lazy<Evaluation>) : Step() {
    val negated: Evaluation get() = negation.value

    override val valid: Boolean get() = !negated.valid

    // a half-typed value that satisfies the subschema may still diverge from it once finished
    override val partialOk: Boolean get() = true

    // a value that satisfies the subschema now may still diverge from it once finished, so a `not` never rules a
    // branch out
    override fun decision(question: Question, evaluation: Evaluation): Decision = when (question) {
        Question.CONDITION -> negated.condition.opposite()
        Question.BRANCH -> Decision.UNDECIDED
    }
}

/**
 * `if`, `then` and `else`: the evaluation of the [condition], and of the outcomes [then] and [otherwise] where they are
 * declared, which are worked out when first read
 */
class Conditional internal constructor(
    val condition: Evaluation,
    private val thenOutcome: Lazy<Evaluation>?,
    private val elseOutcome: Lazy<Evaluation>?
) : Step() {
    val then: Evaluation? get() = thenOutcome?.value
    val otherwise: Evaluation? get() = elseOutcome?.value

    override val valid: Boolean get() = outcomeIn(ValidationMode.FULL)?.valid ?: true
    override val partialOk: Boolean get() = outcomeIn(ValidationMode.PARTIAL)?.partialOk ?: true

    /** The outcome that validating in [mode] applies, or null if that outcome isn't declared */
    internal fun outcomeIn(mode: ValidationMode): Evaluation? = when (mode) {
        ValidationMode.FULL -> if (condition.valid) then else otherwise
        ValidationMode.PARTIAL -> partialOutcome()
    }

    /**
     * As for a finished document, except where the condition holds only because partial validation skips a check such
     * as `required`: such a value gets the `else` too, provided the `else` finds nothing wrong with it or is missing.
     */
    private fun partialOutcome(): Evaluation? = when {
        !condition.partialOk -> otherwise
        condition.valid -> then
        otherwise?.partialOk != false -> otherwise
        else -> then
    }

    /**
     * Reads the [condition] by its [Evaluation.condition], whatever [question] asks, and the outcome it picks by
     * [question].  An undecided condition still decides where `then` and `else` decide alike.  An outcome that isn't
     * declared passes.
     */
    override fun decision(question: Question, evaluation: Evaluation): Decision {
        fun decisionOf(outcome: Evaluation?) = outcome?.decision(question) ?: Decision.MATCH
        return when (condition.condition) {
            Decision.MATCH -> decisionOf(then)
            Decision.NO_MATCH -> decisionOf(otherwise)
            Decision.UNDECIDED -> {
                val thenDecision = decisionOf(then)
                val bothAgree = thenDecision != Decision.UNDECIDED && thenDecision == decisionOf(otherwise)
                if (bothAgree) thenDecision else Decision.UNDECIDED
            }
        }
    }
}

/**
 * `properties`, `patternProperties` and `additionalProperties`, applied to the properties of [instance]
 *
 * @param instance the object, or the object view of an embed block
 * @param propertySchemas the schema `properties` declares for each property name, null where it doesn't compile
 * @param declared the evaluations of the declared properties the object has, in declared order
 * @param patterned the evaluations of each property against each pattern its name matches
 * @param rejected a failure for each property that neither `properties` nor `patternProperties` covers, when
 *   `additionalProperties` is `false`
 * @param additional the properties that neither covers, with their evaluations, when `additionalProperties` is a schema
 */
internal class Properties(
    private val instance: KsonObject,
    private val propertySchemas: Map<String, JsonSchema?>,
    val declared: List<Evaluation>,
    val patterned: List<Evaluation>,
    val rejected: List<LoggedMessage>,
    val additional: List<AdditionalProperty>
) : Step() {
    override val valid: Boolean
        get() = rejected.isEmpty() && declared.all { it.valid } && patterned.all { it.valid } &&
            additional.all { it.evaluation.valid }
    override val partialOk: Boolean
        get() = rejected.isEmpty() && declared.all { it.partialOk } && patterned.all { it.partialOk } &&
            additional.all { it.evaluation.partialOk }

    override fun decision(question: Question, evaluation: Evaluation): Decision = Decision.all(sequence {
        // a property's name decides that `additionalProperties: false` rejects it, and typing its value can't
        // change that
        if (rejected.isNotEmpty()) yield(Decision.NO_MATCH)
        for ((name, schema) in propertySchemas) {
            if (schema != null && name !in instance.propertyLookup) yield(absentInput(schema))
        }
        for (property in declared) yield(property.decision(question))
        for (property in patterned) yield(property.decision(question))
        for (property in additional) yield(property.evaluation.decision(question))
    })
}

/** A [property] that neither `properties` nor `patternProperties` covers, and its value's [evaluation] */
internal class AdditionalProperty(val property: KsonObjectProperty, val evaluation: Evaluation)

/**
 * `items` and `additionalItems`.  [leading] holds the evaluations of the items `items` applies to, in order.  For the
 * items after a tuple of `items`, [rejected] holds a failure when `additionalItems` is `false`, and [additional] their
 * evaluations when it is a schema.
 *
 * @param tuple the schema `items` declares for each position when it is a list, null where it doesn't compile, else
 *   empty
 * @param length how many items the list has
 */
internal class Items(
    private val tuple: List<JsonSchema?>,
    private val length: Int,
    val leading: List<Evaluation>,
    val rejected: List<LoggedMessage>,
    val additional: List<Evaluation>
) : Step() {
    override val valid: Boolean get() = rejected.isEmpty() && leading.all { it.valid } && additional.all { it.valid }
    override val partialOk: Boolean
        get() = rejected.isEmpty() && leading.all { it.partialOk } && additional.all { it.partialOk }

    override fun decision(question: Question, evaluation: Evaluation): Decision = Decision.all(sequence {
        if (rejected.isNotEmpty()) yield(Decision.NO_MATCH)
        for (schema in tuple.drop(length)) {
            if (schema != null) yield(absentInput(schema))
        }
        for (item in leading) yield(item.decision(question))
        for (item in additional) yield(item.decision(question))
    })
}

/**
 * `contains`: the evaluation of every item of the list, which must have one that passes as a finished document, each
 * worked out when first read
 */
internal class Contains(val items: List<Evaluation>) : Step() {
    override val valid: Boolean get() = items.any { it.valid }

    // a half-typed array may not contain the required element yet
    override val partialOk: Boolean get() = true

    // a list that has no such item yet can still come to have one
    override fun decision(question: Question, evaluation: Evaluation): Decision =
        if (items.any { it.decision(question) == Decision.MATCH }) Decision.MATCH else Decision.UNDECIDED
}

/** `propertyNames`: the evaluation of the name of each property of the object, in order */
internal class PropertyNames(val names: List<Evaluation>) : Step() {
    override val valid: Boolean get() = names.all { it.valid }
    override val partialOk: Boolean get() = names.all { it.partialOk }

    override fun decision(question: Question, evaluation: Evaluation): Decision =
        Decision.all(names.asSequence().map { it.decision(question) })
}

/**
 * `dependencies`: each one whose property the object has, in declared order
 *
 * @param untriggered whether the object lacks the property of one of them, which may still be typed
 */
internal class Dependencies(val dependencies: List<Dependency>, private val untriggered: Boolean) : Step() {
    override val valid: Boolean get() = dependencies.all { it.valid }
    override val partialOk: Boolean get() = dependencies.all { it.partialOk }

    override fun decision(question: Question, evaluation: Evaluation): Decision = Decision.all(sequence {
        if (untriggered) yield(Decision.UNDECIDED)
        for (dependency in dependencies) yield(dependency.decision(question))
    })
}

/** One of `dependencies` whose property the object has */
internal sealed interface Dependency {
    val valid: Boolean
    val partialOk: Boolean

    /** What the dependency decides about the object, reading the decision [question] asks for */
    fun decision(question: Question): Decision
}

/** A list of properties the object must also have: a failure for each it lacks */
internal class RequiredDependency(val failures: List<LoggedMessage>) : Dependency {
    override val valid: Boolean get() = failures.isEmpty()

    // a not-yet-typed required dependency is mere incompleteness
    override val partialOk: Boolean get() = true

    override fun decision(question: Question): Decision = Decision.repairable(valid)
}

/** A schema the object must pass because it has the property [requiredBy], and the object's [evaluation] against it */
internal class SchemaDependency(val requiredBy: KsonObjectProperty, val evaluation: Evaluation) : Dependency {
    override val valid: Boolean get() = evaluation.valid
    override val partialOk: Boolean get() = evaluation.partialOk

    override fun decision(question: Question): Decision = evaluation.decision(question)
}

/**
 * `$ref`: the evaluation of the schema it names, or, where it leads to no schema to apply, the reasons in [unresolved],
 * such as a cycle back to a schema applied to the same value or a target that doesn't compile
 */
class Ref internal constructor(
    private val applicator: RefValidator,
    val target: Evaluation?,
    internal val unresolved: List<LoggedMessage>
) : Step() {
    /** Whether the `$ref` hides the keywords beside it, which leaves it the only keyword of its schema */
    internal val hidesSiblings: Boolean get() = applicator.hidesSiblings

    override val valid: Boolean get() = target?.valid ?: unresolved.isEmpty()
    override val partialOk: Boolean get() = target?.partialOk ?: unresolved.isEmpty()

    override fun decision(question: Question, evaluation: Evaluation): Decision {
        // without a schema to apply there is nothing to decide by, so a cycle or a missing target rules nothing out
        val target = target ?: return Decision.UNDECIDED
        return evaluation.evaluator.targetDecision(applicator.appliedSchema, target, question)
    }
}
