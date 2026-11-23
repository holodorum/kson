package org.kson

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * End-to-end tests for bidirectional if/then completion narrowing.
 *
 * Validates the full completions pipeline: schema navigation with partial
 * document values, if/then condition evaluation, enum intersection, and the
 * fallback to full enum when no sibling is set.
 *
 * The schema uses bidirectional if/then clauses where property A narrows
 * property B and vice versa — a common pattern for interdependent enums.
 */
class BidirectionalIfThenCompletionTest : SchemaCompletionTest {

    private fun assertCompletionLabels(schema: String, doc: String, expected: List<String>, message: String) {
        val completions = getCompletionsAtCaret(schema, doc)
        assertNotNull(completions, "$message: should return completions")
        assertEquals(expected, completions.map { it.label }.sorted(), message)
    }

    private val schema = """
        {
            "type": "object",
            "properties": {
                "integration": {
                    "type": "string",
                    "enum": ["SNOWFLAKE", "DBT"]
                },
                "job": {
                    "type": "string",
                    "enum": ["SNOW_QUERY", "SNOW_TEST", "DBT_RUN", "DBT_TEST"]
                }
            },
            "allOf": [
                {
                    "if": { "properties": { "integration": { "const": "SNOWFLAKE" } }, "required": ["integration"] },
                    "then": { "properties": { "job": { "enum": ["SNOW_QUERY", "SNOW_TEST"] } } }
                },
                {
                    "if": { "properties": { "integration": { "const": "DBT" } }, "required": ["integration"] },
                    "then": { "properties": { "job": { "enum": ["DBT_RUN", "DBT_TEST"] } } }
                },
                {
                    "if": { "properties": { "job": { "const": "SNOW_QUERY" } }, "required": ["job"] },
                    "then": { "properties": { "integration": { "const": "SNOWFLAKE" } } }
                },
                {
                    "if": { "properties": { "job": { "const": "SNOW_TEST" } }, "required": ["job"] },
                    "then": { "properties": { "integration": { "const": "SNOWFLAKE" } } }
                },
                {
                    "if": { "properties": { "job": { "const": "DBT_RUN" } }, "required": ["job"] },
                    "then": { "properties": { "integration": { "const": "DBT" } } }
                },
                {
                    "if": { "properties": { "job": { "const": "DBT_TEST" } }, "required": ["job"] },
                    "then": { "properties": { "integration": { "const": "DBT" } } }
                }
            ]
        }
    """

    @Test
    fun testJobNarrowedByIntegrationSnowflake() {
        assertCompletionLabels(schema,
            """{"integration": "SNOWFLAKE", "job": "<caret>"}""",
            listOf("SNOW_QUERY", "SNOW_TEST"),
            "SNOWFLAKE integration should narrow job to SNOW_* values")
    }

    @Test
    fun testJobNarrowedByIntegrationDbt() {
        assertCompletionLabels(schema,
            """{"integration": "DBT", "job": "<caret>"}""",
            listOf("DBT_RUN", "DBT_TEST"),
            "DBT integration should narrow job to DBT_* values")
    }

    @Test
    fun testJobNarrowedWithEmptyKsonValue() {
        assertCompletionLabels(schema,
            "integration: SNOWFLAKE\njob: <caret>",
            listOf("SNOW_QUERY", "SNOW_TEST"),
            "KSON empty value should still narrow via partial AST")
    }

    @Test
    fun testJobNarrowedWithPartialKsonValue() {
        assertCompletionLabels(schema,
            "integration: SNOWFLAKE\njob: <caret>S",
            listOf("SNOW_QUERY", "SNOW_TEST"),
            "KSON partial value should narrow")
    }

    @Test
    fun testIntegrationNarrowedByJobSnowQuery() {
        assertCompletionLabels(schema,
            """{"job": "SNOW_QUERY", "integration": "<caret>"}""",
            listOf("SNOWFLAKE"),
            "SNOW_QUERY job should narrow integration to SNOWFLAKE")
    }

    @Test
    fun testIntegrationNarrowedByJobDbtRun() {
        assertCompletionLabels(schema,
            """{"job": "DBT_RUN", "integration": "<caret>"}""",
            listOf("DBT"),
            "DBT_RUN job should narrow integration to DBT")
    }

    @Test
    fun testIntegrationNarrowedWithEmptyKsonValue() {
        assertCompletionLabels(schema,
            "job: SNOW_QUERY\nintegration: <caret>",
            listOf("SNOWFLAKE"),
            "Reverse narrowing should work with KSON empty value")
    }

    @Test
    fun testIntegrationShowsAllWithoutSibling() {
        assertCompletionLabels(schema,
            """{"integration": "<caret>"}""",
            listOf("DBT", "SNOWFLAKE"),
            "Without job sibling, all integrations should be offered")
    }

    @Test
    fun testJobShowsAllWithoutSibling() {
        assertCompletionLabels(schema,
            """{"job": "<caret>"}""",
            listOf("DBT_RUN", "DBT_TEST", "SNOW_QUERY", "SNOW_TEST"),
            "Without integration sibling, all jobs should be offered")
    }

