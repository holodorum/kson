package org.kson

import org.kson.tooling.KsonTooling
import kotlin.test.*

/**
 * Tests for [org.kson.tooling.KsonTooling] hover information functionality
 */
class SchemaInfoLocationTest {

    /**
     * Helper to get completions at the <caret> position in the document
     */
    private fun getInfoAtCaret(schema: String, documentWithCaret: String): String? {
        val caretMarker = "<caret>"
        val caretIndex = documentWithCaret.indexOf(caretMarker)
        require(caretIndex >= 0) { "Document must contain $caretMarker marker" }

        // Calculate line and column
        val beforeCaret = documentWithCaret.take(caretIndex)
        val line = beforeCaret.count { it == '\n' }
        val column = caretIndex - (beforeCaret.lastIndexOf('\n') + 1)

        // Remove caret marker from document
        val document = documentWithCaret.replace(caretMarker, "")

        return KsonTooling.getSchemaInfoAtLocation(KsonTooling.parse(document), KsonTooling.parse(schema), line, column)
    }

    private fun separated(vararg blocks: String): String = blocks.joinToString("\n\n---\n\n")

    @Test
    fun testGetSchemaInfoAtLocation_simpleStringProperty() {
        val schema = """
            {
              "type": "object",
              "properties": {
                "name": {
                  "type": "string",
                  "description": "The person's name"
                },
                "age": {
                  "type": "number",
                  "description": "The person's age"
                }
              }
            }
        """.trimIndent()

        val hoverInfo = getInfoAtCaret(schema, """
            name: <caret>John
            age: 30
        """.trimIndent())

        assertNotNull(hoverInfo)
        assertTrue(hoverInfo.contains("The person's name"))
        assertTrue(hoverInfo.contains("*Type:* `string`"))
    }

    @Test
    fun testGetSchemaInfoAtLocation_numberProperty() {
        val schema = """
            {
              "type": "object",
              "properties": {
                "name": {
                  "type": "string"
                },
                "age": {
                  "type": "number",
                  "description": "The person's age",
                  "minimum": 0,
                  "maximum": 120
                }
              }
            }
        """.trimIndent()

        val hoverInfo = getInfoAtCaret(schema, """
            name: John
            age: <caret>30
        """.trimIndent())

        assertNotNull(hoverInfo)
        assertTrue(hoverInfo.contains("The person's age"))
        assertTrue(hoverInfo.contains("*Type:* `number`"))
        assertTrue(hoverInfo.contains("*Minimum:* 0"))
        assertTrue(hoverInfo.contains("*Maximum:* 120"))
    }

    @Test
    fun testGetSchemaInfoAtLocation_withTitle() {
        val schema = """
            {
              "type": "object",
              "properties": {
                "username": {
                  "type": "string",
                  "title": "Username",
                  "description": "The user's unique identifier"
                }
              }
            }
        """.trimIndent()

        val hoverInfo = getInfoAtCaret(schema, """
            username: <caret>johndoe
        """.trimIndent())

        assertNotNull(hoverInfo)
        assertTrue(hoverInfo.contains("**Username**"))
        assertTrue(hoverInfo.contains("The user's unique identifier"))
    }

    @Test
    fun testGetSchemaInfoAtLocation_withEnum() {
        val schema = """
            {
              "type": "object",
              "properties": {
                "status": {
                  "type": "string",
                  "enum": ["active", "inactive", "pending"]
                }
              }
            }
        """.trimIndent()

        val hoverInfo = getInfoAtCaret(schema, """
            status: <caret>active
        """.trimIndent())

        assertNotNull(hoverInfo)
        assertTrue(hoverInfo.contains("*Allowed values:*"))
        assertTrue(hoverInfo.contains("`active`"))
        assertTrue(hoverInfo.contains("`inactive`"))
        assertTrue(hoverInfo.contains("`pending`"))
    }

    @Test
    fun testGetSchemaInfoAtLocation_withPattern() {
        val schema = """
            {
              "type": "object",
              "properties": {
                "email": {
                  "type": "string",
                  "pattern": "^[a-zA-Z0-9._%+-]+@[a-zA-Z0-9.-]+\\.[a-zA-Z]{2,}$"
                }
              }
            }
        """.trimIndent()

        val hoverInfo = getInfoAtCaret(schema, """
            email: '<caret>user@example.com'
        """.trimIndent())

        assertNotNull(hoverInfo, "Expected hover info but got null")
        assertTrue(hoverInfo.contains("*Pattern:*"))
    }

    @Test
    fun testGetSchemaInfoAtLocation_nestedObject() {
        val schema = """
            {
              "type": "object",
              "properties": {
                "person": {
                  "type": "object",
                  "properties": {
                    "name": {
                      "type": "string",
                      "description": "Person's name"
                    },
                    "age": {
                      "type": "number",
                      "description": "Person's age"
                    }
                  }
                }
              }
            }
        """.trimIndent()

        val hoverInfo = getInfoAtCaret(schema, """
            person:
              name: <caret>Alice
              age: 25
        """.trimIndent())

        assertNotNull(hoverInfo)
        assertTrue(hoverInfo.contains("Person's name"))
        assertTrue(hoverInfo.contains("*Type:* `string`"))
    }

