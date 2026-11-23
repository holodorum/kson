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

    /** The path from the root to the governing object of [chain]: P steps into a property, I into the second item of an array. */
    private val spine = "PPIPPIPP"

    /** A schema whose governing object sits [depth] spine steps below the root, each step a `$ref` to a definition, and a document reaching it. */
    private fun chain(depth: Int): Triple<String, String, String> {
        val governing = """"type":"object","required":["flag"],"properties":{"flag":{"type":"boolean"},"keep":{"type":"object"},"payload":{}},""" +
            """"additionalProperties":false,"if":{"properties":{"flag":{"const":true}}},""" +
            """"then":{"required":["payload"],"properties":{"payload":{"$REF":"#/definitions/Target"}}},"else":{"properties":{"payload":false}}"""
        fun next(step: Int) = "\"$REF\":\"#/definitions/D${step + 1}\""
        fun level(step: Int) = if (spine[step] == 'P') """"type":"object","properties":{"p$step":{${next(step)}}}""" else """"type":"array","items":{${next(step)}}"""
        val definitions = (1..depth).map { step -> "\"D$step\":{${if (step == depth) governing else level(step)}}" } +
            """"Target":{"type":"object","required":["size"],"properties":{"size":{"type":"integer"}}}"""
        val schema = "{${if (depth == 0) governing else level(0)},\"definitions\":{${definitions.joinToString(",")}}}"
        var value = """{"flag":false,"keep":{}}"""
        for (step in depth - 1 downTo 0) value = if (spine[step] == 'P') """{"p$step":$value,"other$step":$step}""" else "[$value,$value]"
        val pointer = (0 until depth).joinToString("") { step -> if (spine[step] == 'P') "/p$step" else "/1" }
        return Triple(schema, value, pointer)
    }

    @Test
    fun oneCallAtTheFlagReturnsTheGoverningRuleAtEveryDepth() {
        for (depth in listOf(0, 2, 4, 8)) {
            val (schema, document, governing) = chain(depth)
            val owner = if (depth == 0) "" else "/definitions/D$depth"
            val text = context(schema, document, "$governing/flag")
            for (expected in listOf(
                "C1: if schema_pointer=\"$owner/if\" on instance_pointer=\"$governing\" does not hold now, so else applies.",
                "  Guard: {\"properties\":{\"flag\":{\"const\":true}}}",
                "  It holds when instance_pointer=\"$governing/flag\" is true or absent (now false).",
                "  Then requires \"payload\": schema_pointer=\"$owner/then/properties/payload\" → schema_pointer=\"/definitions/Target\": {\"type\":\"object\",\"required\":[\"size\"],\"properties\":{\"size\":{\"type\":\"integer\"}}}",
                "Applies now: schema_pointer=\"$owner/properties/flag\".",
            )) assertTrue(text.lines().contains(expected), "depth $depth: $expected\n$text")
        }
    }

    @Test
    fun aPathThatDoesNotExistYetContinuesThroughTheSchemaFromItsDeepestExistingValue() {
        val document = nodeDocument("      \"enabled\": false")
        val payload = context(nodeSchema, document, "/cluster/node/payload")
        assertEquals(listOf(
            "instance_pointer=\"/cluster/node/payload\": absent; the deepest existing value is instance_pointer=\"/cluster/node\", object with 1 key at line 3, column 13.",
            "Applies now: schema_pointer=\"/definitions/Node/properties/payload\", schema_pointer=\"/definitions/Node/else/properties/payload\".",
        ), payload.lines().subList(1, 3))
        assertTrue(payload.lines().contains("C1: if schema_pointer=\"/definitions/Node/if\" on instance_pointer=\"/cluster/node\" does not hold now, so else applies."), payload)
        assertTrue(section(payload, "Problems").contains("None in instance_pointer=\"/cluster/node\"."), payload)
        val deeper = context(nodeSchema, document, "/cluster/node/payload/size")
        assertTrue(deeper.lines()[1].startsWith("instance_pointer=\"/cluster/node/payload/size\": absent; the deepest existing value is instance_pointer=\"/cluster/node\""), deeper)
        assertTrue(section(deeper, "Conditions").first().startsWith("C1: if schema_pointer=\"/definitions/Node/if\" on instance_pointer=\"/cluster/node\" does not hold now"), deeper)
        val missingObject = context(nodeSchema, "{\"cluster\": {}}", "/cluster/node")
        assertEquals("Applies now: schema_pointer=\"/definitions/Node\"; candidates: schema_pointer=\"/definitions/Node/then\", " +
            "schema_pointer=\"/definitions/Node/else\".", missingObject.lines()[2])
        assertTrue(missingObject.lines().contains("C1: if schema_pointer=\"/definitions/Node/if\" on instance_pointer=\"/cluster/node\" is undetermined now " +
            "(instance_pointer=\"/cluster/node\" does not exist yet), so then and else are both candidates."), missingObject)
        val beyondScalar = context(nodeSchema, document, "/cluster/node/enabled/x")
        assertTrue(beyondScalar.lines()[1].endsWith("instance_pointer=\"/cluster/node/enabled\", boolean false at line 4, column 18, which has no keys or items."), beyondScalar)
        assertEquals("Applies now: no schema reaches this location.", beyondScalar.lines()[2])
    }

    @Test
    fun guardsThatHoldFailOrAreUndeterminedSayWhyAndWhatTheyTest() {
        val holds = context(nodeSchema, nodeDocument("      \"enabled\": true"), "/cluster/node")
        assertTrue(holds.lines().contains("C1: if schema_pointer=\"/definitions/Node/if\" on instance_pointer=\"/cluster/node\" holds now, so then applies."), holds)
        assertTrue(holds.lines().contains("  It holds when instance_pointer=\"/cluster/node/enabled\" is true or absent (now true)."), holds)
        assertEquals(listOf("1 in instance_pointer=\"/cluster/node\":",
            "- error at line 3, column 13 up to line 3, column 18 (instance_pointer=\"/cluster/node\"): \"Missing required properties: payload\""),
            section(holds, "Problems"))
        val fails = context(nodeSchema, nodeDocument("      \"enabled\": false"), "/cluster/node")
        assertTrue(fails.lines().contains("C1: if schema_pointer=\"/definitions/Node/if\" on instance_pointer=\"/cluster/node\" does not hold now, so else applies."), fails)
        val absent = context(nodeSchema, nodeDocument(""), "/cluster/node")
        assertTrue(absent.lines().contains("C1: if schema_pointer=\"/definitions/Node/if\" on instance_pointer=\"/cluster/node\" holds now under Draft 7 validation, " +
            "because instance_pointer=\"/cluster/node/enabled\" is absent and an absent key meets \"properties\"; then applies, so its required keys are problems " +
            "while missing. The editor treats then and else as not yet chosen."), absent)
        assertTrue(absent.lines().contains("  It holds when instance_pointer=\"/cluster/node/enabled\" is true or absent (now absent)."), absent)
        val unparsed = context("""{"if": {"anyOf": [{"required": ["a"]}, {"required": ["b"]}]}, "then": {"required": ["c"]}}""", "{}", "")
        assertTrue(unparsed.lines().contains("  The guard is shown as written; its conditions are not broken down further."), unparsed)
        val noSchema = context("""{"if": {"$REF": "#/definitions/Missing"}, "then": {"required": ["c"]}}""", "{}", "")
        assertTrue(noSchema.lines().contains("C1: if schema_pointer=\"/if\" on instance_pointer=\"\" is undetermined now " +
            "(its guard cannot be evaluated against the current values), so then is a candidate."), noSchema)
    }

    /** [nodeSchema] with a guard that also requires the key it tests, so that the editor waits for that key */
    private val requiringNodeSchema = nodeSchema.replace(
        "\"if\": {\"properties\": {\"enabled\": {\"const\": true}}}",
        "\"if\": {\"properties\": {\"enabled\": {\"const\": true}}, \"required\": [\"enabled\"]}")

    @Test
    fun whenATestedKeyIsAbsentValidationDecidesTheGuardAndEverySectionAgrees() {
        val missing = "- error at line 3, column 13 up to line 3, column 18 (instance_pointer=\"/cluster/node\"): \"Missing required properties: "
        // a guard that only tests the key's value holds under validation while the key is absent, and the editor waits for it
        val holds = context(nodeSchema, nodeDocument(""), "/cluster/node")
        assertEquals("Applies now: schema_pointer=\"/definitions/Node\", schema_pointer=\"/definitions/Node/then\".", holds.lines()[2])
        assertTrue(holds.lines().contains("C1: if schema_pointer=\"/definitions/Node/if\" on instance_pointer=\"/cluster/node\" holds now under Draft 7 validation, " +
            "because instance_pointer=\"/cluster/node/enabled\" is absent and an absent key meets \"properties\"; then applies, so its required keys are problems " +
            "while missing. The editor treats then and else as not yet chosen."), holds)
        assertEquals(listOf("2 in instance_pointer=\"/cluster/node\":", missing + "enabled\"", missing + "payload\""), section(holds, "Problems"))

        // a guard that requires the key fails validation while the key is absent, and the editor keeps then open for it
        val fails = context(requiringNodeSchema, nodeDocument(""), "/cluster/node")
        assertEquals("Applies now: schema_pointer=\"/definitions/Node\", schema_pointer=\"/definitions/Node/else\".", fails.lines()[2])
        assertEquals(listOf("1 in instance_pointer=\"/cluster/node\":", missing + "enabled\""), section(fails, "Problems"))
        assertEquals(listOf(
            "C1: if schema_pointer=\"/definitions/Node/if\" on instance_pointer=\"/cluster/node\" does not hold now under Draft 7 validation, " +
                "because instance_pointer=\"/cluster/node/enabled\" is absent and the guard requires it; else applies. " +
                "The editor treats then and else as not yet chosen.",
            "  Guard: {\"properties\":{\"enabled\":{\"const\":true}},\"required\":[\"enabled\"]}",
            "  It holds when instance_pointer=\"/cluster/node/enabled\" is true (now absent).",
        ), section(fails, "Conditions").take(3))

        val requiredOnly = """{"type": "object", "properties": {"flag": {"type": "boolean"}}, "if": {"properties": {"flag": {"const": true}}}, "then": {"required": ["payload"]}}"""
        val vacuous = context(requiredOnly, "{}", "")
        assertTrue(vacuous.lines().contains("C1: if schema_pointer=\"/if\" on instance_pointer=\"\" holds now under Draft 7 validation, because instance_pointer=\"/flag\" " +
            "is absent and an absent key meets \"properties\"; then applies, so its required keys are problems while missing. The editor treats then and else as not yet chosen."), vacuous)
        assertEquals(listOf("1 in instance_pointer=\"\":", "- error at line 1, column 1 up to line 1, column 3 (instance_pointer=\"\"): \"Missing required properties: payload\""),
            section(vacuous, "Problems"))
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
    fun conditionsNameTheDraftThatValidatesThem() {
        assertEquals(listOf(
            "C1: if schema_pointer=\"/$DEFS/Base/if\" on instance_pointer=\"/node\" does not hold now under Draft 2020-12 validation, " +
                "because instance_pointer=\"/node/mode\" is absent and the guard requires it; it has no else. The editor treats then and else as not yet chosen.",
            "  Guard: {\"properties\":{\"mode\":{\"const\":\"a\"}},\"required\":[\"mode\"]}",
            "  It holds when instance_pointer=\"/node/mode\" is \"a\" (now absent).",
            "  Then schema_pointer=\"/$DEFS/Base/then\" (when the guard holds): {\"required\":[\"extra\"],\"properties\":{\"extra\":{\"$REF\":\"#/$DEFS/Extra\",\"minLength\":1}}}",
            "  Then requires \"extra\": schema_pointer=\"/$DEFS/Base/then/properties/extra\": {\"$REF\":\"#/$DEFS/Extra\",\"minLength\":1}",
            "  Where \"#/$DEFS/Extra\" is schema_pointer=\"/$DEFS/Extra\": {\"type\":\"string\"}",
        ), section(context(refBesideKeywordsSchema, """{"node": {}}""", "/node"), "Conditions"))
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
    fun dependenciesAreConditionalRulesOnTheirObject() {
        val schema = """{"type": "object", "properties": {"card": {"type": "string"}, "billing": {"type": "string"}, "mode": {}},
            "dependencies": {"card": ["billing"], "mode": {"required": ["card"]}}}"""
        val text = context(schema, """{"card": "x"}""", "")
        assertEquals(listOf(
            "D1: dependency schema_pointer=\"/dependencies/card\" on instance_pointer=\"\": key \"card\" is present now, so it applies.",
            "  When \"card\" is present: requires \"billing\".",
            "D2: dependency schema_pointer=\"/dependencies/mode\" on instance_pointer=\"\": key \"mode\" is absent now, so it does not apply.",
            "  When \"mode\" is present: schema_pointer=\"/dependencies/mode\": {\"required\":[\"card\"]}",
        ), section(text, "Conditions"))
        assertTrue(section(context(schema, """{"card": "x"}""", "/billing"), "Conditions").first().startsWith("D1: dependency schema_pointer=\"/dependencies/card\""))
    }

    @Test
    fun referencesInsideShownBranchesAreExpandedOnceAndCyclesEnd() {
        val schema = """
            {"type": "object", "properties": {"on": {"type": "boolean"}},
             "if": {"properties": {"on": {"const": true}}},
             "then": {"properties": {"a": {"$REF": "#/definitions/A"}, "loop": {"$REF": "#/definitions/C"}}},
             "definitions": {"A": {"properties": {"b": {"$REF": "#/definitions/B"}, "again": {"$REF": "#/definitions/B"}}}, "B": {"enum": [1]},
                             "C": {"properties": {"c": {"$REF": "#/definitions/C"}}}, "Missing": {"$REF": "#/definitions/Nowhere"}}}
        """.trimIndent()
        val conditions = section(context(schema, """{"on": false}""", ""), "Conditions")
        assertEquals(listOf(
            "  Where \"#/definitions/A\" is schema_pointer=\"/definitions/A\": {\"properties\":{\"b\":{\"$REF\":\"#/definitions/B\"},\"again\":{\"$REF\":\"#/definitions/B\"}}}",
            "  Where \"#/definitions/C\" is schema_pointer=\"/definitions/C\": {\"properties\":{\"c\":{\"$REF\":\"#/definitions/C\"}}}",
            "  Where \"#/definitions/B\" is schema_pointer=\"/definitions/B\": {\"enum\":[1]}",
        ), conditions.filter { it.startsWith("  Where ") })
        val missing = section(context("""{"if": {"required": ["on"]}, "then": {"properties": {"m": {"$REF": "#/definitions/Missing"}}}}""", "{}", ""), "Conditions")
        assertEquals(listOf("  Where \"#/definitions/Missing\" does not resolve in the attached schema."), missing.filter { it.startsWith("  Where ") })
        val cycle = """{"properties": {"m": {"$REF": "#/definitions/Loop"}}, "if": {"required": ["on"]}, "then": {"properties": {"n": {"$REF": "#/definitions/Loop"}}},
            "definitions": {"Loop": {"$REF": "#/definitions/Loop"}}}"""
        assertEquals(listOf("  Where \"#/definitions/Loop\" leads into a cycle of references, which names no schema."),
            section(context(cycle, "{}", ""), "Conditions").filter { it.startsWith("  Where ") })
    }

    @Test
    fun boundsAndRarerSchemaShapesAreStatedExplicitly() {
        val guards = (1..10).joinToString(",") { """{"if": {"properties": {"k$it": {"const": true}}}, "then": {"required": ["v$it"]}}""" }
        val many = section(context("""{"allOf": [$guards]}""", "{}", ""), "Conditions")
        assertEquals((1..8).map { "C$it" }, many.filter { it.startsWith("C") }.map { it.substringBefore(":") })
        assertEquals("[2 more conditional rules omitted]", many.last())
        val nested = context("""{"properties": {"on": {"type": "boolean"}, "mode": {}}, "if": {"properties": {"on": {"const": true}}},
            "then": {"allOf": [{"if": {"properties": {"mode": {"const": "x"}}}, "then": {"required": ["detail"]}}]}}""", """{"on": false}""", "")
        assertTrue(nested.lines().contains("C2: if schema_pointer=\"/then/allOf/0/if\" on instance_pointer=\"\" is not evaluated, as it sits under C1 then, which does not apply now."), nested)
        val references = (1..8).joinToString(",") { "\"r$it\": {\"$REF\": \"#/definitions/R$it\"}" }
        val targets = (1..8).joinToString(",") { "\"R$it\": {\"const\": $it}" }
        val required = (1..18).joinToString(",") { "\"q$it\"" }
        val wide = section(context("""{"if": {"required": ["on"]}, "then": {"required": [$required], "properties": {$references}}, "definitions": {$targets}}""", "{}", ""), "Conditions")
        assertEquals(16, wide.count { it.startsWith("  Then requires ") }, wide.joinToString("\n"))
        assertTrue(wide.contains("  [2 more keys then requires are not listed]"), wide.joinToString("\n"))
        assertEquals(6, wide.count { it.startsWith("  Where ") }, wide.joinToString("\n"))
        assertEquals("  [Further references are not expanded here]", wide.last())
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
