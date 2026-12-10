package org.kson.schema

import org.kson.schema.keywords.RefChainEnd
import org.kson.schema.keywords.followRefs
import org.kson.KsonCore
import org.kson.parser.messages.MessageType
import org.kson.schema.keywords.Defs
import org.kson.schema.keywords.Properties
import org.kson.uri.UriReference
import org.kson.value.KsonObject
import org.kson.value.KsonString
import org.kson.value.navigation.json_pointer.JsonPointer
import org.kson.walker.TreePointer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * Tests for how [IndexedSchemaDocuments] indexes schemas and resolves `$ref`s among them.
 */
class IndexedSchemaDocumentsTest {

    private fun value(source: String): KsonObject = KsonCore.parseToAst(source).ksonValue as KsonObject

    /** The schema [ref] names, resolved against the root schema's base URI, or null when it names none */
    private fun IndexedSchemaDocuments.schemaNamedBy(ref: String): JsonSchema? =
        placeNamedBy(rootSchema.baseUri.resolve(ref))?.let(::schemaAt)

    /** The schema [ref] names among the documents of [schema] alone, as [schemaNamedBy] finds it */
    private fun schemaNamedBy(schema: String, ref: String): JsonSchema? =
        IndexedSchemaDocuments(SchemaDocument(value(schema))).schemaNamedBy(ref)

    /** Where the `$ref` chain of [schema]'s property `field` ends */
    private fun resolve(schema: String): RefChainEnd {
        val indexedDocuments = IndexedSchemaDocuments(SchemaDocument(value(schema)))
        val field = indexedDocuments.rootPlace.below(listOf("properties", "field"))
        return followRefs(indexedDocuments.schemaAt(field))
    }

    /** Resolves [schema]'s property `field`, returning its `title` and base URI. */
    private fun resolveField(schema: String): Pair<String?, String> = titleAndBaseUri(resolve(schema).schema)

    /** Resolves [schema]'s root, read under the URI it was retrieved from, returning its `title` and base URI. */
    private fun resolveRoot(schema: String): Pair<String?, String> {
        val indexedDocuments = IndexedSchemaDocuments(SchemaDocument(value(schema)))
        return titleAndBaseUri(followRefs(indexedDocuments.rootSchema).schema)
    }

    private fun titleAndBaseUri(resolved: JsonSchema): Pair<String?, String> {
        val title = (resolved.source as KsonObject).propertyLookup["title"] as? KsonString
        return title?.value to resolved.baseUri.toString()
    }

    /** Whether resolving [schema]'s property `field` ends at a `$ref` it couldn't follow. */
    private fun endsAtUnresolvedRef(schema: String): Boolean = resolve(schema) is RefChainEnd.Unresolved

    @Test
    fun followsAChainOfRefs() {
        // `first`'s title is ignored because it sits beside a `$ref`
        val schema = $$"""
            properties:
              field:
                '$ref': '#/$defs/first'
                .
              .
            '$defs':
              first:
                '$ref': '#/$defs/second'
                title: first
                .
              second:
                title: second
        """.trimIndent()
        assertEquals("second" to "", resolveField(schema))
        assertFalse(endsAtUnresolvedRef(schema))
    }

    @Test
    fun resolvesEachRefUnderTheBaseUriItsSchemaIsReadUnder() {
        // `first` is read under `outer`'s `$id`, while its own is ignored beside its `$ref`: the result is
        // `outer`'s `second`, read under outer.json rather than first.json
        val schema = $$"""
            properties:
              field:
                '$ref': '#/definitions/outer/definitions/first'
                .
              .
            definitions:
              outer:
                '$id': 'http://example.com/outer.json'
                definitions:
                  first:
                    '$id': 'http://example.com/first.json'
                    '$ref': '#/definitions/second'
                    .
                  second:
                    title: 'outer second'
                    .
                  .
                .
              second:
                title: 'root second'
        """.trimIndent()
        assertEquals("outer second" to "http://example.com/outer.json", resolveField(schema))
    }

    @Test
    fun stopsAtARefLeadingBackIntoTheChain() {
        // `second`'s `$ref` leads back to `first`, which the chain already holds, so the chain ends
        // at `second`
        val schema = $$"""
            properties:
              field:
                '$ref': '#/$defs/first'
                .
              .
            '$defs':
              first:
                '$ref': '#/$defs/second'
                title: first
                .
              second:
                '$ref': '#/$defs/first'
                title: second
        """.trimIndent()
        assertEquals("second" to "", resolveField(schema))
        assertTrue(endsAtUnresolvedRef(schema))
    }

    @Test
    fun stopsAtARefToNothing() {
        // `first`'s `$ref` names no schema, so the chain ends at `first`
        val schema = $$"""
            properties:
              field:
                '$ref': '#/$defs/first'
                .
              .
            '$defs':
              first:
                '$ref': '#/$defs/missing'
                title: first
        """.trimIndent()
        assertEquals("first" to "", resolveField(schema))
        assertTrue(endsAtUnresolvedRef(schema))
    }