    @Test
    fun testGetSchemaInfoAtLocation_arrayItems() {
        val schema = """
            {
              "type": "object",
              "properties": {
                "tags": {
                  "type": "array",
                  "items": {
                    "type": "string",
                    "description": "A tag value",
                    "minLength": 2,
                    "maxLength": 50
                  }
                }
              }
            }
        """.trimIndent()

        val hoverInfo = getInfoAtCaret(schema, """
            tags:
              - <caret>kotlin
              - multiplatform
              - json
        """.trimIndent())

        assertNotNull(hoverInfo)
        assertTrue(hoverInfo.contains("A tag value"))
        assertTrue(hoverInfo.contains("*Type:* `string`"))
        assertTrue(hoverInfo.contains("*Min length:* 2"))
        assertTrue(hoverInfo.contains("*Max length:* 50"))
    }

    @Test
    fun testGetSchemaInfoAtLocation_withDefault() {
        val schema = """
            {
              "type": "object",
              "properties": {
                "timeout": {
                  "type": "number",
                  "description": "Request timeout in milliseconds",
                  "default": 3000
                }
              }
            }
        """.trimIndent()

        val hoverInfo = getInfoAtCaret(schema, """
            timeout: <caret>5000
        """.trimIndent())

        assertNotNull(hoverInfo)
        assertTrue(hoverInfo.contains("Request timeout in milliseconds"))
        assertTrue(hoverInfo.contains("*Default:* `3000`"))
    }

    @Test
    fun testGetSchemaInfoAtLocation_stringLengthConstraints() {
        val schema = """
            {
              "type": "object",
              "properties": {
                "password": {
                  "type": "string",
                  "minLength": 8,
                  "maxLength": 32
                }
              }
            }
        """.trimIndent()

        val hoverInfo = getInfoAtCaret(schema, """
            password: <caret>secret123
        """.trimIndent())

        assertNotNull(hoverInfo)
        assertTrue(hoverInfo.contains("*Min length:* 8"))
        assertTrue(hoverInfo.contains("*Max length:* 32"))
    }

    @Test
    fun testGetSchemaInfoAtLocation_arrayConstraints() {
        val schema = """
            {
              "type": "object",
              "properties": {
                "items": {
                  "type": "array",
                  "minItems": 1,
                  "maxItems": 10,
                  "items": {
                    "type": "string"
                  }
                }
              }
            }
        """.trimIndent()

        val hoverInfo = getInfoAtCaret(schema, """
            items:
              - <caret>first
              - second
        """.trimIndent())

        assertNotNull(hoverInfo)
        assertTrue(hoverInfo.contains("*Type:* `string`"))
    }

    @Test
    fun testGetSchemaInfoAtLocation_noSchemaForProperty() {
        val schema = """
            {
              "type": "object",
              "properties": {}
            }
        """.trimIndent()

        val hoverInfo = getInfoAtCaret(schema, """
            undefinedProp: <caret>value
        """.trimIndent())

        // Should return empty string when no schema matches
        assertEquals("", hoverInfo)
    }

    @Test
    fun testGetSchemaInfoAtLocation_additionalProperties() {
        val schema = """
            {
              "type": "object",
              "additionalProperties": {
                "type": "string",
                "description": "Any additional string field"
              }
            }
        """.trimIndent()

        val hoverInfo = getInfoAtCaret(schema, """
            customField: <caret>customValue
        """.trimIndent())

        assertNotNull(hoverInfo)
        assertTrue(hoverInfo.contains("Any additional string field"))
        assertTrue(hoverInfo.contains("*Type:* `string`"))
    }

    @Test
    fun testGetSchemaInfoAtLocation_unionType() {
        val schema = """
            {
              "type": "object",
              "properties": {
                "value": {
                  "type": ["string", "number"],
                  "description": "Can be either string or number"
                }
              }
            }
        """.trimIndent()

        val hoverInfo = getInfoAtCaret(schema, """
            value: <caret>123
        """.trimIndent())

        assertNotNull(hoverInfo)
        assertTrue(hoverInfo.contains("Can be either string or number"))
        assertTrue(hoverInfo.contains("*Type:* `string | number`"))
    }

    @Test
    fun testGetSchemaInfoAtLocation_deeplyNestedArray() {
        val schema = """
            {
              "type": "object",
              "properties": {
                "matrix": {
                  "type": "array",
                  "items": {
                    "type": "array",
                    "items": {
                      "type": "number",
                      "description": "Matrix cell value"
                    }
                  }
                }
              }
            }
        """.trimIndent()

        val hoverInfo = getInfoAtCaret(schema, """
            matrix:
              -
                - <caret>1
                - 2
              -
                - 3
                - 4
        """.trimIndent())

        assertNotNull(hoverInfo)
        assertTrue(hoverInfo.contains("Matrix cell value"))
        assertTrue(hoverInfo.contains("*Type:* `number`"))
    }

