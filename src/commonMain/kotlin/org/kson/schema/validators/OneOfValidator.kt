package org.kson.schema.validators

import org.kson.schema.JsonSchema

/**
 * `oneOf`, which applies the branches that compile.  [declared] holds every branch at its index in the `oneOf` list,
 * with null where a branch doesn't compile.
 */
internal class OneOfValidator(internal val declared: List<JsonSchema?>) : SchemaApplicator {
    /** The branches that compile, in the order they are declared */
    internal val oneOf: List<JsonSchema> = declared.filterNotNull()
}
