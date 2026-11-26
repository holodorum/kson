package org.kson.schema

import org.kson.parser.Location
import org.kson.parser.LoggedMessage
import org.kson.parser.messages.MessageType
import org.kson.schema.validators.AdditionalItemsBooleanValidator
import org.kson.schema.validators.AdditionalItemsSchemaValidator
import org.kson.schema.validators.AdditionalPropertiesBooleanValidator
import org.kson.schema.validators.AdditionalPropertiesSchemaValidator
import org.kson.schema.validators.AllOfValidator
import org.kson.schema.validators.AnyOfValidator
import org.kson.schema.validators.CompiledKeyword
import org.kson.schema.validators.CompiledPatternSchema
import org.kson.schema.validators.ContainsValidator
import org.kson.schema.validators.DependenciesValidator
import org.kson.schema.validators.DependencyValidatorArray
import org.kson.schema.validators.DependencyValidatorSchema
import org.kson.schema.validators.IfValidator
import org.kson.schema.validators.ItemsValidator
import org.kson.schema.validators.LeadingItemsSchemaValidator
import org.kson.schema.validators.LeadingItemsTupleValidator
import org.kson.schema.validators.NotValidator
import org.kson.schema.validators.OneOfValidator
import org.kson.schema.validators.PropertiesValidator
import org.kson.schema.validators.PropertyNamesValidator
import org.kson.schema.validators.RefValidator
import org.kson.schema.validators.SchemaAssertion
import org.kson.schema.validators.WhenUnfinished
import org.kson.schema.validators.objectView
import org.kson.value.KsonList
import org.kson.value.KsonObject
import org.kson.value.KsonValue

/**
 * Evaluates compiled schemas against instances, recording what each keyword finds
 *
 * @param authoring The regions of the document where more input may still go.  Validation doesn't read them: the
 *   decisions of the evaluations and [reportUnfinished] do.
 */
internal class SchemaEvaluator(val authoring: List<AuthoringRegion> = emptyList()) {
    /** The decisions about `$ref` targets read so far, created when first needed as validation reads none */
    private var targetDecisions: HashMap<TargetQuestion, Decision>? = null

    /** The record of [schema] evaluated against [instance] */
    fun evaluate(schema: JsonSchema, instance: KsonValue): Evaluation = when (schema) {
        is JsonBooleanSchema -> Evaluation(
            schema,
            instance,
            if (schema.valid) emptyList() else listOf(asserted(FalseSchemaAssertion, instance)),
            this
        )
        is JsonObjectSchema -> Evaluation(schema, instance, steps(schema, instance), this)
    }

    /** Whether [value] lies inside one of [authoring]: it is being typed, so it decides nothing yet */
    fun isTyped(value: KsonValue): Boolean = isTyped(value.location)

    /** Whether [location] lies inside one of [authoring] */
    fun isTyped(location: Location): Boolean = authoring.any { location in it.location }

    /**
     * Whether one of [authoring] lies inside [value], or continues it or a value inside it, so that typing can still
     * change [value]
     */
    fun holdsTyped(value: KsonValue): Boolean = authoring.any { it.mayChange(value.location) }

    /**
     * What [target], the evaluation of the [schema] a `$ref` applies, decides as [question] asks.  Each `$ref` compiles
     * its own copy of the schema it names, so where several apply one schema to the same instance, as the branches of a
     * recursive union do, the record holds an evaluation of each copy.  This decides the schema about that instance
     * once, from the copy read first, which keeps deciding about a recursive document in proportion to its size.
     */
    fun targetDecision(schema: KsonValue, target: Evaluation, question: Question): Decision {
        // the copies differ only where each cuts a `$ref` cycle through the schema, which is reported as an error
        val decisions = targetDecisions ?: HashMap<TargetQuestion, Decision>().also { targetDecisions = it }
        return decisions.getOrPut(TargetQuestion(schema, target.instance, question)) { target.decision(question) }
    }

    private fun steps(schema: JsonObjectSchema, instance: KsonValue): List<Step> {
        val steps = ArrayList<Step>(schema.keywords.size + 1)
        schema.typeValidator?.let { steps.add(asserted(it, instance)) }
        schema.keywords.mapNotNullTo(steps) { step(it, instance) }
        return steps
    }

