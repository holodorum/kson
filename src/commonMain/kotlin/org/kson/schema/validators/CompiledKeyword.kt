package org.kson.schema.validators

import org.kson.value.KsonValue

// schema todo capture file/location info from schema to link back to schema def?
/**
 * What a schema keyword compiles to: a [SchemaAssertion], which checks the instance itself, or a [SchemaApplicator],
 * which applies subschemas to the instance or to its parts
 */
internal sealed interface CompiledKeyword {
    // schema todo introspection on the execution interface: this asks a keyword what it *declares*,
    //   not whether a document passes.  It exists because a schema keeps only its compiled keywords,
    //   so callers must recover declarations by casting (see JsonObjectSchema.ownPinnedProperties).
    //   If a third consumer needs that, give JsonObjectSchema a parsed declaration model instead and
    //   drop this method.
    /** The finite set of values this keyword restricts its target to (const/enum), or null if it doesn't pin to a finite set. */
    fun pinnedValues(): Set<KsonValue>? = null
}

/**
 * A keyword that applies subschemas to the instance or to its parts, such as `allOf` or `properties`: it holds its
 * compiled subschemas, and what each applies to
 */
internal sealed interface SchemaApplicator : CompiledKeyword
