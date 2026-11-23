package org.kson

import org.kson.tooling.DiagnosticSeverity
import org.kson.tooling.KsonTooling
import org.kson.tooling.Range
import org.kson.value.KsonString
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

private const val REF = "\$ref"
private const val DEFS = "\$defs"
private const val SCHEMA = "\$schema"

/** The instance context report on one location of a document, named by an instance pointer. */
class InstanceContextTest {
    private fun context(schema: String, document: String, pointer: String, maxBytes: Int = 16000): String =
        KsonTooling.getInstanceContext(KsonTooling.parse(document), KsonTooling.parse(schema), pointer, maxBytes)

    private fun decoded(token: String): String = (assertNotNull(KsonTooling.parse(token).ksonValue) as KsonString).value

    private fun section(text: String, heading: String): List<String> =
        text.lines().dropWhile { it != "## $heading" }.drop(1).takeWhile { !it.startsWith("## ") }

    private val nodeSchema = """
        {
          "type": "object",
          "properties": {"cluster": {"$REF": "#/definitions/Cluster"}},
          "definitions": {
            "Cluster": {"type": "object", "properties": {"node": {"$REF": "#/definitions/Node"}}},
            "Node": {
              "type": "object",
              "required": ["enabled"],
              "properties": {"enabled": {"type": "boolean"}, "payload": {}},
              "additionalProperties": false,
              "if": {"properties": {"enabled": {"const": true}}},
              "then": {"required": ["payload"], "properties": {"payload": {"$REF": "#/definitions/Payload"}}},
              "else": {"properties": {"payload": false}}
            },
            "Payload": {"type": "object", "required": ["size"], "properties": {"size": {"type": "integer", "minimum": 1}}, "additionalProperties": false}
          }
        }
    """.trimIndent()

    private fun nodeDocument(nodeBody: String) = "{\n  \"cluster\": {\n    \"node\": {\n$nodeBody\n    }\n  }\n}\n"

    @Test
    fun aPathThatDoesNotExistYetContinuesThroughTheSchemaFromItsDeepestExistingValue() {
        val document = nodeDocument("      \"enabled\": false")
        val payload = context(nodeSchema, document, "/cluster/node/payload")
        assertEquals(listOf(
            "instance_pointer=\"/cluster/node/payload\": absent; the deepest existing value is instance_pointer=\"/cluster/node\", object with 1 key at line 3, column 13.",
            "Applies now: schema_pointer=\"/definitions/Node/properties/payload\", schema_pointer=\"/definitions/Node/else/properties/payload\".",
        ), payload.lines().subList(1, 3))
        assertTrue(section(payload, "Problems").contains("None in instance_pointer=\"/cluster/node\"."), payload)
        val deeper = context(nodeSchema, document, "/cluster/node/payload/size")
        assertTrue(deeper.lines()[1].startsWith("instance_pointer=\"/cluster/node/payload/size\": absent; the deepest existing value is instance_pointer=\"/cluster/node\""), deeper)
        val missingObject = context(nodeSchema, "{\"cluster\": {}}", "/cluster/node")
        assertEquals("Applies now: schema_pointer=\"/definitions/Node\"; candidates: schema_pointer=\"/definitions/Node/then\", " +
            "schema_pointer=\"/definitions/Node/else\".", missingObject.lines()[2])
        val beyondScalar = context(nodeSchema, document, "/cluster/node/enabled/x")
        assertTrue(beyondScalar.lines()[1].endsWith("instance_pointer=\"/cluster/node/enabled\", boolean false at line 4, column 18, which has no keys or items."), beyondScalar)
        assertEquals("Applies now: no schema reaches this location.", beyondScalar.lines()[2])
    }