    /** The step [keyword] adds for [instance], or null if [keyword] doesn't apply to a value of its type */
    private fun step(keyword: CompiledKeyword, instance: KsonValue): Step? = when (keyword) {
        is SchemaAssertion -> asserted(keyword, instance)
        is AllOfValidator -> allOf(keyword, instance)
        is AnyOfValidator -> union(exclusive = false, keyword.declared, keyword.anyOf, instance)
        is OneOfValidator -> union(exclusive = true, keyword.declared, keyword.oneOf, instance)
        is NotValidator -> Not(lazy(LazyThreadSafetyMode.NONE) { evaluate(keyword.notSchema, instance) })
        is IfValidator -> conditional(keyword, instance)
        is PropertiesValidator -> properties(keyword, instance)
        is ItemsValidator -> items(keyword, instance)
        is ContainsValidator -> contains(keyword, instance)
        is PropertyNamesValidator -> propertyNames(keyword, instance)
        is DependenciesValidator -> dependencies(keyword, instance)
        is RefValidator -> ref(keyword, instance)
    }

    private fun asserted(assertion: SchemaAssertion, instance: KsonValue) =
        Asserted(assertion, assertion.failures(instance))

    private fun allOf(applicator: AllOfValidator, instance: KsonValue) =
        AllOf(applicator.declared.map { member -> member?.let { evaluate(it, instance) } })

    /** The union of the [declared] branches, of which [branches] are those that compile */
    private fun union(
        exclusive: Boolean,
        declared: List<JsonSchema?>,
        branches: List<JsonSchema>,
        instance: KsonValue
    ) = Union(exclusive, declared, LazyEvaluations(branches.size) { evaluate(branches[it], instance) }, instance, this)

    private fun conditional(applicator: IfValidator, instance: KsonValue) = Conditional(
        evaluate(applicator.ifSchema, instance),
        applicator.thenSchema?.let { then -> lazy(LazyThreadSafetyMode.NONE) { evaluate(then, instance) } },
        applicator.elseSchema?.let { otherwise -> lazy(LazyThreadSafetyMode.NONE) { evaluate(otherwise, instance) } }
    )

    private fun ref(applicator: RefValidator, instance: KsonValue): Ref {
        val (target, errors) = applicator.refParseResult
        return if (target != null) {
            Ref(applicator, evaluate(target, instance), emptyList())
        } else {
            Ref(applicator, null, errors)
        }
    }

    private fun properties(applicator: PropertiesValidator, instance: KsonValue): Properties? {
        val instanceObject = objectView(instance) ?: return null
        val propertySchemas = applicator.propertySchemas.orEmpty()
        val declared = propertySchemas.mapNotNull { (name, schema) ->
            instanceObject.propertyLookup[name]?.let { value -> schema?.let { evaluate(it, value) } }
        }
        val patterned = ArrayList<Evaluation>()
        val matchedByPattern = HashSet<String>()
        applicator.compiledPatterns?.let { evaluatePatterns(it, instanceObject, patterned, matchedByPattern) }

        val additionalProperties = applicator.additionalPropertiesValidator
            ?: return Properties(instanceObject, propertySchemas, declared, patterned, emptyList(), emptyList())
        val remaining =
            instanceObject.propertyMap.filterKeys { it !in propertySchemas && it !in matchedByPattern }.values
        return when (additionalProperties) {
            is AdditionalPropertiesBooleanValidator -> Properties(
                instanceObject,
                propertySchemas,
                declared,
                patterned,
                additionalProperties.failures(remaining),
                emptyList()
            )
            is AdditionalPropertiesSchemaValidator -> Properties(
                instanceObject,
                propertySchemas,
                declared,
                patterned,
                emptyList(),
                remaining.map { AdditionalProperty(it, evaluate(additionalProperties.schema, it.propValue)) }
            )
        }
    }

