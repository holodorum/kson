package org.kson.schema.keywords

import org.kson.schema.JsonSchema

/** A keyword that asserts something of the instance itself and holds no schema */
internal sealed interface Assertion : Keyword

/** A keyword that applies the schemas it holds to the instance, or to part of it */
sealed interface Applicator : Keyword

/**
 * `anyOf` or `oneOf`: an [Applicator] that applies alternatives to the instance itself.  Each alternative is a
 * *branch*: which of the [branches] apply to a given instance depends on the instance.
 */
sealed interface BranchingApplicator : Applicator {
    /** Every branch the keyword holds, at the position the schema gives it, including one that is no schema */
    val branches: List<JsonSchema>
}

/** An [Applicator] that holds one [schema] */
internal sealed interface SingleSchemaApplicator : Applicator {
    val schema: JsonSchema
}

/** An [Applicator] that applies its schemas to the properties or the items of the instance */
sealed interface ChildApplicator : Applicator {
    /** The schemas this keyword requires the value of the property [name] of an object to be valid by */
    fun forProperty(name: String): List<JsonSchema> = emptyList()

    /** The schemas this keyword requires the item at [index] of an array to be valid by */
    fun forItem(index: Int): List<JsonSchema> = emptyList()
}
