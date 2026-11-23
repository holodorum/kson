package org.kson.schema

import org.kson.KsonCore
import org.kson.uri.UriReference
import org.kson.value.KsonList
import org.kson.value.KsonObject
import org.kson.value.KsonValue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertSame

class SubschemaTest {
    private fun kson(source: String): KsonValue =
        assertNotNull(KsonCore.parseToAst(source).ksonValue, "should parse: $source")

    /** The subschema of this schema that applies to [applies], with its `$ref`s followed */
    private fun SchemaNode.subschema(applies: Applies): SchemaNode =
        subschemas.single { it.applies == applies }.resolved

    @Test
    fun subschemasAreEnteredAndTheirRefsFollowed() {
        val root = kson(
            $$"""
                '$id': 'https://example.org/root/'
                properties:
                  near:
                    '$ref': 'far/'
                    .
                  .
                definitions:
                  far:
                    '$id': 'far/'
                    title: Far
            """.trimIndent()
        ) as KsonObject
        val far = (root.propertyLookup.getValue("definitions") as KsonObject).propertyLookup.getValue("far")

        val subschemas = IndexedSchemaDocuments(SchemaDocument(root)).resolvedRootSchema.subschemas

        assertEquals(listOf(Applies.NotApplied, Applies.Property("near")), subschemas.map { it.applies })
        for (subschema in subschemas) {
            assertSame(far, subschema.resolved.value, subschema.keyword)
            assertEquals("https://example.org/root/", subschema.resolved.baseUri.toString(), subschema.keyword)
        }
    }

    @Test
    fun subschemasOfAChoiceNameWhatMakesIt() {
        val root = kson(
            """
                {
                  "oneOf": [{ "type": "string" }, { "type": "number" }],
                  "if": { "type": "string" },
                  "then": { "minLength": 1 },
                  "else": { "minimum": 0 }
                }
            """.trimIndent()
        ) as KsonObject
        val oneOf = (root.propertyLookup.getValue("oneOf") as KsonList).elements

        val subschemas = IndexedSchemaDocuments(SchemaDocument(root)).resolvedRootSchema.subschemas

        assertEquals(
            listOf(Applies.Alternative(0), Applies.Alternative(1), Applies.Condition, Applies.Then, Applies.Else),
            subschemas.map { it.applies }
        )
        val (alternatives, conditional) = subschemas.partition { it.applies is Applies.Alternative }
        val amongAlternatives = assertIs<SchemaChoice.Among>(alternatives.first().choice)
        assertEquals(oneOf.size, amongAlternatives.alternatives.size)
        oneOf.zip(amongAlternatives.alternatives).forEach { (element, alternative) ->
            assertSame(element, alternative.value)
        }
        alternatives.forEach { assertSame(amongAlternatives, it.choice) }
        val byCondition = assertIs<SchemaChoice.By>(conditional.first().choice)
        assertSame(root.propertyLookup.getValue("if"), byCondition.condition.value)
        conditional.forEach { assertSame(byCondition, it.choice) }
    }

    @Test
    fun subschemasOfNotContainsAndPropertyNamesNameWhereEachApply() {
        val root = kson(
            """
                {
                  "contains": { "type": "number" },
                  "not": { "type": "string" },
                  "propertyNames": { "maxLength": 3 }
                }
            """.trimIndent()
        )

        val subschemas = IndexedSchemaDocuments(SchemaDocument(root)).resolvedRootSchema.subschemas

        assertEquals(
            listOf("contains" to Applies.SomeItem, "not" to Applies.Negated, "propertyNames" to Applies.PropertyNames),
            subschemas.map { it.keyword to it.applies }
        )
    }

    @Test
    fun aSubschemaPointsToItsValueInItsDocument() {
        val document = SchemaDocument(kson("""{ "properties": { "name": { "type": "string" } } }"""))

        val name = IndexedSchemaDocuments(document).resolvedRootSchema.subschema(Applies.Property("name"))

        assertEquals("/properties/name", name.pointer.pointerString)
        assertSame(document, name.document)
    }

