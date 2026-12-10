package org.kson.schema.validators

import org.kson.value.KsonValue
import org.kson.parser.MessageSink
import org.kson.schema.JsonSchema
import org.kson.validation.SourceContext

/** The `allOf` keyword: every one of its [members] applies to the instance */
class AllOfValidator internal constructor(val members: List<JsonSchema>) : Applicator {

    override fun validate(ksonValue: KsonValue, messageSink: MessageSink, sourceContext: SourceContext) {
        // log any and all error we see from this collection of schemas we must satisfy.
        members.filterNot { it.isNoSchema }.forEach {
            it.validate(ksonValue, messageSink, sourceContext)
        }
    }
}