    @Test
    fun stopsAtARefWithAMalformedPointer() {
        // `~2` is no JSON Pointer escape, so `first`'s `$ref` names no schema and the chain ends at `first`
        val schema = $$"""
            properties:
              field:
                '$ref': '#/$defs/first'
                .
              .
            '$defs':
              first:
                '$ref': '#/$defs/a~2b'
                title: first
        """.trimIndent()
        assertEquals("first" to "", resolveField(schema))
        assertTrue(endsAtUnresolvedRef(schema))
    }

    @Test
    fun distinguishesNotFoundFromMalformedPointer() {
        // `~2` is not a JSON Pointer escape, so the pointer is malformed even though its document is missing
        val indexedDocuments = IndexedSchemaDocuments(SchemaDocument(value($$"""
            '$defs':
              target:
                title: target
        """.trimIndent())))
        val malformed = RefResolutionFailure.MalformedPointer(MessageType.JSON_POINTER_INVALID_ESCAPE.create("2"))
        val failures = mapOf(
            $$"#/$defs/missing" to RefResolutionFailure.NotFound,
            "missing.json" to RefResolutionFailure.NotFound,
            $$"#/$defs/a~2b" to malformed,
            "missing.json#/a~2b" to malformed
        )

        assertNotNull(indexedDocuments.placeNamedBy(UriReference.parse($$"#/$defs/target")))
        for ((ref, failure) in failures) {
            val uri = UriReference.parse(ref)
            assertNull(indexedDocuments.placeNamedBy(uri), ref)
            assertEquals(failure, indexedDocuments.whyNothingIsNamedBy(uri), ref)
        }
    }

    @Test
    fun resolvesAPercentEncodedUtf8Pointer() {
        val schema = $$"""
            properties:
              field:
                '$ref': '#/$defs/caf%C3%A9'
                .
              .
            '$defs':
              café:
                title: café
        """.trimIndent()
        assertEquals("café" to "", resolveField(schema))
    }

    @Test
    fun resolvesAPointerToAPropertyNamedByDigitsWithALeadingZero() {
        val schema = $$"""
            properties:
              field:
                '$ref': '#/properties/01'
                .
              '01':
                title: '01'
        """.trimIndent()
        assertEquals("01" to "", resolveField(schema))
    }

    @Test
    fun doesNotIndexAValueAgainThroughARefByANonCanonicalIndex() {
        // indexing `x` again through the `$ref` would resolve its `$id` against the root instead of `second/`
        val schema = $$"""
            '$id': 'http://example.com/root.json'
            allOf:
              - '$ref': '#/items/01/properties/x'
                .
            items:
              - {}
              - '$id': 'http://example.com/second/'
                properties:
                  x:
                    '$id': 'x.json'
        """.trimIndent()
        assertNotNull(schemaNamedBy(schema, "http://example.com/second/x.json"))
        assertNull(schemaNamedBy(schema, "http://example.com/x.json"))
    }

    @Test
    fun resolvesAPointerWithinTheSchemaItsRefNames() {
        val schema = $$"""
            properties:
              field:
                '$ref': 'other.json#/definitions/target'
                .
              .
            definitions:
              target:
                title: 'root target'
                .
              other:
                '$id': 'other.json'
                definitions:
                  target:
                    title: 'other target'
        """.trimIndent()
        assertEquals("other target" to "other.json", resolveField(schema))
    }

    @Test
    fun readsASchemaFoundByItsIdUnderTheBaseUriItSitsUnder() {
        // `anchored` sits in other.json, so its `$id` resolves against other.json, not against root.json, which
        // refers to it
        val schema = $$"""
            '$id': 'http://example.com/root.json'
            properties:
              field:
                '$ref': 'other.json#anchored'
                .
              .
            definitions:
              other:
                '$id': 'other.json'
                definitions:
                  anchored:
                    '$id': '#anchored'
                    title: anchored
        """.trimIndent()
        assertEquals("anchored" to "http://example.com/other.json#anchored", resolveField(schema))
    }

    @Test
    fun doesNotResolveAPlainNameFragmentToAnIdWithoutOne() {
        // `#target` names a fragment of this document, which no `$id` declares; the `$id` `target` names another
        // document
        val schema = $$"""
            properties:
              field:
                '$ref': '#target'
                .
              .
            definitions:
              target:
                '$id': target
                title: target
        """.trimIndent()
        assertEquals(null to "", resolveField(schema))
        assertTrue(endsAtUnresolvedRef(schema))
    }

