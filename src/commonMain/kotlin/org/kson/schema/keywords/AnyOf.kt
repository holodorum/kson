package org.kson.schema.keywords

import org.kson.value.KsonValue
import org.kson.parser.MessageSink
import org.kson.parser.messages.MessageType.SCHEMA_ANY_OF_VALIDATION_FAILED
import org.kson.schema.JsonSchema
import org.kson.schema.takeUnlessNoSchema
import org.kson.validation.SourceContext

/**
 * The `anyOf` keyword: the instance must be valid by at least one of its [branches].  A branch that is no schema is
 * not tried, so an `anyOf` whose branches all are no schema rejects every instance.
 */
class AnyOf internal constructor(override val branches: List<JsonSchema>) : BranchingApplicator {

    private val branchesToTry = branches.mapNotNull { it.takeUnlessNoSchema() }

    override fun validate(ksonValue: KsonValue, messageSink: MessageSink, sourceContext: SourceContext) {
        val matchAttemptMessageSinks: MutableList<LabelledMessageSink> = mutableListOf()
        val anyValid = branchesToTry.any {
            val anyOfMessageSink = MessageSink()
            it.validate(ksonValue, anyOfMessageSink, sourceContext)
            matchAttemptMessageSinks.add(LabelledMessageSink(it.descriptionWithDefault(), anyOfMessageSink))
            !anyOfMessageSink.hasMessages()
        }

        if (!anyValid) {
            reportUnionMatchFailure(
                branchesToTry, ksonValue, messageSink, matchAttemptMessageSinks,
                SCHEMA_ANY_OF_VALIDATION_FAILED.create(), sourceContext
            )
        }
    }
}