    @Test
    fun testGetSchemaInfoAtLocation_insideAnUnclosedObject() {
        val schema = """
            {
              "type": "object",
              "properties": {
                "shape": {
                  "type": "object",
                  "properties": {
                    "kind": {"type": "string", "description": "The kind of shape"}
                  }
                }
              }
            }
        """.trimIndent()

        val hoverInfo = getInfoAtCaret(schema, """{"shape": {"ki<caret>nd": "circle",""")

        assertEquals("The kind of shape\n\n*Type:* `string`\n\n", hoverInfo)
    }

    @Test
    fun testGetSchemaInfoAtLocation_invalidDocument() {
        val schema = """
            {
              "type": "object",
              "properties": {
                "invalid": {"type": "string", "description": "A key being typed"}
              }
            }
        """.trimIndent()

        // Error-tolerant parsing + AST-based navigation means we can still
        // navigate broken documents, into an unclosed object too.  The cursor
        // is on `invalid`, which that root object reads as a key, as
        // `{invalid kson}` does.
        val hoverInfo = getInfoAtCaret(schema, """
            {inva<caret>lid kson
        """.trimIndent())

        assertEquals("A key being typed\n\n*Type:* `string`\n\n", hoverInfo)
    }

    @Test
    fun testGetSchemaInfoAtLocation_patternProperties() {
        val schema = """
            {
              "type": "object",
              "patternProperties": {
                "^field_": {
                  "type": "string",
                  "description": "A field matching the pattern"
                }
              }
            }
        """.trimIndent()

        val hoverInfo = getInfoAtCaret(schema, """
            field_1: <caret>value1
            field_2: value2
        """.trimIndent())

        assertNotNull(hoverInfo)
        assertTrue(hoverInfo.contains("A field matching the pattern"))
        assertTrue(hoverInfo.contains("*Type:* `string`"))
    }

    @Test
    fun testGetSchemaInfoAtLocation_refDefinition() {
        // Simplified test for $ref resolution
        val schema = """
            {
              "type": "object",
              "properties": {
                "items": {
                  "type": "array",
                  "items": {
                    "${'$'}ref": "#/${'$'}defs/Item"
                  }
                }
              },
              "${'$'}defs": {
                "Item": {
                  "type": "object",
                  "properties": {
                    "name": {
                      "type": "string",
                      "description": "Item name from ref"
                    }
                  }
                }
              }
            }
        """.trimIndent()

        // This should resolve the $ref to #/$defs/Item and show the name field schema
        val hoverInfo = getInfoAtCaret(schema, """
            items:
              - name: <caret>foo
        """.trimIndent())

        assertNotNull(hoverInfo, "Expected hover info for name field. Got null")
        assertTrue(hoverInfo.contains("Item name from ref"), "Expected description from resolved ref. Got: $hoverInfo")
        assertTrue(hoverInfo.contains("*Type:* `string`"), "Expected type from resolved ref. Got: $hoverInfo")
    }

    @Test
    fun testGetSchemaInfoAtLocation_belowARefThatNeverResolves() {
        // The keywords beside a `$ref` that loops are still read, so `x` shows its own description, not the
        // looping schema's
        val schema = $$"""
            {
              "type": "object",
              "properties": { "p": { "$ref": "#/$defs/loop" } },
              "$defs": {
                "loop": {
                  "$ref": "#/$defs/loop",
                  "description": "The looping schema",
                  "properties": { "x": { "description": "The x property" } }
                }
              }
            }
        """.trimIndent()

        assertEquals("The x property\n\n", getInfoAtCaret(schema, "p:\n  <caret>x: 1"))
    }

    @Test
    fun testGetSchemaInfoAtLocation_anyOf_combinedInfo() {
        // When multiple anyOf branches are valid, their info should be combined
        val schema = """
            {
              "type": "object",
              "properties": {
                "value": {
                  "anyOf": [
                    {
                      "type": "string",
                      "description": "String value representation",
                      "minLength": 1
                    },
                    {
                      "type": "string",
                      "description": "String value with pattern",
                      "pattern": "^[A-Z]+"
                    }
                  ],
                  "description": "Object description",
                }
              }
            }
        """.trimIndent()

        // Both anyOf branches accept strings, so both should be valid
        assertEquals(
            separated(
                "Object description\n\n",
                "**Option 1**\n\nString value representation\n\n*Type:* `string`\n\n*Min length:* 1\n\n",
                "**Option 2**\n\nString value with pattern\n\n*Type:* `string`\n\n*Pattern:* `^[A-Z]+`\n\n"
            ),
            getInfoAtCaret(schema, "value: <caret>TEST")
        )
    }

    @Test
    fun testGetSchemaInfoAtLocation_openBranchesHeadedByTheirTitles() {
        assertEquals(
            separated("**Circle**\n\ncircle kind\n\n", "**Square**\n\nsquare kind\n\n", "**Tri**\n\ntri kind\n\n"),
            getInfoAtCaret(ShapeSchemas.union, "shape: { kind: <caret> }")
        )
    }

    @Test
    fun testGetSchemaInfoAtLocation_untitledOpenBranchHeadedByItsPosition() {
        val schema = """
            {
              type: object
              properties: {
                value: {
                  anyOf: [
                    { type: string, description: 'Some text' }
                    { type: number, description: 'A count' }
                    { type: number, description: 'A small count', maximum: 10 }
                  ]
                }
              }
            }
        """.trimIndent()

        // The number rules out the first branch, yet the others keep their places in the list
        assertEquals(
            separated(
                "**Option 2**\n\nA count\n\n*Type:* `number`\n\n",
                "**Option 3**\n\nA small count\n\n*Type:* `number`\n\n*Maximum:* 10\n\n"
            ),
            getInfoAtCaret(schema, "value: <caret>5")
        )
    }