    @Test
    fun doesNotReadAColonInARelativePathAsAScheme() {
        // against no base, `./a:b` is the relative path `a:b`, while the `$id` `a:b` is a URI with the scheme `a`
        val schema = $$"""
            properties:
              field:
                '$ref': './a:b'
                .
              .
            definitions:
              target:
                '$id': 'a:b'
                title: target
        """.trimIndent()
        assertEquals(null to "", resolveField(schema))
        assertTrue(endsAtUnresolvedRef(schema))
    }

    @Test
    fun doesNotResolveARefToAnIdUnderDefs() {
        // Draft 7 has no `$defs`, so `target` is data, whose `$id` identifies no schema
        val schema = $$"""
            properties:
              field:
                '$ref': 'http://example.com/target.json'
                .
              .
            '$defs':
              target:
                '$id': 'http://example.com/target.json'
                title: target
        """.trimIndent()
        assertEquals(null to "", resolveField(schema))
        assertTrue(endsAtUnresolvedRef(schema))
    }

    @Test
    fun doesNotResolveARefToAnIdBesideARef() {
        val schema = $$"""
            properties:
              field:
                '$ref': 'http://example.com/target.json'
                .
              .
            definitions:
              target:
                '$id': 'http://example.com/target.json'
                '$ref': '#/definitions/other'
                .
              other:
                title: other
        """.trimIndent()
        assertEquals(null to "", resolveField(schema))
        assertTrue(endsAtUnresolvedRef(schema))
    }

    @Test
    fun doesNotLetAnIdBesideARefReplaceTheSchemaWithThatId() {
        val schema = $$"""
            properties:
              field:
                '$ref': 'http://example.com/target.json'
                .
              .
            definitions:
              target:
                '$id': 'http://example.com/target.json'
                title: target
                .
              impostor:
                '$id': 'http://example.com/target.json'
                '$ref': '#/definitions/other'
                .
              other:
                title: other
        """.trimIndent()
        assertEquals("target" to "http://example.com/target.json", resolveField(schema))
    }

    @Test
    fun resolvesAnIdSharedByReferencedValuesToTheDeepestOne() {
        // `shallow` is referenced after `deep`, through `hook`
        val schema = $$"""
            allOf:
              - '$ref': '#/extension/deep/a/b'
              - '$ref': '#/extension/hook'
                .
            properties:
              field:
                '$ref': 'http://x.test/shared.json'
                .
              .
            extension:
              hook:
                '$ref': '#/extension/shallow'
                .
              shallow:
                '$id': 'http://x.test/shared.json'
                title: shallow
                .
              deep:
                a:
                  b:
                    '$id': 'http://x.test/shared.json'
                    title: deep
        """.trimIndent()
        assertEquals("deep" to "http://x.test/shared.json", resolveField(schema))
    }

    @Test
    fun resolvesAnIdSharedByADeeperAndALaterSchemaToTheDeeperOne() {
        val schema = $$"""
            properties:
              field:
                '$ref': 'http://x.test/shared.json'
                .
              .
            definitions:
              a:
                definitions:
                  b:
                    '$id': 'http://x.test/shared.json'
                    title: deep
                    .
                  .
                .
              c:
                '$id': 'http://x.test/shared.json'
                title: 'shallow later'
        """.trimIndent()
        assertEquals("deep" to "http://x.test/shared.json", resolveField(schema))
    }

    @Test
    fun resolvesAnIdSharedByEquallyDeepValuesToTheLastOne() {
        // whichever is referenced first, `second` comes after `first` in the document
        for (refs in listOf(listOf("first", "second"), listOf("second", "first"))) {
            val schema = $$"""
                allOf:
                  - '$ref': '#/extension/$${refs[0]}'
                  - '$ref': '#/extension/$${refs[1]}'
                    .
                properties:
                  field:
                    '$ref': 'http://x.test/shared.json'
                    .
                  .
                extension:
                  first:
                    '$id': 'http://x.test/shared.json'
                    title: first
                    .
                  second:
                    '$id': 'http://x.test/shared.json'
                    title: second
            """.trimIndent()
            assertEquals("second" to "http://x.test/shared.json", resolveField(schema), "refs in order $refs")
        }
    }

    @Test
    fun resolvesAnIdSharedByDocumentRootsToTheLastDocument() {
        val documents = listOf("first", "second").map { name ->
            val source = $$"""
                '$id': 'http://x.test/shared.json'
                title: $$name
            """.trimIndent()
            SchemaDocument(value(source), UriReference.parse("http://x.test/$name.json"))
        }
        val indexedDocuments = IndexedSchemaDocuments(SchemaDocument(value("{}")), documents)

        val shared = assertNotNull(indexedDocuments.schemaNamedBy("http://x.test/shared.json"))

        assertEquals("second" to "http://x.test/shared.json", titleAndBaseUri(shared))
    }

