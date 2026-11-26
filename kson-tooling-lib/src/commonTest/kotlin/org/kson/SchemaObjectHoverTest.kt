package org.kson

import org.kson.tooling.KsonTooling
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/**
 * Tests for the properties [KsonTooling.getSchemaInfoAtLocation] lists when hovering an object
 */
class SchemaObjectHoverTest {
    private fun hover(schema: String, source: String): String {
        val offset = source.indexOf("<caret>")
        require(offset >= 0)
        val prefix = source.take(offset)
        return assertNotNull(KsonTooling.getSchemaInfoAtLocation(
            KsonTooling.parse(source.replace("<caret>", "")), KsonTooling.parse(schema),
            prefix.count { it == '\n' }, offset - prefix.lastIndexOf('\n') - 1
        ))
    }

    private fun separated(vararg blocks: String): String = blocks.joinToString("\n\n---\n\n")

    private val jobSchema = """
        properties: {
          job: {
            type: object
            description: 'Job configuration'
            properties: {
              limits: { type: object, description: 'Per-run limits', properties: { steps: { type: integer } } }
              concurrency: { type: object, description: 'Concurrent runs', properties: { limit: { type: integer, description: 'Maximum active runs' } } }
              enabled: { type: boolean }
            }
          }
        }
    """.trimIndent()

    @Test
    fun objectKeyAndBracesListDeclaredPropertiesOneLevelDeep() {
        val expected = "Job configuration\n\n*Type:* `object`\n\n**Declared properties**\n\n" +
            "- `limits` (`object`): Per-run limits\n- `concurrency` (`object`): Concurrent runs\n- `enabled` (`boolean`)\n\n"
        for (document in listOf("jo<caret>b: {}", "job: <caret>{}", "job: {<caret>}", "jo<caret>b: { enabled: true }")) {
            assertEquals(expected, hover(jobSchema, document), document)
        }
    }

    @Test
    fun nestedObjectListsItsOwnPropertiesAndAScalarListsNone() {
        assertEquals(
            "Concurrent runs\n\n*Type:* `object`\n\n**Declared properties**\n\n- `limit` (`integer`): Maximum active runs\n\n",
            hover(jobSchema, "job: { concurrency: <caret>{} }")
        )
        assertEquals("Maximum active runs\n\n*Type:* `integer`\n\n", hover(jobSchema, "job: { concurrency: { limit: <caret>4 } }"))
        assertEquals("Job configuration\n\n*Type:* `object`\n\n", hover(jobSchema, "job: <caret>5"))
    }

    @Test
    fun pinnedBranchSurvivesUnrelatedInvalidFieldAndOtherBranchIsAbsent() {
        val schema = """
            properties: { entry: { oneOf: [
              { title: First, properties: { kind: { const: first }, count: { type: integer }, firstOnly: { type: string } } }
              { title: Second, properties: { kind: { const: second }, secondOnly: { type: boolean } } }
            ] } }
        """.trimIndent()

        assertEquals(
            "**First**\n\n**Declared properties**\n\n- `kind`\n- `count` (`integer`)\n- `firstOnly` (`string`)\n\n",
            hover(schema, "en<caret>try: { kind: first, count: wrong }")
        )
    }

    @Test
    fun missingPinKeepsDifferentPropertySetsUnderBranchHeadings() {
        val schema = """
            properties: { entry: { oneOf: [
              { title: First, properties: { kind: { const: first }, firstOnly: { type: string } } }
              { title: Second, properties: { kind: { const: second }, secondOnly: { type: boolean } } }
            ] } }
        """.trimIndent()

        assertEquals(
            separated(
                "**First**\n\n**Declared properties**\n\n- `kind`\n- `firstOnly` (`string`)\n\n",
                "**Second**\n\n**Declared properties**\n\n- `kind`\n- `secondOnly` (`boolean`)\n\n"
            ),
            hover(schema, "en<caret>try: {}")
        )
    }

    @Test
    fun undecidedIfListsTheDeclarationsOfThenAndElseUnderTheirTitles() {
        val schema = """
            properties: { config: {
              if: { properties: { mode: { const: advanced } } }
              then: { title: Advanced, properties: { tuning: { type: integer } } }
              else: { title: Simple, properties: { preset: { type: string } } }
            } }
        """.trimIndent()

        assertEquals(
            separated(
                "**Advanced**\n\n**Declared properties**\n\n- `tuning` (`integer`)\n\n",
                "**Simple**\n\n**Declared properties**\n\n- `preset` (`string`)\n\n"
            ),
            hover(schema, "con<caret>fig: {}")
        )
    }