    @Test
    fun testGetSchemaInfoAtLocation_singleOpenBranchIsNotHeaded() {
        assertEquals("circle kind\n\n", getInfoAtCaret(ShapeSchemas.union, "shape: { kind: <caret>circle }"))
    }

    @Test
    fun testGetSchemaInfoAtLocation_openBranchesAreNotHeadedWhenOnlyOneDescribesTheValue() {
        val schema = """
            {
              type: object
              properties: {
                shape: {
                  oneOf: [
                    { title: Circle, properties: { kind: { const: circle }, radius: { type: number, description: 'Radius in mm' } } }
                    { title: Square, properties: { kind: { const: square }, side: { type: number, description: 'Side in mm' } } }
                  ]
                }
              }
            }
        """.trimIndent()

        assertEquals("Radius in mm\n\n*Type:* `number`\n\n", getInfoAtCaret(schema, "shape: { radius: <caret>3 }"))
    }

    @Test
    fun testGetSchemaInfoAtLocation_openBranchesOwnTitlesAreNotRepeated() {
        assertEquals(
            separated(
                "**Circle**\n\nround\n\n*Type:* `object`\n\n" +
                    "**Declared properties**\n\n- `kind`: circle kind\n- `radius` (`number`): Radius in mm\n\n",
                "**Square**\n\nboxy\n\n*Type:* `object`\n\n" +
                    "**Declared properties**\n\n- `kind`: square kind\n- `side` (`number`): Side in mm\n\n",
                "**Tri**\n\npointy\n\n*Type:* `object`\n\n" +
                    "**Declared properties**\n\n- `kind`: tri kind\n- `base` (`number`): Base in mm\n\n"
            ),
            getInfoAtCaret(ShapeSchemas.union, "sh<caret>ape: {}")
        )
    }

    @Test
    fun testGetSchemaInfoAtLocation_infoOutsideOpenBranchesComesFirst() {
        val schema = """
            {
              type: object
              properties: {
                value: {
                  anyOf: [
                    { type: string, description: 'Some text' }
                    { type: string, description: 'A code', pattern: '^[A-Z]+' }
                  ]
                  allOf: [ { description: 'Whichever branch the value takes' } ]
                }
              }
            }
        """.trimIndent()

        // Navigation meets the allOf after the anyOf, yet its text leads
        assertEquals(
            separated(
                "Whichever branch the value takes\n\n",
                "**Option 1**\n\nSome text\n\n*Type:* `string`\n\n",
                "**Option 2**\n\nA code\n\n*Type:* `string`\n\n*Pattern:* `^[A-Z]+`\n\n"
            ),
            getInfoAtCaret(schema, "value: <caret>ABC")
        )
    }

    @Test
    fun testGetSchemaInfoAtLocation_branchesDescribingTheValueAlikeAreNotHeaded() {
        val schema = $$"""
            {
              type: object
              properties: {
                shape: {
                  oneOf: [
                    { title: Circle, properties: { kind: { const: circle }, name: { '$ref': '#/$defs/name' } } }
                    { title: Square, properties: { kind: { const: square }, name: { '$ref': '#/$defs/name' } } }
                  ]
                }
              }
              '$defs': { name: { type: string, description: 'Display name' } }
            }
        """.trimIndent()

        assertEquals("Display name\n\n*Type:* `string`\n\n", getInfoAtCaret(schema, "shape: { name: <caret>foo }"))
    }

    @Test
    fun testGetSchemaInfoAtLocation_choiceBelowOneNotSplittingTheValueIsHeaded() {
        val schema = """
            {
              type: object
              properties: {
                shape: {
                  oneOf: [
                    {
                      title: Circle
                      properties: {
                        kind: { const: circle }
                        radius: { anyOf: [ { type: number, description: 'In mm' }, { type: number, description: 'In inches' } ] }
                      }
                    }
                    { title: Square, properties: { kind: { const: square }, side: { type: number } } }
                  ]
                }
              }
            }
        """.trimIndent()

        // The units split `radius` whether or not `kind` rules the square out
        val headedByUnit = separated("**Option 1**\n\nIn mm\n\n*Type:* `number`\n\n", "**Option 2**\n\nIn inches\n\n*Type:* `number`\n\n")
        assertEquals(headedByUnit, getInfoAtCaret(schema, "shape: { radius: <caret>3 }"))
        assertEquals(headedByUnit, getInfoAtCaret(schema, "shape: { kind: circle, radius: <caret>3 }"))
    }