    @Test
    fun resolvesAUriSharedByADocumentAndADeeperIdToTheDocument() {
        val root = value($$"""
            definitions:
              a:
                definitions:
                  b:
                    '$id': 'file:///other.json'
                    title: embedded
        """.trimIndent())
        val indexedDocuments = IndexedSchemaDocuments(
            SchemaDocument(root, UriReference.parse("file:///root.json")),
            listOf(SchemaDocument(value("title: supplied"), UriReference.parse("file:///other.json")))
        )

        val other = assertNotNull(indexedDocuments.schemaNamedBy("file:///other.json"))

        assertEquals("supplied" to "file:///other.json", titleAndBaseUri(other))
    }

    @Test
    fun resolvesAUriSharedByADocumentAndALaterIdToTheDocument() {
        val other = value($$"""
            '$id': 'file:///root.json'
            title: other
        """.trimIndent())
        val indexedDocuments = IndexedSchemaDocuments(
            SchemaDocument(value("title: root"), UriReference.parse("file:///root.json")),
            listOf(SchemaDocument(other, UriReference.parse("file:///other.json")))
        )

        val root = assertNotNull(indexedDocuments.schemaNamedBy("file:///root.json"))

        assertEquals("root" to "file:///root.json", titleAndBaseUri(root))
    }

    @Test
    fun resolvesTheMetaSchemaUriToTheBuiltInOne() {
        val schema = $$"""
            properties:
              field:
                '$ref': 'http://json-schema.org/draft-07/schema#'
        """.trimIndent()
        assertSame(KsonDraft7MetaSchema.schemaValue, resolve(schema).schema.source)
    }

    @Test
    fun resolvesRefsWithinARootWithTheMetaSchemaIdToThatRoot() {
        val root = value($$"""
            '$id': 'http://json-schema.org/draft-07/schema#'
            title: root
            definitions:
              mine:
                title: mine
        """.trimIndent())
        val indexedDocuments = IndexedSchemaDocuments(SchemaDocument(root))

        val mine = assertNotNull(indexedDocuments.schemaNamedBy("#/definitions/mine"))
        val self = assertNotNull(indexedDocuments.schemaNamedBy("#"))

        assertEquals("mine" to "http://json-schema.org/draft-07/schema", titleAndBaseUri(mine))
        assertEquals("root" to "http://json-schema.org/draft-07/schema", titleAndBaseUri(self))
    }

    @Test
    fun resolvesTheMetaSchemaUriToADocumentSuppliedUnderIt() {
        val indexedDocuments = IndexedSchemaDocuments(
            SchemaDocument(value("{}")),
            listOf(SchemaDocument(value("title: custom"), UriReference.parse(KsonDraft7MetaSchema.ID)))
        )

        val metaSchema = assertNotNull(indexedDocuments.schemaNamedBy(KsonDraft7MetaSchema.ID))

        assertEquals("custom" to KsonDraft7MetaSchema.ID, titleAndBaseUri(metaSchema))
    }

    @Test
    fun resolvesTheMetaSchemaUriToADocumentWithThatId() {
        val vendored = value($$"""
            '$id': 'http://json-schema.org/draft-07/schema#'
            definitions:
              custom:
                title: custom
        """.trimIndent())
        val indexedDocuments = IndexedSchemaDocuments(
            SchemaDocument(value("{}")),
            listOf(SchemaDocument(vendored, UriReference.parse("file:///vendored.json")))
        )

        val custom = assertNotNull(indexedDocuments.schemaNamedBy("http://json-schema.org/draft-07/schema#/definitions/custom"))

        assertEquals("custom" to "http://json-schema.org/draft-07/schema", titleAndBaseUri(custom))
    }

    @Test
    fun indexesAPointerTargetWithinTheDeepestSchemaSharingAnId() {
        // `s1` is read before the deeper `s2`.  Under `definitions`, read before `allOf`, the pointer into shared.json
        // is first followed once `s1` has that id, and finds nothing in `s1`; under `dependencies`, read after
        // `allOf`, it is first followed before any schema has the id.  Either way it finds `t` only once `s2`, the
        // deepest, has the id.
        for (keyword in listOf("definitions", "dependencies")) {
            val root = value($$"""
                allOf: [{ '$ref': 'http://x.test/shared.json#/extension/t' }]
                $$keyword: {
                  s1: { '$id': 'http://x.test/shared.json' }
                  a: {
                    definitions: {
                      s2: { '$id': 'http://x.test/shared.json', extension: { t: { '$ref': 'dep.json' } } }
                    }
                  }
                }
            """.trimIndent())
            val indexedDocuments = IndexedSchemaDocuments(SchemaDocument(root, UriReference.parse("file:///root.json")))

            assertEquals(
                listOf(UriReference.parse("http://x.test/dep.json")),
                indexedDocuments.missingDocumentUris,
                "`s1` and `s2` under $keyword"
            )
        }
    }

