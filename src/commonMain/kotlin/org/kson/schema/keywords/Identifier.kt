package org.kson.schema.keywords

/** A keyword that sets the URI of its schema, or the base URI of the references in it, and constrains nothing */
internal sealed interface Identifier : Keyword

/** The `$id` keyword */
internal class Id(val value: String) : Identifier
