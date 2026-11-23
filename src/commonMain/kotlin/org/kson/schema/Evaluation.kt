package org.kson.schema

import org.kson.parser.LoggedMessage
import org.kson.schema.validators.SchemaAssertion
import org.kson.validation.ValidationMode
import org.kson.value.KsonObjectProperty
import org.kson.value.KsonValue

/**
 * The record of [schema] evaluated against [instance]: a [Step] for each of the schema's keywords that applies to a value
 * of the instance's type, in the order validation applies them, going on past a `type` the instance fails.  A subschema
 * that validation may not need, such as an `anyOf` branch after one that passes, is evaluated when first read.
 */
internal class Evaluation(val schema: JsonSchema, val instance: KsonValue, val steps: List<Step>) {
    // worked out when first read, as validation reads only some of them
    private var validCache: Boolean? = null
    private var partialOkCache: Boolean? = null

    /** Whether [instance] is valid against [schema] as a finished document */
    val valid: Boolean
        get() = validCache ?: steps.all { it.valid }.also { validCache = it }

    /** Whether [ValidationMode.PARTIAL] validation finds nothing wrong with [instance] */
    val partialOk: Boolean
        get() = partialOkCache ?: steps.all { it.partialOk }.also { partialOkCache = it }
}

/** What one keyword of a schema found in the instance */
internal sealed interface Step {
    /** Whether the keyword holds for a finished document */
    val valid: Boolean

    /** Whether [ValidationMode.PARTIAL] validation finds nothing wrong with the keyword */
    val partialOk: Boolean
}

/** The [failures] that [assertion] found */
internal class Asserted(val assertion: SchemaAssertion, val failures: List<LoggedMessage>) : Step {
    override val valid: Boolean get() = failures.isEmpty()
    override val partialOk: Boolean get() = valid || !assertion.whenUnfinished.reportedIn(ValidationMode.PARTIAL)
}

/** `allOf`: the evaluation of each of its [members] that compiles */
internal class AllOf(val members: List<Evaluation>) : Step {
    override val valid: Boolean get() = members.all { it.valid }
    override val partialOk: Boolean get() = members.all { it.partialOk }
}

/**
 * `anyOf`, or `oneOf` if [exclusive]: the evaluation of each of its [branches] that compiles, in declared order, worked
 * out when first read
 */
internal class Union(val exclusive: Boolean, val branches: List<Evaluation>) : Step {
    override val valid: Boolean get() = if (exclusive) branches.count { it.valid } == 1 else branches.any { it.valid }

    // a half-typed document may match several `oneOf` branches until the disambiguating value is typed
    override val partialOk: Boolean get() = branches.any { it.partialOk }
}

/** `not`: the evaluation of the subschema the instance must fail as a finished document, worked out when first read */
internal class Not(private val negation: Lazy<Evaluation>) : Step {
    val negated: Evaluation get() = negation.value

    override val valid: Boolean get() = !negated.valid

    // a half-typed value that satisfies the subschema may still diverge from it once finished
    override val partialOk: Boolean get() = true
}

/**
 * `if`, `then` and `else`: the evaluation of the [condition], and of the outcomes [then] and [otherwise] where they are
 * declared, each worked out when first read
 */