    @Test
    fun indexesAPointerTargetWithinTheSchemaASharedIdFallsBackTo() {
        // `a` is read under root.json before `hook` makes `e` a schema, so s.json identifies `a`, deeper than `b`,
        // until `a` is read again under `e`'s `$id`.  Under `definitions`, read before `allOf`, `b` has s.json before
        // `a` and the pointer into s.json finds `t` in `b` at once; under `dependencies`, read after `allOf`, it finds
        // `t` only once s.json falls back to `b`.
        for (keyword in listOf("definitions", "dependencies")) {
            val root = value($$"""
                allOf: [
                  { '$ref': '#/extension/e/a' },
                  { '$ref': 'file:///s.json#/extension/t' },
                  { '$ref': '#/extension/hook' }
                ]
                $$keyword: {
                  b: { '$id': 'file:///s.json', extension: { t: { '$ref': 'dep.json' } } }
                }
                extension: {
                  hook: { '$ref': '#/extension/e' }
                  e: { '$id': 'http://e.test/', a: { '$id': 's.json' } }
                }
            """.trimIndent())
            val indexedDocuments = IndexedSchemaDocuments(SchemaDocument(root, UriReference.parse("file:///root.json")))

            assertEquals(
                listOf(UriReference.parse("file:///dep.json")),
                indexedDocuments.missingDocumentUris,
                "`b` under $keyword"
            )
        }
    }

    @Test
    fun readsAPointerRefAgainWhenTheSchemaItNamesMovesToAnotherUri() {
        // `a` is deeper than `b`, so it takes s.json until `e`'s `$id`, found late through `hook2`, moves it away.
        // Under `definitions`, read before `allOf`, the pointer into s.json finds `t` in `b` before `a` takes s.json;
        // under `dependencies`, read after `allOf`, it finds `t` only when read again once `a` has moved away.
        for (keyword in listOf("definitions", "dependencies")) {
            val root = value($$"""
                allOf: [
                  { '$ref': '#/extension/e/x/y/a' },
                  { '$ref': 'file:///s.json#/extension/t' },
                  { '$ref': '#/extension/hook2' }
                ]
                $$keyword: {
                  b: { '$id': 'file:///s.json', extension: { t: { '$ref': 'dep.json' } } }
                }
                extension: {
                  hook2: { '$ref': '#/extension/hook' }
                  hook: { '$ref': '#/extension/e' }
                  e: { '$id': 'http://e.test/', x: { y: { a: { '$id': 's.json' } } } }
                }
            """.trimIndent())
            val indexedDocuments = IndexedSchemaDocuments(SchemaDocument(root, UriReference.parse("file:///root.json")))

            assertEquals(
                listOf(UriReference.parse("file:///dep.json")),
                indexedDocuments.missingDocumentUris,
                "`b` under $keyword"
            )
        }
    }

    @Test
    fun doesNotResolveARefToAnIdInAKeywordBesideARef() {
        val schema = $$"""
            properties:
              field:
                '$ref': 'http://example.com/nested.json'
                .
              .
            definitions:
              holder:
                '$ref': '#/definitions/other'
                definitions:
                  nested:
                    '$id': 'http://example.com/nested.json'
                    title: nested
                    .
                  .
                .
              other:
                title: other
        """.trimIndent()
        assertEquals(null to "", resolveField(schema))
        assertTrue(endsAtUnresolvedRef(schema))
    }

    @Test
    fun resolvesARefToAnIdBesideARefThatIsNotAString() {
        val schema = $$"""
            properties:
              field:
                '$ref': 'http://example.com/holder/nested.json'
                .
              .
            definitions:
              holder:
                '$id': 'http://example.com/holder/'
                '$ref': 42
                definitions:
                  nested:
                    '$id': 'nested.json'
                    title: nested
        """.trimIndent()
        assertEquals("nested" to "http://example.com/holder/nested.json", resolveField(schema))
    }

    @Test
    fun resolvesAPointerIntoAKeywordBesideARefUnderTheBaseUriIgnoringItsId() {
        val schema = $$"""
            '$id': 'http://example.com/root.json'
            properties:
              field:
                '$ref': '#/allOf/0/definitions/target'
                .
              .
            allOf:
              - '$id': 'http://example.com/ignored.json'
                '$ref': '#/definitions/other'
                definitions:
                  target:
                    title: target
                    .
                  .
                .
            definitions:
              other: {}
        """.trimIndent()
        assertEquals("target" to "http://example.com/root.json", resolveField(schema))
    }

    @Test
    fun resolvesAPointerIntoDefsUnderTheRootsBaseUri() {
        // Draft 7 has no `$defs`, so `outer` is data, whose `$id` sets no base URI for `inner`
        val schema = $$"""
            '$id': 'http://example.com/root.json'
            properties:
              field:
                '$ref': '#/$defs/outer/$defs/inner'
                .
              .
            '$defs':
              outer:
                '$id': 'http://example.com/outer.json'
                '$defs':
                  inner:
                    title: inner
        """.trimIndent()
        assertEquals("inner" to "http://example.com/root.json", resolveField(schema))
    }

