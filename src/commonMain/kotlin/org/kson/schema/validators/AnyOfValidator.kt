package org.kson.schema.validators

import org.kson.schema.JsonSchema

/**
 * `anyOf`, which applies the branches that compile.  [declared] holds every branch at its index in the `anyOf` list,
 * with null where a branch doesn't compile.
 */
internal class AnyOfValidator(internal val declared: List<JsonSchema?>) : SchemaApplicator {
    /** The branches that compile, in the order they are declared */
    internal val anyOf: List<JsonSchema> = declared.filterNotNull()
}
