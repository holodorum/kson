package org.kson.schema.keywords

import org.kson.parser.MessageSink
import org.kson.schema.JsonSchema
import org.kson.schema.ValidationContext
import org.kson.value.KsonValue

/** The `else` keyword: [schema] applies to an instance that is not valid against the adjacent [If] */
internal class Else(val schema: JsonSchema) : Applicator {
    override fun validate(ksonValue: KsonValue, messageSink: MessageSink, context: ValidationContext) {
        val adjacentIf = context.adjacent<If>() ?: return
        // when the outcome is incomplete, either this accepts the instance or `then` applies instead
        if (adjacentIf.outcome(ksonValue, context.sourceContext) != If.Outcome.INVALID) return
        schema.validate(ksonValue, messageSink, context.sourceContext)
    }
}