    @Test
    fun testGetSchemaInfoAtLocation_textUnderNoHeadingComesBeforeEverySection() {
        val schema = """
            {
              type: object
              properties: {
                value: {
                  anyOf: [
                    { type: string, description: 'Some text' }
                    { type: string, description: 'A code', pattern: '^[A-Z]+' }
                  ]
                }
              }
              if: { properties: { strict: { const: true } }, required: [strict] }
              then: { properties: { value: { description: 'Checked strictly' } } }
            }
        """.trimIndent()

        // The undecided if describes `value` only through its then, so it splits nothing
        assertEquals(
            separated(
                "Checked strictly\n\n",
                "**Option 1**\n\nSome text\n\n*Type:* `string`\n\n",
                "**Option 2**\n\nA code\n\n*Type:* `string`\n\n*Pattern:* `^[A-Z]+`\n\n"
            ),
            getInfoAtCaret(schema, "value: <caret>ABC")
        )
    }

    @Test
    fun testGetSchemaInfoAtLocation_choiceSplittingTheValueWithinABranchIsHeadedByBoth() {
        val schema = """
            {
              type: object
              properties: {
                item: {
                  oneOf: [
                    {
                      title: First
                      properties: { p: { anyOf: [ { type: string, description: 'p as text' }, { description: 'p as anything' } ] } }
                    }
                    { title: Second, properties: { p: { description: 'p in second' } } }
                  ]
                }
              }
            }
        """.trimIndent()

        assertEquals(
            separated(
                "**First › Option 1**\n\np as text\n\n*Type:* `string`\n\n",
                "**First › Option 2**\n\np as anything\n\n",
                "**Second**\n\np in second\n\n"
            ),
            getInfoAtCaret(schema, "item: { p: <caret>x }")
        )
    }

    @Test
    fun testGetSchemaInfoAtLocation_openIfBranchesHeadedByTheirTitles() {
        val schema = """
            {
              type: object
              if: { properties: { mode: { const: advanced } }, required: [mode] }
              then: { title: Advanced, properties: { level: { description: 'Level when advanced' } } }
              else: { title: Basic, properties: { level: { description: 'Level otherwise' } } }
            }
        """.trimIndent()

        assertEquals(
            separated("**Advanced**\n\nLevel when advanced\n\n", "**Basic**\n\nLevel otherwise\n\n"),
            getInfoAtCaret(schema, "level: <caret>3")
        )
        // A `mode` decides it, leaving a single branch
        assertEquals("Level when advanced\n\n", getInfoAtCaret(schema, "mode: advanced\nlevel: <caret>3"))
    }

    @Test
    fun testGetSchemaInfoAtLocation_untitledIfBranchesHeadedThenAndElse() {
        val schema = """
            {
              type: object
              if: { properties: { mode: { const: advanced } }, required: [mode] }
              then: { properties: { level: { description: 'Level when advanced' } } }
              else: { properties: { level: { description: 'Level otherwise' } } }
            }
        """.trimIndent()

        assertEquals(
            separated("**Then**\n\nLevel when advanced\n\n", "**Else**\n\nLevel otherwise\n\n"),
            getInfoAtCaret(schema, "level: <caret>3")
        )
    }

    @Test
    fun testGetSchemaInfoAtLocation_branchTakenThroughDifferentlyTitledSubschemasHeadedByItsPosition() {
        fun schema(secondThenTitle: String) = """
            {
              type: object
              allOf: [
                {
                  if: { properties: { mode: { const: advanced } }, required: [mode] }
                  then: { title: Advanced, properties: { level: { description: 'Level when advanced' } } }
                  else: { title: Basic, properties: { level: { description: 'Level otherwise' } } }
                }
                {
                  if: { properties: { mode: { const: advanced } }, required: [mode] }
                  then: { $secondThenTitle properties: { level: { description: 'Level for experts' } } }
                }
              ]
            }
        """.trimIndent()

        // The two equal `if`s are one choice, whose `then` is taken through two subschemas
        for (secondThenTitle in listOf("title: Expert,", "")) {
            assertEquals(
                separated("**Then**\n\nLevel when advanced\n\n", "Level for experts\n\n", "**Basic**\n\nLevel otherwise\n\n"),
                getInfoAtCaret(schema(secondThenTitle), "level: <caret>3"),
                secondThenTitle
            )
        }
    }

    @Test
    fun testGetSchemaInfoAtLocation_branchesDescribingTheValueAlikeAreHeadedBesideOneThatDiffers() {
        val schema = """
            {
              type: object
              properties: {
                shape: {
                  anyOf: [
                    { title: Circle, properties: { size: { type: number, description: 'Size in mm' } } }
                    { title: Square, properties: { size: { type: number, description: 'Size in mm' } } }
                    { title: Tri, properties: { size: { type: number, description: 'Size in inches' } } }
                  ]
                }
              }
            }
        """.trimIndent()

        assertEquals(
            separated(
                "**Circle**\n\nSize in mm\n\n*Type:* `number`\n\n",
                "**Square**\n\nSize in mm\n\n*Type:* `number`\n\n",
                "**Tri**\n\nSize in inches\n\n*Type:* `number`\n\n"
            ),
            getInfoAtCaret(schema, "shape: { size: <caret>3 }")
        )
    }