    @Test
    fun aNestedSubschemaPointsThroughEveryKeywordOnTheWay() {
        val root = kson(
            """
                {
                  "properties": {
                    "list": {
                      "items": {
                        "oneOf": [
                          { "type": "string" },
                          { "if": { "required": ["kind"] }, "then": { "minProperties": 2 } }
                        ]
                      }
                    }
                  }
                }
            """.trimIndent()
        )
        val items = IndexedSchemaDocuments(SchemaDocument(root)).resolvedRootSchema
            .subschema(Applies.Property("list"))
            .subschema(Applies.ItemsFrom(0))

        val second = items.subschema(Applies.Alternative(1))

        assertEquals("/properties/list/items/oneOf/1/then", second.subschema(Applies.Then).pointer.pointerString)
        val amongAlternatives = assertIs<SchemaChoice.Among>(items.subschemas.first().choice)
        assertEquals(
            listOf("/properties/list/items/oneOf/0", "/properties/list/items/oneOf/1"),
            amongAlternatives.alternatives.map { it.pointer.pointerString }
        )
        val byCondition = assertIs<SchemaChoice.By>(second.subschemas.first().choice)
        assertEquals("/properties/list/items/oneOf/1/if", byCondition.condition.pointer.pointerString)
    }

    @Test
    fun aRefTargetPointsToTheValueTheRefNames() {
        val document = SchemaDocument(
            kson(
                $$"""
                    {
                      "$ref": "#/definitions/top",
                      "definitions": {
                        "top": { "properties": { "near": { "$ref": "#/definitions/far" } } },
                        "far": { "type": "string" }
                      }
                    }
                """.trimIndent()
            )
        )

        val top = IndexedSchemaDocuments(document).resolvedRootSchema
        val far = top.subschema(Applies.Property("near"))

        assertEquals("/definitions/top", top.pointer.pointerString)
        assertEquals("/definitions/far", far.pointer.pointerString)
        assertSame(document, far.document)
    }

    @Test
    fun aRefTargetInAnotherSuppliedDocumentPointsIntoThatDocument() {
        val root = SchemaDocument(
            kson(
                $$"""
                    {
                      "properties": {
                        "whole": { "$ref": "other.json" },
                        "part": { "$ref": "other.json#/definitions/part" }
                      }
                    }
                """.trimIndent()
            ),
            UriReference.parse("https://example.org/schemas/root.json")
        )
        val other = SchemaDocument(
            kson("""{ "definitions": { "part": { "properties": { "inner": { "type": "string" } } } } }"""),
            UriReference.parse("https://example.org/schemas/other.json")
        )

        val schema = IndexedSchemaDocuments(root, listOf(other)).resolvedRootSchema
        val whole = schema.subschema(Applies.Property("whole"))
        val inner = schema.subschema(Applies.Property("part")).subschema(Applies.Property("inner"))

        assertSame(other, whole.document)
        assertEquals("", whole.pointer.pointerString)
        assertSame(other, inner.document)
        assertEquals("/definitions/part/properties/inner", inner.pointer.pointerString)
    }

    @Test
    fun aRefTargetUnderAnIdPointsFromTheRootOfItsDocument() {
        val root = kson(
            $$"""
                {
                  "$id": "https://example.org/root/",
                  "properties": {
                    "byId": { "$ref": "far/" },
                    "insideId": { "$ref": "far/#/properties/inner" }
                  },
                  "definitions": {
                    "far": { "$id": "far/", "properties": { "inner": { "type": "string" } } }
                  }
                }
            """.trimIndent()
        )

        val schema = IndexedSchemaDocuments(SchemaDocument(root)).resolvedRootSchema

        assertEquals("/definitions/far", schema.subschema(Applies.Property("byId")).pointer.pointerString)
        assertEquals(
            "/definitions/far/properties/inner",
            schema.subschema(Applies.Property("insideId")).pointer.pointerString
        )
    }

    @Test
    fun aRefTargetOutsideEveryKeywordPointsToTheValueTheRefNames() {
        val root = kson(
            $$"""
                {
                  "properties": { "p": { "$ref": "#/x-library/item" } },
                  "x-library": { "item": { "properties": { "q": { "type": "string" } } } }
                }
            """.trimIndent()
        )

        val item = IndexedSchemaDocuments(SchemaDocument(root)).resolvedRootSchema.subschema(Applies.Property("p"))

        assertEquals("/x-library/item", item.pointer.pointerString)
        assertEquals("/x-library/item/properties/q", item.subschema(Applies.Property("q")).pointer.pointerString)
    }

    @Test
    fun aRefTargetOutsideEveryKeywordInsideASubschemaPointsToTheValueTheRefNames() {
        val root = kson(
            $$"""
                {
                  "properties": {
                    "p": { "$ref": "#/properties/q/x-library/item" },
                    "q": { "x-library": { "item": { "type": "string" } } }
                  }
                }
            """.trimIndent()
        )

        val item = IndexedSchemaDocuments(SchemaDocument(root)).resolvedRootSchema.subschema(Applies.Property("p"))

        assertEquals("/properties/q/x-library/item", item.pointer.pointerString)
    }