    @Test
    fun arrayItemsResolveThroughItemsTuplesAndTheNextItem() {
        val schema = """
            {"type": "object", "properties": {
               "list": {"type": "array", "items": {"$REF": "#/definitions/Item"}},
               "pair": {"type": "array", "items": [{"type": "string"}, {"enum": [1, 2]}], "additionalItems": false}},
             "definitions": {"Item": {"type": "object", "properties": {"name": {"type": "string"}, "mode": {"enum": ["a", "b"]}}, "required": ["name"]}}}
        """.trimIndent()
        val document = """{"list": [{"name": "x"}], "pair": ["s"]}"""
        val item = context(schema, document, "/list/0")
        assertEquals("Applies now: schema_pointer=\"/definitions/Item\".", item.lines()[2])
        val next = context(schema, document, "/list/-")
        assertEquals("instance_pointer=\"/list/-\" (read as instance_pointer=\"/list/1\"): absent; the deepest existing value is instance_pointer=\"/list\", array with 1 item at line 1, column 10.", next.lines()[1])
        assertEquals("Applies now: schema_pointer=\"/definitions/Item\".", context(schema, document, "/list/5").lines()[2])
        val second = context(schema, document, "/pair/1")
        assertEquals("Applies now: schema_pointer=\"/properties/pair/items/1\".", second.lines()[2])
    }

    /** A Draft 2020-12 schema whose `node` has a `$ref` beside other keywords, and whose `$ref` target has an `if` */
    private val refBesideKeywordsSchema = """
        {
          "$SCHEMA": "https://json-schema.org/draft/2020-12/schema",
          "type": "object",
          "properties": {"node": {"$REF": "#/$DEFS/Base", "properties": {"mode": {"enum": ["a", "b"]}}, "required": ["mode"]}},
          "$DEFS": {
            "Base": {"type": "object", "properties": {"id": {"type": "integer"}}, "required": ["id"],
                     "if": {"properties": {"mode": {"const": "a"}}, "required": ["mode"]},
                     "then": {"required": ["extra"], "properties": {"extra": {"$REF": "#/$DEFS/Extra", "minLength": 1}}}},
            "Extra": {"type": "string"}
          }
        }
    """.trimIndent()

    @Test
    fun aRefThatKeepsTheKeywordsBesideItAppliesTogetherWithThem() {
        val text = context(refBesideKeywordsSchema, """{"node": {"mode": "a"}}""", "/node")
        assertEquals("Applies now: schema_pointer=\"/properties/node\", schema_pointer=\"/$DEFS/Base\", schema_pointer=\"/$DEFS/Base/then\".", text.lines()[2])
    }

    @Test
    fun aSchemaInAnotherDocumentIsNamedByThatDocumentsUri() {
        val schema = """{"properties": {"s": {"$REF": "http://json-schema.org/draft-07/schema#"}}}"""
        assertEquals("Applies now: schema_pointer unavailable (not in the attached schema: \"http://json-schema.org/draft-07/schema#/properties/properties\").",
            context(schema, """{"s": {}}""", "/s/properties").lines()[2])
    }

    @Test
    fun problemsAreTheEditorDiagnosticsInsideTheContextObject() {
        val schema = nodeSchema.replace("\"properties\": {\"cluster\"", "\"additionalProperties\": false, \"properties\": {\"cluster\"")
        val documentText = "{\"cluster\": {\"node\": {\"enabled\": \"yes\", \"extra\": 1}}, \"stray\": true}"
        val document = KsonTooling.parse(documentText)
        val diagnostics = KsonTooling.validateDocument(document, KsonTooling.parse(schema))
        val node = KsonTooling.getInstanceContext(document, KsonTooling.parse(schema), "/cluster/node", 16000)
        val inside = diagnostics.filter { it.range.startLine == 0 && it.range.startColumn >= 21 && it.range.endColumn <= 51 }
        assertEquals(2, inside.size, diagnostics.toString())
        val problems = section(node, "Problems")
        assertEquals("2 in instance_pointer=\"/cluster/node\"; 1 elsewhere in the document:", problems.first())
        assertEquals(inside.map { it.message }.sorted(), problems.drop(1).map { decoded(it.substringAfter("): ")) }.sorted())
        assertTrue(problems.all { it == problems.first() || Regex("^- error at line 1, column \\d+ up to line 1, column \\d+ \\(instance_pointer=.*").matches(it) }, node)
        assertEquals(problems, section(context(schema, documentText, "/cluster/node/enabled"), "Problems"))
        val root = section(context(schema, documentText, ""), "Problems")
        assertEquals("${diagnostics.size} in instance_pointer=\"\":", root.first())
        assertTrue(root.any { it.endsWith("(instance_pointer=\"\"): \"Additional property 'stray' is not allowed. Allowed properties: cluster\"") }, root.joinToString("\n"))
        val syntax = context(nodeSchema, "{\"cluster\": {\"node\": {\"enabled\": }}}", "/cluster/node")
        assertTrue(section(syntax, "Problems").drop(1).any { it.startsWith("- error at line 1, column ") && it.contains(" up to line 1, column ") }, syntax)
    }