    @Test
    fun testGetSchemaInfoAtLocation_draft2020_12BranchHeadedByItsOwnTitleOrElseByTheTitleItsRefNames() {
        val schema = $$"""
            {
              "$schema": "https://json-schema.org/draft/2020-12/schema",
              "properties": {
                "shape": { "oneOf": [{ "$ref": "#/$defs/circle" }, { "$ref": "#/$defs/square", "title": "Box" }] }
              },
              "$defs": {
                "circle": { "title": "Circle", "properties": { "kind": { "const": "circle", "description": "circle kind" } } },
                "square": { "title": "Square", "properties": { "kind": { "const": "square", "description": "square kind" } } }
              }
            }
        """

        assertEquals(
            separated("**Circle**\n\ncircle kind\n\n", "**Box**\n\nsquare kind\n\n"),
            getInfoAtCaret(schema, "shape: { kind: <caret> }")
        )
    }

    @Test
    fun testGetSchemaInfoAtLocation_ifThenShowsMatchingBranch() {
        // Hover should show the specific $ref from the matching if/then branch
        val schema = """
            {
                "${'$'}defs": {
                    "ConfigA": { "type": "object", "title": "Config A", "description": "Settings for A" },
                    "ConfigB": { "type": "object", "title": "Config B", "description": "Settings for B" }
                },
                "type": "object",
                "properties": { "kind": { "type": "string" } },
                "allOf": [
                    { "if": { "properties": { "kind": { "const": "a" } } }, "then": { "properties": { "config": { "${'$'}ref": "#/${'$'}defs/ConfigA" } } } },
                    { "if": { "properties": { "kind": { "const": "b" } } }, "then": { "properties": { "config": { "${'$'}ref": "#/${'$'}defs/ConfigB" } } } }
                ]
            }
        """

        val hoverInfo = getInfoAtCaret(schema, """
            { "kind": "a", "<caret>config": {} }
        """.trimIndent())

        assertNotNull(hoverInfo)
        assertTrue(hoverInfo.contains("Config A"), "Should show matching branch title, got: $hoverInfo")
        assertFalse(hoverInfo.contains("Config B"), "Should NOT show non-matching branch, got: $hoverInfo")
    }

    @Test
    fun testGetSchemaInfoAtLocation_ifThenShowsMatchingBranchInBrokenDocument() {
        val schema = """
            {
                "${'$'}defs": {
                    "ConfigA": { "type": "object", "title": "Config A", "description": "Settings for A" },
                    "ConfigB": { "type": "object", "title": "Config B", "description": "Settings for B" }
                },
                "type": "object",
                "properties": { "kind": { "type": "string" } },
                "allOf": [
                    { "if": { "properties": { "kind": { "const": "a" } } }, "then": { "properties": { "config": { "${'$'}ref": "#/${'$'}defs/ConfigA" } } } },
                    { "if": { "properties": { "kind": { "const": "b" } } }, "then": { "properties": { "config": { "${'$'}ref": "#/${'$'}defs/ConfigB" } } } }
                ]
            }
        """

        // The document has a parse error (missing value after "other":)
        // so ksonValue is null, but narrowing converts the AST error-tolerantly
        // and recovers "kind": "a" for if/then evaluation.
        val hoverInfo = getInfoAtCaret(schema, """
            { "kind": "a", "other": , "<caret>config": {} }
        """.trimIndent())
        assertNotNull(hoverInfo, "Hover should work in broken documents via partial AST")
        assertTrue(hoverInfo.contains("Config A"), "Should show matching branch, got: $hoverInfo")
        assertFalse(hoverInfo.contains("Config B"), "Should NOT show non-matching branch, got: $hoverInfo")
    }

    @Test
    fun testGetSchemaInfoAtLocation_itemAfterListElementInErrorNarrowsByItself() {
        val schema = """
            {
                "type": "object",
                "properties": {
                    "items": {
                        "type": "array",
                        "items": {
                            "anyOf": [
                                { "type": "object", "properties": { "kind": { "const": "a" }, "alpha": { "type": "string", "description": "Alpha setting" } } },
                                { "type": "object", "properties": { "kind": { "const": "b" }, "beta": { "type": "string", "description": "Beta setting" } } }
                            ]
                        }
                    }
                }
            }
        """

        // The element in error keeps its index in the caret's pointer, so the caret's item narrows by
        // its own `kind: b`, not by the `kind: c` item that dropping the broken element would shift there
        val hoverInfo = getInfoAtCaret(schema, """
            {
              "items": [
                { "kind": "a" },
                ,
                { "kind": "b", "<caret>beta": "x" },
                { "kind": "c" }
              ]
            }
        """.trimIndent())

        assertNotNull(hoverInfo)
        assertTrue(hoverInfo.contains("Beta setting"), "Should show beta's description, got: $hoverInfo")
    }

    /** `N`'s `allOf` leads back to `N` through its directory-style `$id`. */
    @Test
    fun testGetSchemaInfoAtLocation_refCycleThroughADirectoryId() {
        val schema = $$"""
            '$id': 'http://x/root/'
            allOf:
              - '$ref': 'sub/'
                .
            properties:
              note:
                description: N
                .
              .
            definitions:
              N:
                '$id': 'sub/'
                allOf:
                  - '$ref': 'http://x/root/sub/'
        """.trimIndent()

        assertEquals("N", getInfoAtCaret(schema, "<caret>note: 1")?.trim())
    }