    @Test
    fun aDraft2020_12RefBesideOtherKeywordsPointsIntoDefs() {
        val root = kson(
            $$"""
                {
                  "$schema": "https://json-schema.org/draft/2020-12/schema",
                  "$ref": "#/$defs/base",
                  "properties": { "own": { "type": "string" } },
                  "$defs": { "base": { "properties": { "inherited": { "type": "number" } } } }
                }
            """.trimIndent()
        )

        val schema = IndexedSchemaDocuments(SchemaDocument(root)).resolvedRootSchema
        val base = schema.subschema(Applies.InPlace)

        assertEquals("", schema.pointer.pointerString)
        assertEquals($$"/$defs/base", base.pointer.pointerString)
        assertEquals(
            $$"/$defs/base/properties/inherited",
            base.subschema(Applies.Property("inherited")).pointer.pointerString
        )
        assertEquals("/properties/own", schema.subschema(Applies.Property("own")).pointer.pointerString)
    }

    @Test
    fun aSubschemaIsDeclaredWhereItIsWrittenBeforeItsRefsAreFollowed() {
        val root = kson(
            $$"""
                {
                  "properties": { "near": { "$ref": "#/definitions/middle" } },
                  "definitions": {
                    "middle": { "$ref": "#/definitions/far" },
                    "far": { "type": "string" }
                  }
                }
            """.trimIndent()
        )

        val near = IndexedSchemaDocuments(SchemaDocument(root)).resolvedRootSchema.subschemas
            .single { it.applies == Applies.Property("near") }

        assertEquals("/properties/near", near.declared.pointer.pointerString)
        assertEquals("/definitions/far", near.resolved.pointer.pointerString)
    }

    @Test
    fun theSchemaARefNamesBesideOtherKeywordsIsDeclaredAsItself() {
        val root = kson(
            $$"""
                {
                  "$schema": "https://json-schema.org/draft/2020-12/schema",
                  "$ref": "#/$defs/base",
                  "$defs": { "base": { "type": "object" } }
                }
            """.trimIndent()
        )

        val target = IndexedSchemaDocuments(SchemaDocument(root)).resolvedRootSchema.subschemas.single { it.keyword == $$"$ref" }

        assertEquals($$"/$defs/base", target.declared.pointer.pointerString)
        assertSame(target.declared, target.resolved)
    }

    @Test
    fun pointersEscapeSlashesAndTildesInNames() {
        val root = kson(
            $$"""
                {
                  "properties": {
                    "a/b~c": { "type": "string" },
                    "viaRef": { "$ref": "#/definitions/x~1y~0z" }
                  },
                  "definitions": { "x/y~z": { "type": "number" } }
                }
            """.trimIndent()
        )

        val schema = IndexedSchemaDocuments(SchemaDocument(root)).resolvedRootSchema
        val named = schema.subschema(Applies.Property("a/b~c"))

        assertEquals("/properties/a~1b~0c", named.pointer.pointerString)
        assertEquals(listOf("properties", "a/b~c"), named.pointer.tokens)
        assertEquals("/definitions/x~1y~0z", schema.subschema(Applies.Property("viaRef")).pointer.pointerString)
    }

    @Test
    fun aDescendedNodePointsToTheValueAtItsTokens() {
        val root = kson("""{ "definitions": { "a/b": { "items": [{ "type": "string" }] } } }""")
        val schema = IndexedSchemaDocuments(SchemaDocument(root)).rootSchema

        val item = schema.descend(listOf("definitions", "a/b", "items", "0"))

        assertEquals("/definitions/a~1b/items/0", item.pointer.pointerString)
        assertEquals(kson("""{ "type": "string" }"""), item.value)
    }

    @Test
    fun nodesDifferingOnlyInPlaceAreEqual() {
        val root = kson("""{ "allOf": [{ "if": { "type": "string" } }, { "if": { "type": "string" } }] }""")

        val conditions = IndexedSchemaDocuments(SchemaDocument(root)).resolvedRootSchema.subschemas.map { member ->
            assertIs<SchemaChoice.By>(member.resolved.subschemas.single().choice).condition
        }

        assertEquals(conditions.first(), conditions.last())
        assertEquals(conditions.first().hashCode(), conditions.last().hashCode())
        assertEquals(listOf("/allOf/0/if", "/allOf/1/if"), conditions.map { it.pointer.pointerString })
    }
}
