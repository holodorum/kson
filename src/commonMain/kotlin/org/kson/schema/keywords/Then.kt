package org.kson.schema.keywords

import org.kson.parser.MessageSink
import org.kson.schema.JsonSchema
import org.kson.schema.ValidationContext
import org.kson.schema.isValid
import org.kson.value.KsonValue

/** The `then` keyword: [schema] applies to an instance that is valid against the adjacent [If] */
internal class Then(val schema: JsonSchema) : Applicator {
    override fun validate(ksonValue: KsonValue, messageSink: MessageSink, context: ValidationContext) {
        val adjacentIf = context.adjacent<If>() ?: return
        val applies = when (adjacentIf.outcome(ksonValue, context.sourceContext)) {
            If.Outcome.VALID -> true
            If.Outcome.INVALID -> false
            // full validation would apply the `else`, so `then` applies only if the `else` rejects the instance
            If.Outcome.INCOMPLETE ->
                context.adjacent<Else>()?.schema?.isValid(ksonValue, MessageSink(), context.sourceContext) == false
        }
        if (applies) schema.validate(ksonValue, messageSink, context.sourceContext)
    }
}