    @Test
    fun aProblemGivesItsOwnMessageWithoutTheListingsThatExplainIt() {
        val schema = """{"properties": {"shape": {"oneOf": [{"required": ["radius"]}, {"required": ["side"]}]}}}"""
        val document = """{"shape": {}}"""
        val related = KsonTooling.validateDocument(KsonTooling.parse(document), KsonTooling.parse(schema)).single().relatedInformation
        assertEquals(3, related.size, related.toString())
        assertEquals(listOf("1 in instance_pointer=\"/shape\":", "- error at line 1, column 11 up to line 1, column 13 " +
            "(instance_pointer=\"/shape\"): \"Value must match exactly one of the specified schemas\""), section(context(schema, document, "/shape"), "Problems"))
    }

    @Test
    fun eachProblemGivesTheSeverityRangeAndMessageOfADiagnosticTheEditorShows() {
        val schema = KsonTooling.parse(nodeSchema.replace("\"properties\": {\"cluster\"", "\"additionalProperties\": false, \"properties\": {\"cluster\""))
        val problem = Regex("^- (error|warning) at line (\\d+), column (\\d+) up to line (\\d+), column (\\d+) \\(instance_pointer=\"[^\"]*\"\\): (.*)$")
        val compared = listOf(
            "{\n  \"cluster\": {\n    \"node\": {\"enabled\": [true,\n false], \"extra\": 1}\n  },\n  \"stray\": true\n}\n",
            "{\n  \"cluster\": {\n    \"node\": {\"enabled\": true,\n      \"payload\": {}}\n  },\n  \"broken\": \n}\n",
        ).flatMap { text ->
            val document = KsonTooling.parse(text)
            val diagnostics = KsonTooling.validateDocument(document, schema)
            val reported = section(KsonTooling.getInstanceContext(document, schema, "", 16000), "Problems").drop(1).map { line ->
                val groups = assertNotNull(problem.matchEntire(line), line).groupValues
                val severity = if (groups[1] == "error") DiagnosticSeverity.ERROR else DiagnosticSeverity.WARNING
                Triple(decoded(groups[6]), severity, Range(groups[2].toInt() - 1, groups[3].toInt() - 1, groups[4].toInt() - 1, groups[5].toInt() - 1))
            }
            val shown = diagnostics.sortedWith(compareBy({ it.range.startLine }, { it.range.startColumn }))
            assertEquals(shown.map { Triple(it.message, it.severity, it.range) }, reported, text)
            diagnostics
        }
        assertEquals(setOf(DiagnosticSeverity.ERROR, DiagnosticSeverity.WARNING), compared.map { it.severity }.toSet(), compared.toString())
        assertTrue(compared.any { it.range.endLine > it.range.startLine }, compared.toString())
    }

    @Test
    fun boundsAndRarerSchemaShapesAreStatedExplicitly() {
        val keys = (1..25).joinToString(",") { "\"k$it\": $it" }
        val problems = section(context("""{"type": "object", "additionalProperties": false}""", "{$keys}", ""), "Problems")
        assertEquals("25 in instance_pointer=\"\":", problems.first())
        assertEquals("- [5 more in instance_pointer=\"\" omitted]", problems.last())
        assertEquals(22, problems.size)
    }