internal class Conditional(
    val condition: Evaluation,
    private val thenOutcome: Lazy<Evaluation>?,
    private val elseOutcome: Lazy<Evaluation>?
) : Step {
    val then: Evaluation? get() = thenOutcome?.value
    val otherwise: Evaluation? get() = elseOutcome?.value

    override val valid: Boolean get() = outcomeIn(ValidationMode.FULL)?.valid ?: true
    override val partialOk: Boolean get() = outcomeIn(ValidationMode.PARTIAL)?.partialOk ?: true

    /** The outcome that validating in [mode] applies, or null if that outcome isn't declared */
    fun outcomeIn(mode: ValidationMode): Evaluation? = when (mode) {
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
}

/**
 * `properties`, `patternProperties` and `additionalProperties`
 *
 * @param declared the evaluations of the declared properties the object has, in declared order
 * @param patterned the evaluations of each property against each pattern its name matches
 * @param rejected a failure for each property that neither `properties` nor `patternProperties` covers, when
 *   `additionalProperties` is `false`
 * @param additional the properties that neither covers, with their evaluations, when `additionalProperties` is a schema
 */
internal class Properties(
    val declared: List<Evaluation>,
    val patterned: List<Evaluation>,
    val rejected: List<LoggedMessage>,
    val additional: List<AdditionalProperty>
) : Step {
    override val valid: Boolean
        get() = rejected.isEmpty() && declared.all { it.valid } && patterned.all { it.valid } &&
            additional.all { it.evaluation.valid }
    override val partialOk: Boolean
        get() = rejected.isEmpty() && declared.all { it.partialOk } && patterned.all { it.partialOk } &&
            additional.all { it.evaluation.partialOk }
}

/** A [property] that neither `properties` nor `patternProperties` covers, and its value's [evaluation] */
internal class AdditionalProperty(val property: KsonObjectProperty, val evaluation: Evaluation)

/**
 * `items` and `additionalItems`.  [leading] holds the evaluations of the items `items` applies to, in order.  For the
 * items after a tuple of `items`, [rejected] holds a failure when `additionalItems` is `false`, and [additional] their
 * evaluations when it is a schema.
 */
internal class Items(
    val leading: List<Evaluation>,
    val rejected: List<LoggedMessage>,
    val additional: List<Evaluation>
) : Step {
    override val valid: Boolean get() = rejected.isEmpty() && leading.all { it.valid } && additional.all { it.valid }
    override val partialOk: Boolean
        get() = rejected.isEmpty() && leading.all { it.partialOk } && additional.all { it.partialOk }
}

/**
 * `contains`: the evaluation of every item of the list, which must have one that passes as a finished document, each
 * worked out when first read
 */
internal class Contains(val items: List<Evaluation>) : Step {
    override val valid: Boolean get() = items.any { it.valid }

    // a half-typed array may not contain the required element yet
    override val partialOk: Boolean get() = true
}

/** `propertyNames`: the evaluation of the name of each property of the object, in order */
internal class PropertyNames(val names: List<Evaluation>) : Step {
    override val valid: Boolean get() = names.all { it.valid }
    override val partialOk: Boolean get() = names.all { it.partialOk }
}

/** `dependencies`: each one whose property the object has, in declared order */
internal class Dependencies(val dependencies: List<Dependency>) : Step {
    override val valid: Boolean get() = dependencies.all { it.valid }
    override val partialOk: Boolean get() = dependencies.all { it.partialOk }
}

/** One of `dependencies` whose property the object has */
internal sealed interface Dependency {
    val valid: Boolean
    val partialOk: Boolean
}

/** A list of properties the object must also have: a failure for each it lacks */
internal class RequiredDependency(val failures: List<LoggedMessage>) : Dependency {
    override val valid: Boolean get() = failures.isEmpty()

    // a not-yet-typed required dependency is mere incompleteness
    override val partialOk: Boolean get() = true
}

/** A schema the object must pass because it has the property [requiredBy], and the object's [evaluation] against it */
internal class SchemaDependency(val requiredBy: KsonObjectProperty, val evaluation: Evaluation) : Dependency {
    override val valid: Boolean get() = evaluation.valid
    override val partialOk: Boolean get() = evaluation.partialOk
}

/**
 * `$ref`: the evaluation of the schema it names, or, where it leads to no schema to apply, the reasons in [unresolved],
 * such as a cycle back to a schema applied to the same value or a target that doesn't compile
 */
internal class Ref(val target: Evaluation?, val unresolved: List<LoggedMessage>) : Step {
    override val valid: Boolean get() = target?.valid ?: unresolved.isEmpty()
    override val partialOk: Boolean get() = target?.partialOk ?: unresolved.isEmpty()
}
