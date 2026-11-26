package org.kson.schema

/**
 * A subschema under [keyword], and the part of the instance it [applies] to.
 *
 * @param declared The subschema as written, before the `$ref`s that hide the keywords beside it are followed.  For the
 *   schema that a `$ref` keeping the keywords beside it names, it is that schema.
 * @param choice The [SchemaChoice] this subschema belongs to, if any.  All alternatives of an `anyOf` or `oneOf`
 *   share one choice, and so do an `if` and its `then` and `else`.
 */
class Subschema internal constructor(
    val keyword: String,
    val declared: SchemaNode,
    val applies: Applies,
    val choice: SchemaChoice?
) {
    /**
     * [declared], with the `$ref`s that hide the keywords beside them followed (see
     * [IndexedSchemaDocuments.resolveRefIfPresent]), found when first read
     */
    val resolved: SchemaNode by lazy { declared.indexedDocuments.resolveRefIfPresent(declared) }
}
