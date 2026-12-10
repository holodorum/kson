package org.kson.schema.keywords

import org.kson.schema.JsonSchema

/** A keyword that asserts something of the instance itself and holds no schema */
internal sealed interface Assertion : Keyword

/** A keyword that applies the schemas it holds to the instance, or to part of it */
sealed interface Applicator : Keyword

/** An [Applicator] that holds one [schema] */
internal sealed interface SingleSchemaApplicator : Applicator {
    val schema: JsonSchema
}