    @Test
    fun ignoresAnIdOfDataAlongAPointer() {
        // only `x` is referenced, so `deep` is data: its `$id` neither sets the base URI for `x` nor identifies `deep`
        val schema = $$"""
            '$id': 'http://example.com/root.json'
            properties:
              field:
                '$ref': '#/extension/deep/x'
                .
              .
            extension:
              deep:
                '$id': 'http://example.com/deep.json'
                x:
                  title: x
        """.trimIndent()
        assertEquals("x" to "http://example.com/root.json", resolveField(schema))
        assertNull(schemaNamedBy(schema, "http://example.com/deep.json"))
    }

    @Test
    fun readsValuesUnderTheIdOfAnEnclosingSchemaFoundAfterThem() {
        // only `hook` makes `outer` a schema, so `inner` and `link` may be read before `outer`'s `$id` applies
        val deepRefs = listOf("#/extension/outer/inner", "#/extension/outer/link")
        for (refs in listOf(deepRefs + "#/extension/hook", listOf("#/extension/hook") + deepRefs)) {
            val schema = $$"""
                allOf:
                  - '$ref': '$${refs[0]}'
                  - '$ref': '$${refs[1]}'
                  - '$ref': '$${refs[2]}'
                    .
                properties:
                  field:
                    '$ref': 'http://example.com/outer/target.json'
                    .
                  .
                extension:
                  hook:
                    '$ref': '#/extension/outer'
                    .
                  outer:
                    '$id': 'http://example.com/outer/'
                    inner:
                      '$id': 'inner.json'
                      title: inner
                      .
                    link:
                      '$ref': '#/extension/target'
                      .
                    extension:
                      target:
                        '$id': 'target.json'
                        title: target
            """.trimIndent()
            val order = "refs in order $refs"
            assertEquals("target" to "http://example.com/outer/target.json", resolveField(schema), order)
            val inner = assertNotNull(schemaNamedBy(schema, "http://example.com/outer/inner.json"), order)
            assertEquals("inner" to "http://example.com/outer/inner.json", titleAndBaseUri(inner), order)
            assertNull(schemaNamedBy(schema, "inner.json"), order)
        }
    }

    @Test
    fun resolvesAPointerWithinASchemaWithARelativeId() {
        // `other`'s `$id` resolves against the root's once, so `a` is read under sub/other.json rather than
        // sub/sub/other.json
        val schema = $$"""
            '$id': 'http://example.com/root.json'
            properties:
              field:
                '$ref': 'sub/other.json#/definitions/a'
                .
              .
            definitions:
              other:
                '$id': 'sub/other.json'
                definitions:
                  a:
                    title: a
        """.trimIndent()
        assertEquals("a" to "http://example.com/sub/other.json", resolveField(schema))
    }

    @Test
    fun resolvesAPointerWithinASchemaWithARelativeIdWithoutARootId() {
        val schema = $$"""
            properties:
              field:
                '$ref': 'sub/other.json#/definitions/a'
                .
              .
            definitions:
              other:
                '$id': 'sub/other.json'
                definitions:
                  a:
                    title: a
        """.trimIndent()
        assertEquals("a" to "sub/other.json", resolveField(schema))
    }

    @Test
    fun resolvesARefUnderARelativeRootId() {
        // the ref and `other`'s `$id` both resolve against the root's `$id`, to sub/other.json
        val schema = $$"""
            '$id': 'sub/root.json'
            properties:
              field:
                '$ref': 'other.json'
                .
              .
            definitions:
              other:
                '$id': 'other.json'
                title: other
        """.trimIndent()
        assertEquals("other" to "sub/other.json", resolveField(schema))
    }

    @Test
    fun resolvesARootRefBesideTheRootIdInTheRootDocument() {
        // `target` is read under the retrieval URI, which is empty here
        val schema = $$"""
            '$id': 'http://example.com/root.json'
            '$ref': '#/$defs/target'
            '$defs':
              target:
                title: target
        """.trimIndent()
        assertEquals("target" to "", resolveRoot(schema))
    }

    @Test
    fun resolvesARefWithoutAFragmentToAnIdWithAnEmptyOne() {
        // `other.json#` identifies the same schema as `other.json`
        val schema = $$"""
            properties:
              field:
                '$ref': 'other.json'
                .
              .
            definitions:
              other:
                '$id': 'other.json#'
                title: other
        """.trimIndent()
        assertEquals("other" to "other.json", resolveField(schema))
    }

