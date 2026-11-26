package org.kson.schema.validators

import org.kson.schema.JsonSchema

/**
 * `allOf`, which applies the members that compile.  [declared] holds every member at its index in the `allOf` list,
 * with null where a member doesn't compile.
 */
internal class AllOfValidator(internal val declared: List<JsonSchema?>) : SchemaApplicator {
    /** The members that compile, in the order they are declared */
    internal val allOf: List<JsonSchema> = declared.filterNotNull()
}
