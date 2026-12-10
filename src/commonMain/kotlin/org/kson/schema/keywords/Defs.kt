package org.kson.schema.keywords

import org.kson.schema.JsonSchema

/**
 * The Draft 2020-12 `$defs` keyword, read from Draft 7's `definitions`: the schemas a schema holds for `$ref`s to
 * point to, [by name][byName].  It applies none of them.
 */
internal class Defs(val byName: Map<String, JsonSchema>) : Keyword