    private fun items(applicator: ItemsValidator, instance: KsonValue): Items? {
        val list = instance as? KsonList ?: return null
        val items = list.elements
        val tuple = (applicator.itemsValidator as? LeadingItemsTupleValidator)?.schemas.orEmpty()
        val (leading, tupleLength) = when (val leadingItems = applicator.itemsValidator) {
            is LeadingItemsTupleValidator -> leadingItems.schemas.zip(items)
                .mapNotNull { (schema, item) -> schema?.let { evaluate(it, item) } } to leadingItems.schemas.size
            is LeadingItemsSchemaValidator -> items.map { evaluate(leadingItems.jsonSchema, it) } to items.size
        }
        val remaining = items.drop(tupleLength)
        return when (val additionalItems = applicator.additionalItemsValidator) {
            null -> Items(tuple, items.size, leading, emptyList(), emptyList())
            is AdditionalItemsBooleanValidator -> {
                val rejected = additionalItems.failures(remaining, items.size, list.location)
                Items(tuple, items.size, leading, rejected, emptyList())
            }
            is AdditionalItemsSchemaValidator ->
                Items(tuple, items.size, leading, emptyList(), remaining.map { evaluate(additionalItems.schema, it) })
        }
    }

    private fun contains(applicator: ContainsValidator, instance: KsonValue): Contains? {
        val list = instance as? KsonList ?: return null
        return Contains(LazyEvaluations(list.elements.size) { evaluate(applicator.containsSchema, list.elements[it]) })
    }

    private fun propertyNames(applicator: PropertyNamesValidator, instance: KsonValue): PropertyNames? {
        val instanceObject = objectView(instance) ?: return null
        return PropertyNames(instanceObject.propertyMap.values.map { evaluate(applicator.propertyNamesSchema, it.propName) })
    }

    private fun dependencies(applicator: DependenciesValidator, instance: KsonValue): Dependencies? {
        val instanceObject = objectView(instance) ?: return null
        val triggered = applicator.dependencies.mapNotNull { (name, dependency) ->
            instanceObject.propertyMap[name]?.let { requiredBy ->
                when (dependency) {
                    is DependencyValidatorArray -> RequiredDependency(dependency.failures(instanceObject, requiredBy))
                    is DependencyValidatorSchema ->
                        SchemaDependency(requiredBy, evaluate(dependency.dependency, instanceObject))
                }
            }
        }
        return Dependencies(triggered, untriggered = triggered.size < applicator.dependencies.size)
    }

    /**
     * Adds to [evaluations] those of each property of [instance] against each of the [patterns] its name matches, and
     * the names matched to [matched]
     */
    private fun evaluatePatterns(
        patterns: List<CompiledPatternSchema>,
        instance: KsonObject,
        evaluations: MutableList<Evaluation>,
        matched: MutableSet<String>
    ) {
        for ((name, value) in instance.propertyLookup) {
            for (pattern in patterns) {
                if (!pattern.regex.containsMatchIn(name)) continue
                matched.add(name)
                pattern.schema?.let { evaluations.add(evaluate(it, value)) }
            }
        }
    }
}

/** [question] asked of [schema] applied to [instance], each value compared by identity */
private class TargetQuestion(val schema: KsonValue, val instance: KsonValue, val question: Question) {
    override fun equals(other: Any?): Boolean =
        other is TargetQuestion && other.schema === schema && other.instance === instance && other.question == question

    // hashing a value hashes everything in it, so hash where the values are instead
    override fun hashCode(): Int =
        (schema.location.hashCode() * 31 + instance.location.hashCode()) * 31 + question.hashCode()
}

/** [size] evaluations, each worked out by [evaluateAt] when first read */
private class LazyEvaluations(override val size: Int, private val evaluateAt: (Int) -> Evaluation) : AbstractList<Evaluation>() {
    private val evaluations = arrayOfNulls<Evaluation>(size)

    override fun get(index: Int): Evaluation = evaluations[index] ?: evaluateAt(index).also { evaluations[index] = it }
}

/** What a `false` schema asserts: that no value is valid */
private object FalseSchemaAssertion : SchemaAssertion {
    override val whenUnfinished = WhenUnfinished.SETTLED

    override fun failures(value: KsonValue): List<LoggedMessage> =
        listOf(LoggedMessage(value.location, MessageType.SCHEMA_FALSE_SCHEMA_ERROR.create()))
}
