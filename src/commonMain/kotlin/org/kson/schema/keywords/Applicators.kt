package org.kson.schema.keywords

/** A keyword that asserts something of the instance itself and holds no schema */
internal sealed interface Assertion : Keyword

/** A keyword that applies the schemas it holds to the instance, or to part of it */
sealed interface Applicator : Keyword
