package org.kson.schema

import org.kson.parser.LoggedMessage
import org.kson.parser.messages.MessageType
import org.kson.schema.validators.AllOfValidator
import org.kson.schema.validators.AnyOfValidator
import org.kson.schema.validators.CompiledKeyword
import org.kson.schema.validators.ContainsValidator
import org.kson.schema.validators.DependenciesValidator
import org.kson.schema.validators.IfValidator
import org.kson.schema.validators.ItemsValidator
import org.kson.schema.validators.NotValidator
import org.kson.schema.validators.OneOfValidator
import org.kson.schema.validators.PropertiesValidator
import org.kson.schema.validators.PropertyNamesValidator
import org.kson.schema.validators.RefValidator
import org.kson.schema.validators.SchemaAssertion
import org.kson.schema.validators.WhenUnfinished
import org.kson.value.KsonValue

/** Evaluates compiled schemas against instances, recording what each keyword finds */
internal object SchemaEvaluator {
    /** The record of [schema] evaluated against [instance] */
    fun evaluate(schema: JsonSchema, instance: KsonValue): Evaluation = when (schema) {
        is JsonBooleanSchema -> Evaluation(
            schema,
            instance,
            if (schema.valid) emptyList() else listOf(asserted(FalseSchemaAssertion, instance))
        )
        is JsonObjectSchema -> Evaluation(schema, instance, steps(schema, instance))
    }

    private fun steps(schema: JsonObjectSchema, instance: KsonValue): List<Step> {
        val steps = ArrayList<Step>(schema.keywords.size + 1)
        schema.typeValidator?.let { steps.add(asserted(it, instance)) }
        schema.keywords.mapTo(steps) { step(it, instance) }
        return steps
    }

    private fun step(keyword: CompiledKeyword, instance: KsonValue): Step = when (keyword) {
        is SchemaAssertion -> asserted(keyword, instance)
        is AllOfValidator -> AllOf(keyword.allOf.map { evaluate(it, instance) })
        is AnyOfValidator -> Union(exclusive = false, keyword.anyOf.map { evaluate(it, instance) })
        is OneOfValidator -> Union(exclusive = true, keyword.oneOf.map { evaluate(it, instance) })
        is NotValidator -> Not(evaluate(keyword.notSchema, instance))
        is IfValidator -> Conditional(
            evaluate(keyword.ifSchema, instance),
            keyword.thenSchema?.let { evaluate(it, instance) },
            keyword.elseSchema?.let { evaluate(it, instance) }
        )
        is PropertiesValidator, is ItemsValidator, is ContainsValidator, is PropertyNamesValidator,
        is DependenciesValidator, is RefValidator -> Opaque(keyword, instance)
    }

    private fun asserted(assertion: SchemaAssertion, instance: KsonValue) =
        Asserted(assertion, assertion.failures(instance))
}

/** What a `false` schema asserts: that no value is valid */
private object FalseSchemaAssertion : SchemaAssertion {
    override val whenUnfinished = WhenUnfinished.VERDICT

    override fun failures(value: KsonValue): List<LoggedMessage> =
        listOf(LoggedMessage(value.location, MessageType.SCHEMA_FALSE_SCHEMA_ERROR.create()))
}
