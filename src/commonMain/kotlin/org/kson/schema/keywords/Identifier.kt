package org.kson.schema.keywords

import org.kson.schema.SchemaDocumentIndex

/** A keyword that sets the URI of its schema, or the base URI of the references in it, and constrains nothing */
internal sealed interface Identifier : Keyword

/** The `$id` keyword.  [SchemaDocumentIndex] resolves references by it, before the keywords are read. */
internal class Id(val value: String) : Identifier
