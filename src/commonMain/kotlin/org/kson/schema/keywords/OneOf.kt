package org.kson.schema.keywords

import org.kson.value.KsonValue
import org.kson.parser.MessageSink
import org.kson.parser.messages.MessageType.SCHEMA_ONE_OF_MULTIPLE_MATCHES
import org.kson.parser.messages.MessageType.SCHEMA_ONE_OF_VALIDATION_FAILED
import org.kson.schema.JsonSchema
import org.kson.schema.takeUnlessNoSchema
import org.kson.validation.SourceContext
import org.kson.validation.ValidationMode

/**
 * The `oneOf` keyword: the instance must be valid by exactly one of its [branches].  A branch that is no schema is
 * not tried, so a `oneOf` whose branches all are no schema rejects every instance.
 */
class OneOf internal constructor(override val branches: List<JsonSchema>) : BranchingApplicator {

    private val branchesToTry = branches.mapNotNull { it.takeUnlessNoSchema() }

    override fun validate(ksonValue: KsonValue, messageSink: MessageSink, sourceContext: SourceContext) {
        val matchAttemptMessageSinks: MutableList<LabelledMessageSink> = mutableListOf()
        val matchedSchemas: MutableList<JsonSchema> = mutableListOf()

        // every branch is evaluated, since more than one matching is itself a failure
        branchesToTry.forEach {
            val oneOfMessageSink = MessageSink()
            it.validate(ksonValue, oneOfMessageSink, sourceContext)
            matchAttemptMessageSinks.add(LabelledMessageSink(it.descriptionWithDefault(), oneOfMessageSink))
            if (!oneOfMessageSink.hasMessages()) {
                matchedSchemas.add(it)
            }
        }

        when {
            matchedSchemas.size == 1 -> { /* success */ }

            matchedSchemas.isEmpty() -> {
                reportUnionMatchFailure(
                    branchesToTry, ksonValue, messageSink, matchAttemptMessageSinks,
                    SCHEMA_ONE_OF_VALIDATION_FAILED.create(), sourceContext
                )
            }

            // a half-typed document may match several branches until the disambiguating value is typed
            sourceContext.mode == ValidationMode.PARTIAL -> { /* viable */ }

            else -> {
                val matchedDescriptions = matchedSchemas.joinToString(", ") { it.descriptionWithDefault() }
                messageSink.error(ksonValue.location.trimToFirstLine(), SCHEMA_ONE_OF_MULTIPLE_MATCHES.create(matchedDescriptions))
            }
        }
    }
}