    @Test
    fun testGetSchemaInfoAtLocation_eachItemOfADraft2020_12ItemsSchemaKeepsTheBranchesItLeavesOpen() {
        val schema = $$"""
            {
              "$schema": "https://json-schema.org/draft/2020-12/schema",
              "properties": {
                "shapes": { "items": { "oneOf": [$${ShapeSchemas.openCircle}, $${ShapeSchemas.openSquare}] } }
              }
            }
        """

        val inASquare = getInfoAtCaret(schema, "shapes: [{ kind: square, <caret>side: 1 }, { kind: circle, side: 1 }]")
        assertNotNull(inASquare)
        assertContains(inASquare, "Side in mm")
        assertEquals("", getInfoAtCaret(schema, "shapes: [{ kind: square, side: 1 }, { kind: circle, <caret>side: 1 }]"))
        val besideATypo = getInfoAtCaret(schema, "shapes: [{ kind: circel, <caret>radius: 3 }]")
        assertNotNull(besideATypo)
        assertContains(besideATypo, "Radius in mm")
    }

    private fun assertSiblingOfTypoKeepsItsInfo(schema: String) {
        val hoverInfo = getInfoAtCaret(schema, """
            shape:
              kind: circel
              <caret>radius: 3
        """.trimIndent())

        assertNotNull(hoverInfo)
        assertContains(hoverInfo, "Radius in mm")
    }

    @Test
    fun testGetSchemaInfoAtLocation_siblingOfTypoedDiscriminator() {
        assertSiblingOfTypoKeepsItsInfo(ShapeSchemas.union)
    }

    @Test
    fun testGetSchemaInfoAtLocation_siblingOfTypoedDiscriminator_nestedUnion() {
        assertSiblingOfTypoKeepsItsInfo(ShapeSchemas.nestedUnion)
    }

    private fun assertTypoedDiscriminatorShowsEveryBranchsInfo(schema: String) {
        val hoverInfo = getInfoAtCaret(schema, """
            shape:
              <caret>kind: circel
              radius: 3
        """.trimIndent())

        assertNotNull(hoverInfo)
        assertContains(hoverInfo, "circle kind")
        assertContains(hoverInfo, "square kind")
        assertContains(hoverInfo, "tri kind")
    }

    @Test
    fun testGetSchemaInfoAtLocation_typoedDiscriminator() {
        assertTypoedDiscriminatorShowsEveryBranchsInfo(ShapeSchemas.union)
    }

    @Test
    fun testGetSchemaInfoAtLocation_typoedDiscriminator_nestedUnion() {
        assertTypoedDiscriminatorShowsEveryBranchsInfo(ShapeSchemas.nestedUnion)
    }

    private fun assertDiscriminatorKeepsItsInfoBesideUnknownKey(schema: String) {
        val hoverInfo = getInfoAtCaret(schema, """
            shape:
              <caret>kind: circle
              radiuss: 3
        """.trimIndent())

        assertNotNull(hoverInfo)
        assertContains(hoverInfo, "circle kind")
        assertFalse(hoverInfo.contains("square kind"), "Only the selected branch applies, got: $hoverInfo")
    }

    @Test
    fun testGetSchemaInfoAtLocation_discriminatorBesideUnknownKey() {
        assertDiscriminatorKeepsItsInfoBesideUnknownKey(ShapeSchemas.union)
    }

    @Test
    fun testGetSchemaInfoAtLocation_discriminatorBesideUnknownKey_nestedUnion() {
        assertDiscriminatorKeepsItsInfoBesideUnknownKey(ShapeSchemas.nestedUnion)
    }

    private fun assertUnionPropertyShowsTheSelectedBranchBesideUnknownKey(schema: String) {
        val hoverInfo = getInfoAtCaret(schema, """
            <caret>shape:
              kind: circle
              radiuss: 3
        """.trimIndent())

        assertNotNull(hoverInfo)
        assertContains(hoverInfo, "round")
        assertFalse(hoverInfo.contains("boxy"), "Only the selected branch applies, got: $hoverInfo")
    }

    @Test
    fun testGetSchemaInfoAtLocation_unionPropertyBesideUnknownKey() {
        assertUnionPropertyShowsTheSelectedBranchBesideUnknownKey(ShapeSchemas.union)
    }

    @Test
    fun testGetSchemaInfoAtLocation_unionPropertyBesideUnknownKey_nestedUnion() {
        assertUnionPropertyShowsTheSelectedBranchBesideUnknownKey(ShapeSchemas.nestedUnion)
    }

    private fun assertWrongTypedValueKeepsItsInfo(schema: String) {
        val hoverInfo = getInfoAtCaret(schema, """
            shape:
              kind: circle
              <caret>radius: big
        """.trimIndent())

        assertNotNull(hoverInfo)
        assertContains(hoverInfo, "Radius in mm")
    }

    @Test
    fun testGetSchemaInfoAtLocation_wrongTypedValueUnderItsDiscriminator() {
        assertWrongTypedValueKeepsItsInfo(ShapeSchemas.union)
    }

    @Test
    fun testGetSchemaInfoAtLocation_wrongTypedValueUnderItsDiscriminator_nestedUnion() {
        assertWrongTypedValueKeepsItsInfo(ShapeSchemas.nestedUnion)
    }