    @Test
    fun resolvesAPointerWithinASchemaWhoseIdHasAnEmptyFragment() {
        val schema = $$"""
            properties:
              field:
                '$ref': 'other.json#/definitions/target'
                .
              .
            definitions:
              other:
                '$id': 'other.json#'
                definitions:
                  target:
                    title: target
        """.trimIndent()
        assertEquals("target" to "other.json", resolveField(schema))
    }

    @Test
    fun resolvesARefWithDotSegments() {
        val schema = $$"""
            '$id': 'http://example.com/schemas/root.json'
            properties:
              field:
                '$ref': '../shared/defs.json#/definitions/target'
                .
              .
            definitions:
              shared:
                '$id': 'http://example.com/shared/defs.json'
                definitions:
                  target:
                    title: target
        """.trimIndent()
        assertEquals("target" to "http://example.com/shared/defs.json", resolveField(schema))
    }

    @Test
    fun resolvesANetworkPathRef() {
        // the ref names a host of its own, keeping only the base's scheme
        val schema = $$"""
            '$id': 'http://example.com/root.json'
            properties:
              field:
                '$ref': '//other.example/target.json'
                .
              .
            definitions:
              target:
                '$id': 'http://other.example/target.json'
                title: target
        """.trimIndent()
        assertEquals("target", resolveField(schema).first)
    }

    @Test
    fun resolvesAUrnRefToAUrnIdReadUnderAnotherBase() {
        // a URN takes nothing from the base it is read under, so the ref and the `$id` name the same schema
        val schema = $$"""
            '$id': 'http://example.com/root.json'
            properties:
              field:
                '$ref': 'urn:example:target'
                .
              .
            definitions:
              nested:
                '$id': 'http://example.com/nested/nested.json'
                definitions:
                  target:
                    '$id': 'urn:example:target'
                    title: target
        """.trimIndent()
        assertEquals("target", resolveField(schema).first)
    }

    @Test
    fun refsToOnePlaceLeadToTheSchemaReadThere() {
        val indexedDocuments = IndexedSchemaDocuments(SchemaDocument(value(
            $$"""
                properties: { p: { '$ref': '#/definitions/a' }, q: { '$ref': '#/definitions/a' } }
                definitions: { a: { type: string } }
            """.trimIndent()
        )))
        val root = assertIs<JsonObjectSchema>(indexedDocuments.rootSchema)
        fun refTargetOf(property: String): JsonSchema? {
            val holder = indexedDocuments.schemaAt(indexedDocuments.rootPlace.below(listOf("properties", property)))
            return assertIs<JsonObjectSchema>(holder).ref?.target
        }

        val a = root.keyword<Defs>()?.byName?.get("a")
        assertIs<JsonObjectSchema>(a)
        assertSame(a, refTargetOf("p"))
        assertSame(a, refTargetOf("q"))
    }

    @Test
    fun givesTheSchemaReadAtAPointerIntoTheRoot() {
        val indexedDocuments = IndexedSchemaDocuments(SchemaDocument(value(
            """
                definitions: { a: { title: a } }
                const: { b: { title: b } }
            """.trimIndent()
        )))
        fun schemaInRootAt(vararg tokens: String) =
            indexedDocuments.schemaInRootAt(TreePointer(JsonPointer.fromTokens(tokens.toList())))

        assertSame(indexedDocuments.rootSchema, schemaInRootAt())
        val root = assertIs<JsonObjectSchema>(indexedDocuments.rootSchema)
        assertSame(root.keyword<Defs>()?.byName?.get("a"), schemaInRootAt("definitions", "a"))
        assertEquals("b" to "", titleAndBaseUri(assertNotNull(schemaInRootAt("const", "b"))))
        assertNull(schemaInRootAt("definitions", "c"))
    }

    @Test
    fun aSchemaKnowsItsValueAndTheBaseUriItsIdGivesIt() {
        // `b` has no `$id`, so its base URI is that of `a`, its parent schema
        val root = value(
            $$"""
                '$id': 'https://example.org/root/'
                definitions:
                  a:
                    '$id': 'child'
                    properties:
                      b: { type: string }
            """.trimIndent()
        )
        val indexedDocuments = IndexedSchemaDocuments(SchemaDocument(root))
        val aPlace = indexedDocuments.rootPlace.below(listOf("definitions", "a"))
        val a = indexedDocuments.schemaAt(aPlace)
        val b = indexedDocuments.schemaAt(aPlace.below(listOf("properties", "b")))

        val aValue = (root.propertyLookup.getValue("definitions") as KsonObject).propertyLookup.getValue("a")
        assertSame(aValue, a.source)
        assertEquals("https://example.org/root/", indexedDocuments.rootSchema.baseUri.toString())
        assertEquals("https://example.org/root/child", a.baseUri.toString())
        assertEquals("https://example.org/root/child", b.baseUri.toString())
    }