    @Test
    fun branchesDeclaringAlikeShowOneListWithoutHeadings() {
        val schema = """
            properties: { entry: { oneOf: [
              { properties: { name: { type: string } }, required: [name] }
              { properties: { name: { type: string } } }
            ] } }
        """.trimIndent()

        assertEquals("**Declared properties**\n\n- `name` (`string`)\n\n", hover(schema, "en<caret>try: {}"))
    }

    @Test
    fun allOfMembersListTheirDeclarationsApartAndAFalsePropertyAsNotAllowed() {
        val schema = """
            properties: { config: { allOf: [
              { properties: { a: { type: string }, blocked: false }, additionalProperties: false }
              { properties: { a: { description: 'Shared constraint' }, b: { type: number } } }
            ] } }
        """.trimIndent()

        assertEquals(
            separated(
                "**Declared properties**\n\n- `a` (`string`)\n- `blocked` (not allowed)\n\n",
                "**Declared properties**\n\n- `a`: Shared constraint\n- `b` (`number`)\n\n"
            ),
            hover(schema, "con<caret>fig: {}")
        )
    }

    @Test
    fun referencedChildrenUseTheirSchemaBaseAndStopAtOneLevel() {
        val schema = $$"""
            '$id': 'https://example.test/root/'
            definitions: {
              settings: {
                '$id': 'settings/'
                definitions: { child: { type: object, description: 'Referenced child', properties: { nested: { type: string } } } }
                properties: { child: { '$ref': '#/definitions/child' }, recursive: { '$ref': '#' } }
              }
            }
            properties: { config: { '$ref': 'settings/' } }
        """.trimIndent()

        assertEquals(
            "**Declared properties**\n\n- `child` (`object`): Referenced child\n- `recursive`\n\n",
            hover(schema, "con<caret>fig: {}")
        )
    }

    @Test
    fun propertyDifferencesAloneSplitOpenBranchesWhileAllOfStaysUnheaded() {
        val schema = """
            properties: { entry: {
              allOf: [{ properties: { shared: { type: boolean } } }]
              oneOf: [
                { type: object, properties: { value: { type: string } } }
                { type: object, properties: { value: { type: number } } }
              ]
            } }
        """.trimIndent()

        assertEquals(
            separated(
                "**Declared properties**\n\n- `shared` (`boolean`)\n\n",
                "**Option 1**\n\n*Type:* `object`\n\n**Declared properties**\n\n- `value` (`string`)\n\n",
                "**Option 2**\n\n*Type:* `object`\n\n**Declared properties**\n\n- `value` (`number`)\n\n"
            ),
            hover(schema, "en<caret>try: {}")
        )
    }

    @Test
    fun unparsedPinValueLeavesBothCandidatePropertySetsVisible() {
        val schema = """
            properties: { entry: { oneOf: [
              { properties: { kind: { const: first }, firstOnly: { type: string } } }
              { properties: { kind: { const: second }, secondOnly: { type: boolean } } }
            ] } }
        """.trimIndent()

        assertEquals(
            separated(
                "**Option 1**\n\n**Declared properties**\n\n- `kind`\n- `firstOnly` (`string`)\n\n",
                "**Option 2**\n\n**Declared properties**\n\n- `kind`\n- `secondOnly` (`boolean`)\n\n"
            ),
            hover(schema, "en<caret>try: { kind: }")
        )
    }

    @Test
    fun falseDeclarationKeepsItsAlternativeHeadingWhenAnotherBranchIsOpen() {
        val schema = "properties: { config: { anyOf: [{ properties: { x: false } }, {}] } }"
        assertEquals("**Option 1**\n\n**Declared properties**\n\n- `x` (not allowed)\n\n",
            hover(schema, "con<caret>fig: {}"))
    }

    @Test
    fun conditionalDeclarationKeepsItsHeadingWhenElseIsUnconstrained() {
        val schema = """
            properties: { config: {
              if: { properties: { mode: { const: advanced } } }
              then: { properties: { tuning: { type: integer } } }
            } }
        """.trimIndent()
        assertEquals("**Then**\n\n**Declared properties**\n\n- `tuning` (`integer`)\n\n",
            hover(schema, "con<caret>fig: {}"))
    }

    @Test
    fun onlyPropertiesAreListedAndNoneIsMarkedRequired() {
        val schema = """
            properties: { config: {
              required: [name]
              properties: { name: { type: string, description: 'Display name' } }
              patternProperties: { '^x-': { type: string, description: 'An extension' } }
              additionalProperties: { type: number, description: 'Anything else' }
            } }
        """.trimIndent()

        assertEquals("**Declared properties**\n\n- `name` (`string`): Display name\n\n", hover(schema, "con<caret>fig: {}"))
    }

