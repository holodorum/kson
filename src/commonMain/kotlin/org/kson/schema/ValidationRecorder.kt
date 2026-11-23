package org.kson.schema

import org.kson.value.KsonValue

/**
 * For tests: sees each validation of a value that isn't part of another validation.  The test that compares
 * [SchemaEvaluator]'s reports with the validators' records its corpus with it.  Not safe across threads.
 */
internal object ValidationRecorder {
    /** Called with the schema and the value of each such validation, while set */
    var record: ((JsonSchema, KsonValue) -> Unit)? = null

    private var depth = 0

    /** Runs [validate], the validation of [value] against [schema], letting [record] see it if it isn't nested */
    fun observe(schema: JsonSchema, value: KsonValue, validate: () -> Unit) {
        depth++
        try {
            if (depth == 1) record?.invoke(schema, value)
            validate()
        } finally {
            depth--
        }
    }
}