    /**
     * Regression: when `if` matches at the root, the `else` branch's properties
     * must not leak into property completions.  Previously a doc-blind expansion
     * pass ran after navigation and emitted both branches; soft validation couldn't
     * see the `if` predicate (which lives on the parent) and both properties
     * survived.  Navigation now flattens conditionals doc-aware at every level,
     * including the target.
     */
    @Test
    fun testIfMatchesRootDoesNotLeakElseBranch() {
        val schema = """
            {
                "type": "object",
                "properties": { "kind": { "type": "string" } },
                "if":   { "properties": { "kind": { "const": "dog" } }, "required": ["kind"] },
                "then": { "properties": { "bark": { "type": "boolean" } } },
                "else": { "properties": { "meow": { "type": "boolean" } } }
            }
        """
        val completions = getCompletionsAtCaret(schema, """
            {
                "kind": "dog",
                <caret>
            }
        """.trimIndent())
        assertNotNull(completions)
        val labels = completions.map { it.label }.sorted()
        assertTrue("bark" in labels, "bark must be present when if matches, got: $labels")
        assertFalse("meow" in labels, "meow must not leak from else when if matches, got: $labels")
    }

    /**
     * Analog to [testIfMatchesRootDoesNotLeakElseBranch] one level deeper: a property
     * whose schema body is itself an if/then/else must narrow based on that property's
     * own document value, not leak both branches.
     */
    @Test
    fun testIfMatchesNestedPropertyDoesNotLeakElseBranch() {
        val schema = """
            {
                "type": "object",
                "properties": {
                    "config": {
                        "type": "object",
                        "properties": { "kind": { "type": "string" } },
                        "if":   { "properties": { "kind": { "const": "dog" } }, "required": ["kind"] },
                        "then": { "properties": { "bark": { "type": "boolean" } } },
                        "else": { "properties": { "meow": { "type": "boolean" } } }
                    }
                }
            }
        """
        val completions = getCompletionsAtCaret(schema,
            """{ "config": { <caret> "kind": "dog" } }""")
        assertNotNull(completions)
        val labels = completions.map { it.label }.sorted()
        assertTrue("bark" in labels, "bark must be present when nested if matches, got: $labels")
        assertFalse("meow" in labels, "meow must not leak from nested else when if matches, got: $labels")
    }

    /**
     * A union keeps every branch open when the value contradicts all their pins, but as an `if` condition it fails, so
     * the `if` takes `else`.
     */
    @Test
    fun testIfWhoseUnionConditionMatchesNoBranchTakesElse() {
        val schema = """
            {
                "type": "object",
                "properties": { "kind": { "type": "string" } },
                "if": {
                    "anyOf": [
                        { "properties": { "kind": { "const": "dog" } } },
                        { "properties": { "kind": { "const": "cat" } } }
                    ]
                },
                "then": { "properties": { "pet": { "type": "string" } } },
                "else": { "properties": { "wild": { "type": "string" } } }
            }
        """

        assertCompletionLabels(schema,
            """
                kind: fox
                <caret>
            """.trimIndent(),
            listOf("wild"),
            "A union condition matching no branch should only offer the else branch")
    }

    @Test
    fun testIfWhoseUnionConditionFailsInsideTheBranchItsPinSelectsTakesElse() {
        val schema = """
            {
                "type": "object",
                "properties": { "kind": { "type": "string" }, "radius": {} },
                "if": {
                    "oneOf": [
                        { "properties": { "kind": { "const": "circle" }, "radius": { "type": "number" } } },
                        { "properties": { "kind": { "const": "square" } } }
                    ]
                },
                "then": { "properties": { "wellFormed": { "type": "string" } } },
                "else": { "properties": { "malformed": { "type": "string" } } }
            }
        """

        assertCompletionLabels(schema,
            """
                kind: circle
                radius: big
                <caret>
            """.trimIndent(),
            listOf("malformed"),
            "What is wrong inside the selected branch should still make the if false")
    }

    @Test
    fun testIfUnderADraft2020_12RefWithKeywordsBesideItDecidesByTheDocument() {
        val schema = $$"""
            {
                "$schema": "https://json-schema.org/draft/2020-12/schema",
                "properties": { "pet": { "$ref": "#/$defs/pet", "properties": { "name": { "type": "string" } } } },
                "$defs": {
                    "pet": {
                        "properties": { "kind": { "type": "string" } },
                        "if": { "properties": { "kind": { "const": "dog" } } },
                        "then": { "properties": { "bark": { "type": "string" } } },
                        "else": { "properties": { "meow": { "type": "string" } } }
                    }
                }
            }
        """

        assertCompletionLabels(schema, "pet:\n  kind: dog\n  <caret>", listOf("bark", "name"), "A dog takes then")
        assertCompletionLabels(schema, "pet:\n  kind: cat\n  <caret>", listOf("meow", "name"), "A cat takes else")
        assertCompletionLabels(
            schema,
            "pet:\n  name: Rex\n  <caret>",
            listOf("bark", "kind", "meow"),
            "Without a kind yet the condition is undecided"
        )
    }
}