    @Test
    fun invalidPointersAndLimitsAreErrors() {
        val document = nodeDocument("      \"enabled\": false")
        for ((pointer, message) in listOf(
            "cluster" to "instance_pointer must be empty or start with \"/\".",
            "/cluster/~2" to "instance_pointer has \"~\" not followed by 0 or 1; write ~0 for \"~\" and ~1 for \"/\".",
            "/a~" to "instance_pointer has \"~\" not followed by 0 or 1; write ~0 for \"~\" and ~1 for \"/\".",
            "/" + "a".repeat(4096) to "instance_pointer exceeds 4096 characters.",
        )) assertEquals("Instance context error: $message", context(nodeSchema, document, pointer))
        for (limit in listOf(255, 16001))
            assertEquals("Instance context error: max_bytes must be from 256 to 16000.", context(nodeSchema, document, "", limit))
        val broken = KsonTooling.getInstanceContext(KsonTooling.parse(document), KsonTooling.parse("{ properties: { broken: } }"), "", 8000)
        assertEquals("Instance context error: attached schema has syntax errors; no report is given for a partial schema.", broken)
        val unpaired = KsonTooling.getInstanceContext(KsonTooling.parse("{}"), KsonTooling.parse("{\"properties\": {\"\\ud800\": {}}}"), "", 8000)
        assertEquals("Instance context error: attached schema contains unpaired UTF-16 Unicode that cannot be transported as UTF-8.", unpaired)
        assertEquals("instance_pointer=\"/cluster\": absent; the document has no value.", context(nodeSchema, "", "/cluster").lines()[1])
    }

    @Test
    fun aValueTooLongToShowWholeIsCutWithANoticeBelowTheHeader() {
        val text = context(nodeSchema, "{\"cluster\": {\"node\": {\"enabled\": \"${"v".repeat(100)}\"}}}", "/cluster/node/enabled", 8000)
        assertEquals(listOf(
            "instance_pointer=\"/cluster/node/enabled\": string \"${"v".repeat(60)}\"… at line 1, column 35.",
            "Applies now: schema_pointer=\"/definitions/Node/properties/enabled\".",
            "Excerpts marked … were cut to fit and are not valid JSON; max_bytes=16000 allows longer ones.",
        ), text.lines().subList(1, 4))
    }

    @Test
    fun linesPastMaxBytesAreDroppedWholeWithANotice() {
        val schema = """{"type": "object", "additionalProperties": false}"""
        val document = (1..25).joinToString(",", "{", "}") { "\"k$it\": $it" }
        val full = context(schema, document, "")
        val capped = context(schema, document, "", 600)
        assertTrue(capped.encodeToByteArray().size <= 600, capped)
        val kept = capped.lines().dropLast(1)
        assertEquals(full.lines().take(kept.size), kept)
        assertEquals("[Truncated at max_bytes=600: ${full.lines().size - kept.size} more lines omitted, starting in section \"Problems\"; " +
            "raise max_bytes (at most 16000).]", capped.lines().last())
    }

    @Test
    fun askingForTheReportChangesNoAnswerOfHoverCompletionOrDiagnostics() {
        val schema = KsonTooling.parse(nodeSchema)
        val document = KsonTooling.parse(nodeDocument("      \"enabled\": true"))
        val before = Triple(KsonTooling.getSchemaInfoAtLocation(document, schema, 3, 8), KsonTooling.getCompletionsAtLocation(document, schema, 3, 6).map { it.label },
            KsonTooling.validateDocument(document, schema))
        KsonTooling.getInstanceContext(document, schema, "", 16000)
        assertEquals(before, Triple(KsonTooling.getSchemaInfoAtLocation(document, schema, 3, 8), KsonTooling.getCompletionsAtLocation(document, schema, 3, 6).map { it.label },
            KsonTooling.validateDocument(document, schema)))
        assertEquals(listOf("Missing required properties: payload"), before.third.map { it.message })
    }

}