    @Test
    fun testGetSchemaInfoAtLocation_catchAllBranchStaysBesideASelectedOne() {
        val schema = """
            {
              "anyOf": [
                { "properties": { "kind": { "const": "circle" } } },
                { "properties": { "kind": { "const": "square" } } },
                { "properties": { "note": { "type": "string", "description": "A free note" } } }
              ]
            }
        """

        val hoverInfo = getInfoAtCaret(schema, """
            kind: circle
            <caret>note: hi
        """.trimIndent())

        assertNotNull(hoverInfo)
        assertContains(hoverInfo, "A free note")
    }

    @Test
    fun testGetSchemaInfoAtLocation_catchAllBranchTheDocumentContradictsIsDropped() {
        val schema = """
            {
              "anyOf": [
                { "properties": { "kind": { "const": "circle" } } },
                { "properties": { "kind": { "const": "square" } } },
                { "properties": { "note": { "type": "number", "description": "A numeric note" } } }
              ]
            }
        """

        assertEquals(
            "",
            getInfoAtCaret(schema, """
                kind: circle
                <caret>note: hi
            """.trimIndent())
        )
    }

    @Test
    fun testGetSchemaInfoAtLocation_typoBesideABranchThatRejectsTheDocument() {
        for ((sibling, schema) in ShapeSchemas.rejectingBesidePinnedBranches) {
            val hoverInfo = getInfoAtCaret(schema, """
                kind: circel
                <caret>radius: 3
            """.trimIndent())

            assertNotNull(hoverInfo, "beside $sibling")
            assertContains(hoverInfo, "Radius in mm", message = "beside $sibling")
        }
    }

    @Test
    fun testGetSchemaInfoAtLocation_typoBesideACatchAllThatAcceptsTheDocument() {
        val schema = """{ "anyOf": [${ShapeSchemas.openCircle}, ${ShapeSchemas.openSquare}, ${ShapeSchemas.catchAll}] }"""

        assertEquals(
            "",
            getInfoAtCaret(schema, """
                kind: circel
                <caret>radius: 3
            """.trimIndent()),
            "The catch-all is the only branch left open, and it doesn't declare radius"
        )
        val hoverInfo = getInfoAtCaret(schema, """
            kind: circel
            <caret>note: hi
        """.trimIndent())
        assertNotNull(hoverInfo)
        assertContains(hoverInfo, "A free note")
    }

    @Test
    fun testGetSchemaInfoAtLocation_selectedBranchStaysOpenThoughAnotherFitsBetter() {
        val schema = """
            {
              "oneOf": [
                {
                  "properties": {
                    "enabled": { "const": true },
                    "size": { "type": "number", "description": "Size as a number" }
                  }
                },
                {
                  "properties": {
                    "enabled": { "type": "boolean" },
                    "size": { "type": "string", "description": "Size as a name" }
                  }
                }
              ]
            }
        """

        val hoverInfo = getInfoAtCaret(schema, """
            enabled: true
            <caret>size: big
        """.trimIndent())

        assertNotNull(hoverInfo)
        assertContains(hoverInfo, "Size as a number")
        assertContains(hoverInfo, "Size as a name")
    }

    @Test
    fun testGetSchemaInfoAtLocation_wrongTypedValueInASelectedBranchBesideACatchAll() {
        val schema = """{ "anyOf": [${ShapeSchemas.openCircle}, ${ShapeSchemas.catchAll}] }"""

        val hoverInfo = getInfoAtCaret(schema, """
            kind: circle
            <caret>radius: big
        """.trimIndent())

        assertNotNull(hoverInfo)
        assertContains(hoverInfo, "Radius in mm")
    }

    private fun assertTypoInsideKeepsTheHoldingBranchOpen(schema: String, documentWithCaret: String, expected: String) {
        val hoverInfo = getInfoAtCaret(schema, documentWithCaret)

        assertNotNull(hoverInfo)
        assertContains(hoverInfo, expected)
    }

    @Test
    fun testGetSchemaInfoAtLocation_typoUnderAdditionalProperties() {
        assertTypoInsideKeepsTheHoldingBranchOpen(
            """
                {
                  "oneOf": [
                    { "type": "string" },
                    { "additionalProperties": { "oneOf": [${ShapeSchemas.openCircle}, ${ShapeSchemas.openSquare}] } }
                  ]
                }
            """,
            """
                foo:
                  kind: circel
                  <caret>radius: 3
            """.trimIndent(),
            "Radius in mm"
        )
    }

    @Test
    fun testGetSchemaInfoAtLocation_typoUnderDependencies() {
        assertTypoInsideKeepsTheHoldingBranchOpen(
            """
                {
                  "oneOf": [
                    { "type": "string" },
                    {
                      "properties": { "foo": { "description": "The foo" } },
                      "dependencies": { "foo": { "oneOf": [${ShapeSchemas.openCircle}, ${ShapeSchemas.openSquare}] } }
                    }
                  ]
                }
            """,
            """
                <caret>foo: 1
                kind: circel
            """.trimIndent(),
            "The foo"
        )
    }
}