    @Test
    fun anIdBesideARefGivesNoBaseUriAndTheRefResolvesWithoutIt() {
        // were `a`'s `$id` applied, `b.json` would name http://example.org/root/elsewhere/b.json, which is no schema
        val indexedDocuments = IndexedSchemaDocuments(SchemaDocument(value(
            $$"""
                '$id': 'http://example.org/root/'
                definitions:
                  a: { '$id': 'elsewhere/', '$ref': 'b.json' }
                  b: { '$id': 'b.json' }
            """.trimIndent()
        )))
        val definitions = indexedDocuments.rootPlace.below(listOf("definitions"))
        val a = assertIs<JsonObjectSchema>(indexedDocuments.schemaAt(definitions.below(listOf("a"))))

        assertEquals("http://example.org/root/", a.baseUri.toString())
        assertSame(indexedDocuments.schemaAt(definitions.below(listOf("b"))), a.ref?.target)
    }

    @Test
    fun anIdUnderTheKeywordsBesideARefSetsNoBaseUri() {
        val indexedDocuments = IndexedSchemaDocuments(SchemaDocument(
            value(
                $$"""
                    '$ref': '#/nope'
                    properties:
                      a:
                        '$id': 'http://example.com/x/'
                        properties:
                          b: {}
                """.trimIndent()
            ),
            UriReference.parse("http://example.com/root.json")
        ))
        val besideRef = indexedDocuments.rootSchema.keywordsBesideRef
        val a = besideRef.filterIsInstance<Properties>().single().forProperty("a").single()
        val b = a.keywords.filterIsInstance<Properties>().single().forProperty("b").single()

        assertEquals("http://example.com/root.json", a.baseUri.toString())
        assertEquals("http://example.com/root.json", b.baseUri.toString())
    }

    @Test
    fun anIdOfATargetOfARefUnderTheKeywordsBesideARefSetsNoBaseUri() {
        // the root's `$ref` leaves `a` out of the index's schemas, so its `$ref` registers nothing and `t` stays data
        val indexedDocuments = IndexedSchemaDocuments(SchemaDocument(
            value(
                $$"""
                    '$ref': '#/nope'
                    properties: { a: { '$ref': '#/stash/t' } }
                    stash: { t: { '$id': 'http://example.com/x/', properties: { p: {} } } }
                """.trimIndent()
            ),
            UriReference.parse("http://example.com/root.json")
        ))
        val besideRef = indexedDocuments.rootSchema.keywordsBesideRef
        val a = assertIs<JsonObjectSchema>(besideRef.filterIsInstance<Properties>().single().forProperty("a").single())
        val t = assertNotNull(a.ref?.target)
        val p = t.keywords.filterIsInstance<Properties>().single().forProperty("p").single()

        assertEquals("http://example.com/root.json", t.baseUri.toString())
        assertEquals("http://example.com/root.json", p.baseUri.toString())
    }

    @Test
    fun anIdOfATargetOfARefInAnIndexedSchemaSetsABaseUri() {
        // the root has no `$ref`, so `a` is among the index's schemas and its `$ref` makes `t` one too
        val indexedDocuments = IndexedSchemaDocuments(SchemaDocument(
            value(
                $$"""
                    properties: { a: { '$ref': '#/stash/t' } }
                    stash: { t: { '$id': 'http://example.com/x/', properties: { p: {} } } }
                """.trimIndent()
            ),
            UriReference.parse("http://example.com/root.json")
        ))
        val keywords = indexedDocuments.rootSchema.keywords
        val a = assertIs<JsonObjectSchema>(keywords.filterIsInstance<Properties>().single().forProperty("a").single())
        val t = assertNotNull(a.ref?.target)
        val p = t.keywords.filterIsInstance<Properties>().single().forProperty("p").single()

        assertEquals("http://example.com/x/", t.baseUri.toString())
        assertEquals("http://example.com/x/", p.baseUri.toString())
    }

    @Test
    fun aRefInsideASchemaWithAnIdResolvesAgainstThatId() {
        // `target.json` resolves against `a`'s `$id`, so it names the `target` inside `a`, not the one beside `a`
        val indexedDocuments = IndexedSchemaDocuments(SchemaDocument(value(
            $$"""
                '$id': 'http://example.org/root/'
                definitions:
                  a:
                    '$id': 'a/'
                    properties:
                      p: { '$ref': 'target.json' }
                      .
                    definitions:
                      target: { '$id': 'target.json' }
                      .
                    .
                  target: { '$id': 'target.json' }
            """.trimIndent()
        )))
        val aPlace = indexedDocuments.rootPlace.below(listOf("definitions", "a"))
        val p = assertIs<JsonObjectSchema>(indexedDocuments.schemaAt(aPlace.below(listOf("properties", "p"))))

        assertEquals("http://example.org/root/a/", p.baseUri.toString())
        assertSame(indexedDocuments.schemaAt(aPlace.below(listOf("definitions", "target"))), p.ref?.target)
    }
}