    @Test
    fun eachPropertyShowsItsTypesAndTheFirstLineOfItsDescription() {
        val schema = """
            properties: { config: { properties: {
              notes: { type: string, description: '\n  Free-form notes.\nShown to reviewers.' }
              query: {
                description: %
                  Runs against the warehouse.
                  Keep it short.
                %%
              }
              limit: { type: [integer, 'null'] }
            } } }
        """.trimIndent()

        assertEquals(
            "**Declared properties**\n\n- `notes` (`string`): Free-form notes.\n- `query`: Runs against the warehouse.\n" +
                "- `limit` (`integer | null`)\n\n",
            hover(schema, "con<caret>fig: {}")
        )
    }

    @Test
    fun propertyWhoseRefNamesNoSchemaIsMarkedUnresolved() {
        val schema = $$"""
            properties: { config: { properties: {
              known: { '$ref': '#/definitions/known' }
              missing: { '$ref': '#/definitions/nowhere' }
            } } }
            definitions: { known: { type: string, description: 'A known thing' } }
        """.trimIndent()

        assertEquals(
            "**Declared properties**\n\n- `known` (`string`): A known thing\n- `missing` (unresolved reference)\n\n",
            hover(schema, "con<caret>fig: {}")
        )
        val draft202012 = $$"""
            {
              "$schema": "https://json-schema.org/draft/2020-12/schema",
              "properties": { "config": { "properties": { "missing": { "$ref": "#/$defs/nowhere", "type": "string" } } } }
            }
        """
        assertEquals("**Declared properties**\n\n- `missing` (unresolved reference)\n\n", hover(draft202012, "con<caret>fig: {}"))
    }

    @Test
    fun draft2020_12RefBesideOtherKeywordsListsTheirPropertiesApart() {
        val schema = $$"""
            {
              "$schema": "https://json-schema.org/draft/2020-12/schema",
              "properties": { "config": { "$ref": "#/$defs/base", "properties": { "extra": { "type": "boolean" } } } },
              "$defs": { "base": { "description": "Base settings", "properties": { "name": { "type": "string" } } } }
            }
        """

        assertEquals(
            separated(
                "**Declared properties**\n\n- `extra` (`boolean`)\n\n",
                "Base settings\n\n**Declared properties**\n\n- `name` (`string`)\n\n"
            ),
            hover(schema, "con<caret>fig: {}")
        )
        val draft7 =schema.replace("https://json-schema.org/draft/2020-12/schema", "http://json-schema.org/draft-07/schema#")
        assertEquals("Base settings\n\n**Declared properties**\n\n- `name` (`string`)\n\n", hover(draft7, "con<caret>fig: {}"))
    }

    @Test
    fun draft2020_12PropertyRefFillsInWhatThePropertySchemaLeavesOut() {
        val schema = $$"""
            {
              "$schema": "https://json-schema.org/draft/2020-12/schema",
              "properties": {
                "server": {
                  "properties": {
                    "port": { "$ref": "#/$defs/port", "description": "Port to listen on" },
                    "host": { "$ref": "#/$defs/host" },
                    "debug": { "$ref": "#/$defs/never" }
                  }
                }
              },
              "$defs": {
                "port": { "type": "integer", "description": "A port number" },
                "host": { "type": "string", "description": "A host name" },
                "never": false
              }
            }
        """

        assertEquals(
            "**Declared properties**\n\n- `port` (`integer`): Port to listen on\n- `host` (`string`): A host name\n" +
                "- `debug` (not allowed)\n\n",
            hover(schema, "ser<caret>ver: {}")
        )
    }

    @Test
    fun draft2020_12BranchesWrittenAsRefsAloneAreHeadedAndListedByTheSchemasTheyName() {
        val schema = ShapeSchemas.union.replaceFirst("{", $$"""{ "$schema": "https://json-schema.org/draft/2020-12/schema",""")

        assertEquals(
            separated(
                "**Circle**\n\nround\n\n*Type:* `object`\n\n" +
                    "**Declared properties**\n\n- `kind`: circle kind\n- `radius` (`number`): Radius in mm\n\n",
                "**Square**\n\nboxy\n\n*Type:* `object`\n\n" +
                    "**Declared properties**\n\n- `kind`: square kind\n- `side` (`number`): Side in mm\n\n",
                "**Tri**\n\npointy\n\n*Type:* `object`\n\n" +
                    "**Declared properties**\n\n- `kind`: tri kind\n- `base` (`number`): Base in mm\n\n"
            ),
            hover(schema, "sh<caret>ape: {}")
        )
    }
}
