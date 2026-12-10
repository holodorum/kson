package org.kson.schema.keywords

/**
 * The `$comment` keyword: a comment from the schema's authors to its readers or maintainers (Draft 7 Core 9).  It
 * neither constrains nor annotates the instance.
 */
internal class Comment(val value: String) : Keyword
