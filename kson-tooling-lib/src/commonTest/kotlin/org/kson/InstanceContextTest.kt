package org.kson

import org.kson.tooling.CompletionKind
import org.kson.tooling.DiagnosticSeverity
import org.kson.tooling.KsonTooling
import org.kson.tooling.Range
import org.kson.value.KsonBoolean
import org.kson.value.KsonList
import org.kson.value.KsonObject
import org.kson.value.KsonString
import org.kson.value.KsonValue
import org.kson.value.navigation.json_pointer.JsonPointer
import org.kson.walker.KsonValueWalker
import org.kson.walker.TreePointer
import org.kson.walker.navigate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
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

    /** The decoded value of every `<label>="…"` token, in order. */
    private fun tokens(label: String, text: String): List<String> =
        Regex("$label=(\"(?:\\\\.|[^\"\\\\])*\")").findAll(text).map { decoded(it.groupValues[1]) }.toList()

    private fun lines(text: String, prefix: String): List<String> = text.lines().filter { it.startsWith(prefix) }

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

    private val payloadExcerpt = """{"type":"object","required":["size"],"properties":{"size":{"type":"integer","minimum":1}},"additionalProperties":false}"""

    @Test
    fun aFlagBehindAReferenceChainShowsTheConditionItDecidesAndItsValues() {
        assertEquals("""
            # Instance context
            instance_pointer="/cluster/node/enabled": boolean false at line 4, column 18.
            Applies now: schema_pointer="/definitions/Node/properties/enabled".
            ## Problems
            None in instance_pointer="/cluster/node".
            ## Conditions
            C1: if schema_pointer="/definitions/Node/if" on instance_pointer="/cluster/node" does not hold now, so else applies.
              Guard: {"properties":{"enabled":{"const":true}}}
              It holds when instance_pointer="/cluster/node/enabled" is true or absent (now false).
              Then schema_pointer="/definitions/Node/then" (when the guard holds): {"required":["payload"],"properties":{"payload":{"$REF":"#/definitions/Payload"}}}
              Then requires "payload": schema_pointer="/definitions/Node/then/properties/payload" → schema_pointer="/definitions/Payload": $payloadExcerpt
              Else schema_pointer="/definitions/Node/else" (when the guard fails): {"properties":{"payload":false}}
            ## Allowed here (JSON insert text)
            Now:
            true — schema_pointer="/definitions/Node/properties/enabled"
            false — schema_pointer="/definitions/Node/properties/enabled"
            ## Schemas at this location
            Applies now: schema_pointer="/definitions/Node/properties/enabled": {"type":"boolean"}
        """.trimIndent(), context(nodeSchema, nodeDocument("      \"enabled\": false"), "/cluster/node/enabled"))
    }

    @Test
    fun theGoverningObjectListsItsKeysAndWhatTheInactiveBranchWouldRequire() {
        val text = context(nodeSchema, nodeDocument("      \"enabled\": false"), "/cluster/node")
        assertEquals(listOf(
            "# Instance context",
            "instance_pointer=\"/cluster/node\": object with 1 key at line 3, column 13.",
            "Applies now: schema_pointer=\"/definitions/Node\", schema_pointer=\"/definitions/Node/else\".",
        ), text.lines().take(3))
        assertEquals(listOf(
            "Now:",
            "\"enabled\" — present, required; schema_pointer=\"/definitions/Node/properties/enabled\": {\"type\":\"boolean\"}",
            "\"payload\" — absent, not allowed (false at schema_pointer=\"/definitions/Node/else/properties/payload\"); schema_pointer=\"/definitions/Node/properties/payload\": {}",
            "Other keys: not allowed (additionalProperties false at schema_pointer=\"/definitions/Node/additionalProperties\").",
            "Under C1 then (the guard does not hold now):",
            "\"payload\" — required; schema_pointer=\"/definitions/Node/then/properties/payload\" → schema_pointer=\"/definitions/Payload\": $payloadExcerpt",
        ), section(text, "Allowed here (JSON insert text)"))
        val schemas = section(text, "Schemas at this location")
        assertEquals(3, schemas.size, text)
        assertTrue(schemas[0].startsWith("Applies now: schema_pointer=\"/definitions/Cluster/properties/node\" → schema_pointer=\"/definitions/Node\": {\"type\":\"object\""), text)
        assertEquals("Applies now (C1 else): schema_pointer=\"/definitions/Node/else\": {\"properties\":{\"payload\":false}}", schemas[1])
        assertTrue(schemas[2].startsWith("Not applying (C1 then: the guard does not hold): schema_pointer=\"/definitions/Node/then\": "), text)
        assertEquals(listOf("None on present paths below this location."), section(text, "Conditional rules below this location"))
        assertEquals(1, lines(text, "C1: if schema_pointer=\"/definitions/Node/if\" on instance_pointer=\"/cluster/node\" does not hold now").size, text)
    }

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
    fun aRootCallListsTheConditionalRulesOnPresentPathsWithTheirInstancePointers() {
        for (depth in listOf(2, 4, 8)) {
            val (schema, document, governing) = chain(depth)
            val listing = section(context(schema, document, ""), "Conditional rules below this location")
            val copies = 1 shl spine.take(depth).count { it == 'I' }
            assertEquals(copies, listing.size, listing.joinToString("\n"))
            assertTrue(listing.contains("- instance_pointer=\"$governing\": if schema_pointer=\"/definitions/D$depth/if\" does not hold now; " +
                "guard {\"properties\":{\"flag\":{\"const\":true}}}; then requires \"payload\"."), listing.joinToString("\n"))
        }
        val schema = """
            {"type": "object", "properties": {"a": {"$REF": "#/definitions/G"}, "list": {"type": "array", "items": {"$REF": "#/definitions/G"}}},
             "if": {"required": ["mode"]}, "then": {"required": ["a"]},
             "definitions": {"G": {"type": "object", "properties": {"on": {"type": "boolean"}, "x": {}},
                                   "if": {"properties": {"on": {"const": true}}, "required": ["on"]}, "then": {"required": ["x"]}}}}
        """.trimIndent()
        val text = context(schema, """{"a": {"on": true, "x": 1}, "list": [{"on": false}, {}]}""", "")
        val guard = "guard {\"properties\":{\"on\":{\"const\":true}},\"required\":[\"on\"]}; then requires \"x\"."
        assertEquals(listOf(
            "- instance_pointer=\"/a\": if schema_pointer=\"/definitions/G/if\" holds now; $guard",
            "- instance_pointer=\"/list/0\": if schema_pointer=\"/definitions/G/if\" does not hold now; $guard",
            "- instance_pointer=\"/list/1\": if schema_pointer=\"/definitions/G/if\" does not hold now under Draft 7 validation while " +
                "instance_pointer=\"/list/1/on\" is absent (the editor treats then and else as not yet chosen); $guard",
        ), section(text, "Conditional rules below this location"))
        assertTrue(text.lines().contains("C1: if schema_pointer=\"/if\" on instance_pointer=\"\" does not hold now under Draft 7 validation, " +
            "because instance_pointer=\"/mode\" is absent and the guard requires it; it has no else. The editor treats then and else as not yet chosen."), text)
        assertTrue(text.lines().contains("  It holds when instance_pointer=\"/mode\" is present (now absent)."), text)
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
        assertEquals(listOf(
            "Now:",
            "Nothing: schema_pointer=\"/definitions/Node/else/properties/payload\" is false.",
            "Under C1 then (the guard does not hold now):",
            "\"size\" — required; schema_pointer=\"/definitions/Payload/properties/size\": {\"type\":\"integer\",\"minimum\":1}",
            "Other keys: not allowed (additionalProperties false at schema_pointer=\"/definitions/Payload/additionalProperties\").",
        ), section(payload, "Allowed here (JSON insert text)"))
        assertTrue(section(payload, "Problems").contains("None in instance_pointer=\"/cluster/node\"."), payload)
        val deeper = context(nodeSchema, document, "/cluster/node/payload/size")
        assertTrue(deeper.lines()[1].startsWith("instance_pointer=\"/cluster/node/payload/size\": absent; the deepest existing value is instance_pointer=\"/cluster/node\""), deeper)
        assertTrue(section(deeper, "Conditions").first().startsWith("C1: if schema_pointer=\"/definitions/Node/if\" on instance_pointer=\"/cluster/node\" does not hold now"), deeper)
        assertTrue(section(deeper, "Schemas at this location").contains(
            "Not applying (C1 then: the guard does not hold): schema_pointer=\"/definitions/Payload/properties/size\": {\"type\":\"integer\",\"minimum\":1}"), deeper)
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
        assertTrue(section(holds, "Allowed here (JSON insert text)").contains(
            "\"payload\" — absent, required; schema_pointer=\"/definitions/Node/properties/payload\": {}; schema_pointer=\"/definitions/Node/then/properties/payload\" → schema_pointer=\"/definitions/Payload\": $payloadExcerpt"), holds)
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

    /** A discriminated payload: its schema is one of two alternatives, and a conjunct picks the first. */
    private val discriminatorSchema = """
        {
          "type": "object",
          "properties": {"governing": {"$REF": "#/definitions/G"}},
          "definitions": {
            "G": {
              "type": "object", "required": ["flag"], "additionalProperties": false,
              "properties": {"flag": {"type": "boolean"}, "payload": {}},
              "if": {"properties": {"flag": {"const": true}}},
              "then": {"required": ["payload"], "properties": {"payload": {"$REF": "#/definitions/T"}}},
              "else": {"properties": {"payload": false}}
            },
            "T": {"allOf": [
              {"oneOf": [
                {"type": "object", "additionalProperties": false, "properties": {"kind": {"const": "x"}, "x": {"type": "integer"}}, "required": ["kind", "x"]},
                {"type": "object", "additionalProperties": false, "properties": {"kind": {"const": "y"}, "y": {"type": "integer"}}, "required": ["kind", "y"]}
              ]},
              {"properties": {"kind": {"const": "x"}}}
            ]}
          }
        }
    """.trimIndent()

    /** The lines of each alternative of the discriminator, under [heading] and the alternative's own state. */
    private fun discriminatorOptions(heading: String, state: String): List<String> {
        val options = "of schema_pointer=\"/definitions/T/allOf/0/oneOf\" on instance_pointer=\"/governing/payload\""
        return listOf("x" to 0, "y" to 1).flatMap { (kind, index) -> listOf(
            "Under ${heading}oneOf option ${index + 1} $options ($state):",
            "\"kind\" — required; schema_pointer=\"/definitions/T/allOf/0/oneOf/$index/properties/kind\": {\"const\":\"$kind\"}",
            "\"$kind\" — required; schema_pointer=\"/definitions/T/allOf/0/oneOf/$index/properties/$kind\": {\"type\":\"integer\"}",
            "Other keys: not allowed (additionalProperties false at schema_pointer=\"/definitions/T/allOf/0/oneOf/$index/additionalProperties\").",
        ) }
    }

    /** An else whose payload is any of two alternatives, each closed to the other's key. */
    private val anyOfElseSchema = """
        {
          "type": "object",
          "properties": {"governing": {"$REF": "#/definitions/G"}},
          "definitions": {
            "G": {
              "type": "object", "required": ["flag"],
              "properties": {"flag": {"type": "boolean"}, "payload": {}},
              "if": {"properties": {"flag": {"const": true}}},
              "then": {"properties": {"payload": false}},
              "else": {"properties": {"payload": {"anyOf": [
                {"type": "object", "additionalProperties": false, "properties": {"a": {"type": "integer"}}, "required": ["a"]},
                {"type": "object", "additionalProperties": false, "properties": {"b": {"type": "integer"}}, "required": ["b"]}
              ]}}}
            }
          }
        }
    """.trimIndent()

    /** The lines of each alternative of [anyOfElseSchema]'s payload, under [heading] and the alternative's own state. */
    private fun anyOfElseOptions(heading: String, state: String): List<String> {
        val options = "of schema_pointer=\"/definitions/G/else/properties/payload/anyOf\" on instance_pointer=\"/governing/payload\""
        return listOf("a", "b").mapIndexed { index, key -> listOf(
            "Under ${heading}anyOf option ${index + 1} $options ($state):",
            "\"$key\" — required; schema_pointer=\"/definitions/G/else/properties/payload/anyOf/$index/properties/$key\": {\"type\":\"integer\"}",
            "Other keys: not allowed (additionalProperties false at schema_pointer=\"/definitions/G/else/properties/payload/anyOf/$index/additionalProperties\").",
        ) }.flatten()
    }

    @Test
    fun alternativesUnderABranchThatDoesNotApplyOrIsUndeterminedAreListedPerAlternative() {
        val conjunct = "\"kind\" — declared; schema_pointer=\"/definitions/T/allOf/1/properties/kind\": {\"const\":\"x\"}"
        val before = section(context(discriminatorSchema, """{"governing": {"flag": false}}""", "/governing/payload"), "Allowed here (JSON insert text)")
        assertEquals(listOf("Now:", "Nothing: schema_pointer=\"/definitions/G/else/properties/payload\" is false.",
            "Under C1 then (the guard does not hold now):", conjunct) +
            discriminatorOptions("C1 then (the guard does not hold now) and ", "one of 2 options"), before)
        assertEquals(before, section(context(discriminatorSchema, """{"governing": {"flag": false, "payload": {"kind": "x", "x": 1}}}""", "/governing/payload"),
            "Allowed here (JSON insert text)"))
        val noValues = "Values: not listed by the schema; see the schemas below."
        val undetermined = section(context(discriminatorSchema, "{}", "/governing/payload"), "Allowed here (JSON insert text)")
        assertEquals(listOf("Now:", noValues, "Under C1 then (undetermined now):", conjunct) +
            discriminatorOptions("C1 then (undetermined now) and ", "one of 2 open options") +
            listOf("Under C1 else (undetermined now):", "Nothing: schema_pointer=\"/definitions/G/else/properties/payload\" is false."), undetermined)
        val after = section(context(discriminatorSchema, """{"governing": {"flag": true}}""", "/governing/payload"), "Allowed here (JSON insert text)")
        assertEquals(listOf("Now:", "\"kind\" — absent; schema_pointer=\"/definitions/T/allOf/1/properties/kind\": {\"const\":\"x\"}",
            "Other keys: allowed by these schemas; the open branches below may restrict them.") +
            discriminatorOptions("", "one of 2 open options") +
            listOf("Under C1 else (the guard holds now):", "Nothing: schema_pointer=\"/definitions/G/else/properties/payload\" is false."), after)
        val thenFalse = "Nothing: schema_pointer=\"/definitions/G/then/properties/payload\" is false."
        val elseNotApplying = section(context(anyOfElseSchema, """{"governing": {"flag": true}}""", "/governing/payload"), "Allowed here (JSON insert text)")
        assertEquals(listOf("Now:", thenFalse, "Under C1 else (the guard holds now):", noValues) +
            anyOfElseOptions("C1 else (the guard holds now) and ", "one of 2 options"), elseNotApplying)
        val elseUndetermined = section(context(anyOfElseSchema, "{}", "/governing/payload"), "Allowed here (JSON insert text)")
        assertEquals(listOf("Now:", noValues, "Under C1 then (undetermined now):", thenFalse, "Under C1 else (undetermined now):", noValues) +
            anyOfElseOptions("C1 else (undetermined now) and ", "one of 2 open options"), elseUndetermined)
        val elseApplying = section(context(anyOfElseSchema, """{"governing": {"flag": false}}""", "/governing/payload"), "Allowed here (JSON insert text)")
        assertEquals(listOf("Now:", noValues, "Under C1 then (the guard does not hold now):", thenFalse) + anyOfElseOptions("", "one of 2 open options"), elseApplying)
        for (lines in listOf(before, undetermined, after, elseNotApplying, elseUndetermined, elseApplying)) {
            assertTrue(lines.none { it.contains("required") && it.contains("not allowed (") }, lines.joinToString("\n"))
        }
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
        assertEquals(listOf(
            "Now:",
            "\"enabled\" — absent, required; schema_pointer=\"/definitions/Node/properties/enabled\": {\"type\":\"boolean\"}",
            "\"payload\" — absent, required; schema_pointer=\"/definitions/Node/properties/payload\": {}; " +
                "schema_pointer=\"/definitions/Node/then/properties/payload\" → schema_pointer=\"/definitions/Payload\": $payloadExcerpt",
            "Other keys: not allowed (additionalProperties false at schema_pointer=\"/definitions/Node/additionalProperties\").",
            "Under C1 else (the guard holds now; the editor keeps it open):",
            "\"payload\" — not allowed (false at schema_pointer=\"/definitions/Node/else/properties/payload\")",
        ), section(holds, "Allowed here (JSON insert text)"))
        val holdsSchemas = section(holds, "Schemas at this location")
        assertTrue(holdsSchemas[1].startsWith("Applies now (C1 then): schema_pointer=\"/definitions/Node/then\": "), holds)
        assertEquals("Not applying (C1 else: the guard holds; the editor keeps it open): schema_pointer=\"/definitions/Node/else\": {\"properties\":{\"payload\":false}}", holdsSchemas[2])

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
        assertEquals(listOf(
            "Now:",
            "\"enabled\" — absent, required; schema_pointer=\"/definitions/Node/properties/enabled\": {\"type\":\"boolean\"}",
            "\"payload\" — absent, not allowed (false at schema_pointer=\"/definitions/Node/else/properties/payload\"); " +
                "schema_pointer=\"/definitions/Node/properties/payload\": {}",
            "Other keys: not allowed (additionalProperties false at schema_pointer=\"/definitions/Node/additionalProperties\").",
            "Under C1 then (the guard does not hold now; the editor keeps it open):",
            "\"payload\" — required; schema_pointer=\"/definitions/Node/then/properties/payload\" → schema_pointer=\"/definitions/Payload\": $payloadExcerpt",
        ), section(fails, "Allowed here (JSON insert text)"))
        val failsSchemas = section(fails, "Schemas at this location")
        assertEquals("Applies now (C1 else): schema_pointer=\"/definitions/Node/else\": {\"properties\":{\"payload\":false}}", failsSchemas[1])
        assertTrue(failsSchemas[2].startsWith("Not applying (C1 then: the guard does not hold; the editor keeps it open): schema_pointer=\"/definitions/Node/then\": "), fails)

        val requiredOnly = """{"type": "object", "properties": {"flag": {"type": "boolean"}}, "if": {"properties": {"flag": {"const": true}}}, "then": {"required": ["payload"]}}"""
        val vacuous = context(requiredOnly, "{}", "")
        assertTrue(vacuous.lines().contains("C1: if schema_pointer=\"/if\" on instance_pointer=\"\" holds now under Draft 7 validation, because instance_pointer=\"/flag\" " +
            "is absent and an absent key meets \"properties\"; then applies, so its required keys are problems while missing. The editor treats then and else as not yet chosen."), vacuous)
        assertEquals(listOf("Now:", "\"flag\" — absent; schema_pointer=\"/properties/flag\": {\"type\":\"boolean\"}", "\"payload\" — absent, required", "Other keys: allowed."),
            section(vacuous, "Allowed here (JSON insert text)"))
        assertEquals(listOf("1 in instance_pointer=\"\":", "- error at line 1, column 1 up to line 1, column 3 (instance_pointer=\"\"): \"Missing required properties: payload\""),
            section(vacuous, "Problems"))
        assertEquals(listOf("Now:", "\"flag\" — present; schema_pointer=\"/properties/flag\": {\"type\":\"boolean\"}", "Other keys: allowed.",
            "Under C1 then (the guard does not hold now):", "\"payload\" — required"), section(context(requiredOnly, """{"flag": false}""", ""), "Allowed here (JSON insert text)"))
        val listed = context("""{"type": "object", "properties": {"items": {"type": "array", "items": {"$REF": "#/definitions/G"}}},
            "definitions": {"G": {"type": "object", "properties": {"flag": {"type": "boolean"}}, "if": {"properties": {"flag": {"const": true}}}, "then": {"required": ["payload"]}}}}""",
            """{"items": [{}]}""", "")
        assertEquals(listOf("- instance_pointer=\"/items/0\": if schema_pointer=\"/definitions/G/if\" holds now under Draft 7 validation while instance_pointer=\"/items/0/flag\" " +
            "is absent (the editor treats then and else as not yet chosen); guard {\"properties\":{\"flag\":{\"const\":true}}}; then requires \"payload\"."),
            section(listed, "Conditional rules below this location"))
    }

    @Test
    fun cutExcerptsAreFlaggedWithHowToSeeMore() {
        val long = "d".repeat(3000)
        val medium = "m".repeat(1500)
        val schema = """{"properties": {"a": {"type": "string", "description": "$long"}, "b": {"type": "string", "description": "$medium"}, "c": {"type": "string"}}}"""
        val legend = "Excerpts marked … were cut to fit and are not valid JSON"
        assertEquals("$legend; max_bytes=16000 allows longer ones.", context(schema, "{}", "/a", 8000).lines()[3])
        assertEquals("$legend.", context(schema, "{}", "/a", 16000).lines()[3])
        assertTrue(context(schema, "{}", "/b", 8000).lines()[3].startsWith(legend))
        val wholeAtLargest = context(schema, "{}", "/b", 16000)
        assertFalse(wholeAtLargest.contains(legend), wholeAtLargest)
        assertTrue(wholeAtLargest.contains("\"description\":\"$medium\"}"), wholeAtLargest)
        assertEquals("## Problems", context(schema, "{}", "/c", 8000).lines()[3])
    }

    @Test
    fun oneOfOptionsAndAllOfMembersAreScopedAndNarrowedByTheDocument() {
        val schema = """
            {"type": "object", "properties": {"shape": {"$REF": "#/definitions/Shape"}},
             "definitions": {"Shape": {"allOf": [{"required": ["kind"]}, {"oneOf": [
                {"properties": {"kind": {"const": "circle"}, "radius": {"type": "number"}}, "required": ["radius"]},
                {"properties": {"kind": {"const": "square"}, "side": {"type": "number"}}, "required": ["side"]}]}]}}}
        """.trimIndent()
        val text = context(schema, """{"shape": {"kind": "circle"}}""", "/shape")
        val options = "of schema_pointer=\"/definitions/Shape/allOf/1/oneOf\" on instance_pointer=\"/shape\""
        assertEquals(listOf(
            "Applies now: schema_pointer=\"/properties/shape\" → schema_pointer=\"/definitions/Shape\": {\"allOf\":[{\"required\":[\"kind\"]},{\"oneOf\":[{\"properties\":{\"kind\":{\"const\":\"circle\"},\"radius\":{\"type\":\"number\"}},\"required\":[\"radius\"]},{\"properties\":{\"kind\":{\"const\":\"square\"},\"side\":{\"type\":\"number\"}},\"required\":[\"side\"]}]}]}",
            "Applies now: schema_pointer=\"/definitions/Shape/allOf/0\": {\"required\":[\"kind\"]}",
            "Applies now: schema_pointer=\"/definitions/Shape/allOf/1\": {\"oneOf\":[{\"properties\":{\"kind\":{\"const\":\"circle\"},\"radius\":{\"type\":\"number\"}},\"required\":[\"radius\"]},{\"properties\":{\"kind\":{\"const\":\"square\"},\"side\":{\"type\":\"number\"}},\"required\":[\"side\"]}]}",
            "Applies now (oneOf option 1 $options): schema_pointer=\"/definitions/Shape/allOf/1/oneOf/0\": {\"properties\":{\"kind\":{\"const\":\"circle\"},\"radius\":{\"type\":\"number\"}},\"required\":[\"radius\"]}",
            "Not applying (oneOf option 2 $options: ruled out by the document): schema_pointer=\"/definitions/Shape/allOf/1/oneOf/1\": {\"properties\":{\"kind\":{\"const\":\"square\"},\"side\":{\"type\":\"number\"}},\"required\":[\"side\"]}",
        ), section(text, "Schemas at this location"))
        assertEquals(listOf(
            "Now:",
            "\"kind\" — present, required; schema_pointer=\"/definitions/Shape/allOf/1/oneOf/0/properties/kind\": {\"const\":\"circle\"}",
            "\"radius\" — absent, required; schema_pointer=\"/definitions/Shape/allOf/1/oneOf/0/properties/radius\": {\"type\":\"number\"}",
            "Other keys: allowed.",
            "Under oneOf option 2 $options (ruled out now):",
            "\"kind\" — declared; schema_pointer=\"/definitions/Shape/allOf/1/oneOf/1/properties/kind\": {\"const\":\"square\"}",
            "\"side\" — required; schema_pointer=\"/definitions/Shape/allOf/1/oneOf/1/properties/side\": {\"type\":\"number\"}",
        ), section(text, "Allowed here (JSON insert text)"))
        val kind = context(schema, """{"shape": {"kind": "circle"}}""", "/shape/kind")
        assertEquals(listOf("Now:", "\"circle\" — schema_pointer=\"/definitions/Shape/allOf/1/oneOf/0/properties/kind\"",
            "Under oneOf option 2 $options (ruled out now):", "\"square\" — schema_pointer=\"/definitions/Shape/allOf/1/oneOf/1/properties/kind\""),
            section(kind, "Allowed here (JSON insert text)"))
        val open = context(schema, """{"shape": {}}""", "/shape/kind")
        assertEquals(listOf("Now:", "Nothing applies here regardless of the branches below.",
            "Under oneOf option 1 $options (one of 2 open options):", "\"circle\" — schema_pointer=\"/definitions/Shape/allOf/1/oneOf/0/properties/kind\"",
            "Under oneOf option 2 $options (one of 2 open options):", "\"square\" — schema_pointer=\"/definitions/Shape/allOf/1/oneOf/1/properties/kind\""),
            section(open, "Allowed here (JSON insert text)"))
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
        assertTrue(section(item, "Schemas at this location").first().startsWith("Applies now: schema_pointer=\"/properties/list/items\" → schema_pointer=\"/definitions/Item\": "), item)
        val next = context(schema, document, "/list/-")
        assertEquals("instance_pointer=\"/list/-\" (read as instance_pointer=\"/list/1\"): absent; the deepest existing value is instance_pointer=\"/list\", array with 1 item at line 1, column 10.", next.lines()[1])
        assertTrue(section(next, "Allowed here (JSON insert text)").contains(
            "\"name\" — absent, required; schema_pointer=\"/definitions/Item/properties/name\": {\"type\":\"string\"}"), next)
        assertEquals("Applies now: schema_pointer=\"/definitions/Item\".", context(schema, document, "/list/5").lines()[2])
        val second = context(schema, document, "/pair/1")
        assertEquals("Applies now: schema_pointer=\"/properties/pair/items/1\".", second.lines()[2])
        assertEquals(listOf("Now:", "1 — schema_pointer=\"/properties/pair/items/1\"", "2 — schema_pointer=\"/properties/pair/items/1\""), section(second, "Allowed here (JSON insert text)"))
        assertEquals(listOf("Now:", "Nothing: schema_pointer=\"/properties/pair/additionalItems\" is false."), section(context(schema, document, "/pair/2"), "Allowed here (JSON insert text)"))
        assertTrue(section(context(schema, document, "/list"), "Allowed here (JSON insert text)").contains(
            "Items: schema_pointer=\"/properties/list/items\" → schema_pointer=\"/definitions/Item\": {\"type\":\"object\",\"properties\":{\"name\":{\"type\":\"string\"},\"mode\":{\"enum\":[\"a\",\"b\"]}},\"required\":[\"name\"]}"))
        assertEquals(listOf("Now:", "\"a\" — schema_pointer=\"/definitions/Item/properties/mode\"", "\"b\" — schema_pointer=\"/definitions/Item/properties/mode\""),
            section(context(schema, document, "/list/0/mode"), "Allowed here (JSON insert text)"))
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
        assertEquals(listOf(
            "Now:",
            "\"mode\" — present, required; schema_pointer=\"/properties/node/properties/mode\": {\"enum\":[\"a\",\"b\"]}",
            "\"id\" — absent, required; schema_pointer=\"/$DEFS/Base/properties/id\": {\"type\":\"integer\"}",
            "\"extra\" — absent, required; schema_pointer=\"/$DEFS/Base/then/properties/extra\": {\"$REF\":\"#/$DEFS/Extra\",\"minLength\":1}",
            "Other keys: allowed.",
        ), section(text, "Allowed here (JSON insert text)"))
        assertEquals(listOf(
            "Applies now: schema_pointer=\"/properties/node\"",
            "Applies now: schema_pointer=\"/$DEFS/Base\"",
            "Applies now (C1 then): schema_pointer=\"/$DEFS/Base/then\"",
        ), section(text, "Schemas at this location").map { it.substringBefore(": {") })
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
        assertTrue(section(context(schema, "{}", "/s"), "Schemas at this location").single().startsWith(
            "Applies now: schema_pointer=\"/properties/s\" → schema_pointer unavailable (not in the attached schema: \"http://json-schema.org/draft-07/schema#\"): {"))
    }

    @Test
    fun insertTextIsValidJsonForEveryKeyAndValue() {
        val schema = """
            {"type": "object", "properties": {
              "choice": {"enum": [1, "1", true, "true", null, "null", {"a": 1}, [1, 2], "雪🚀", "a\"b\\c", "tab\there", 2.5e3]},
              "quote\"key": {"type": "string"}, "雪": {"const": "x"}, "🚀/~": {"type": "boolean"}}}
        """.trimIndent()
        val values = section(context(schema, "{}", "/choice"), "Allowed here (JSON insert text)").drop(1)
        val enum = ((KsonTooling.parse(schema).ksonValue as KsonObject).propertyLookup["properties"] as KsonObject).propertyLookup["choice"]
            .let { (it as KsonObject).propertyLookup["enum"] as KsonList }
        assertEquals(enum.elements.size, values.size, values.joinToString("\n"))
        for ((line, expected) in values.zip(enum.elements)) {
            val insert = line.substringBefore(" — schema_pointer=\"/properties/choice\"")
            assertEquals(expected, KsonTooling.parse(insert).ksonValue, line)
            assertFalse(insert.contains(' ') && !insert.startsWith("\""), line)
        }
        assertEquals(listOf("1", "\"1\"", "true", "\"true\"", "null", "\"null\"", "{\"a\":1}", "[1,2]", "\"雪🚀\"", "\"a\\\"b\\\\c\"", "\"tab\\there\"", "2.5e3"),
            values.map { it.substringBefore(" — ") })
        val keys = section(context(schema, "{}", ""), "Allowed here (JSON insert text)")
        assertTrue(keys.contains("\"quote\\\"key\" — absent; schema_pointer=\"/properties/quote\\\"key\": {\"type\":\"string\"}"), keys.joinToString("\n"))
        assertTrue(keys.contains("\"雪\" — absent; schema_pointer=\"/properties/雪\": {\"const\":\"x\"}"), keys.joinToString("\n"))
        assertTrue(keys.contains("\"🚀/~\" — absent; schema_pointer=\"/properties/🚀~1~0\": {\"type\":\"boolean\"}"), keys.joinToString("\n"))
        val escaped = context(schema, "{}", "/quote\"key")
        assertTrue(escaped.lines()[1].startsWith("instance_pointer=\"/quote\\\"key\": absent;"), escaped)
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
        assertEquals(2, related.size, "a line for each branch: $related")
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
        assertTrue(section(text, "Allowed here (JSON insert text)").contains(
            "\"billing\" — absent, required when \"card\" is present; schema_pointer=\"/properties/billing\": {\"type\":\"string\"}"), text)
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
        val unresolved = context("""{"properties": {"x": {"$REF": "https://example.invalid/s.json"}}}""", "{}", "/x")
        assertTrue(section(unresolved, "Schemas at this location").contains(
            "Applies now: schema_pointer=\"/properties/x\" → unresolved reference \"https://example.invalid/s.json\"; its constraints are unavailable."), unresolved)
        val cycle = """{"properties": {"m": {"$REF": "#/definitions/Loop"}}, "if": {"required": ["on"]}, "then": {"properties": {"n": {"$REF": "#/definitions/Loop"}}},
            "definitions": {"Loop": {"$REF": "#/definitions/Loop"}}}"""
        assertEquals(listOf("  Where \"#/definitions/Loop\" leads into a cycle of references, which names no schema."),
            section(context(cycle, "{}", ""), "Conditions").filter { it.startsWith("  Where ") })
        assertTrue(section(context(cycle, "{}", "/m"), "Schemas at this location").contains(
            "Applies now: schema_pointer=\"/properties/m\" → reference cycle at \"#/definitions/Loop\"; its constraints are unavailable."))
    }

    @Test
    fun byteCapsDropWholeLinesWithAnExplicitNoticeAndNeverSplitPointers() {
        val document = nodeDocument("      \"enabled\": false")
        val full = context(nodeSchema, document, "/cluster/node")
        val fullBytes = full.encodeToByteArray().size
        val notice = Regex("^\\[Truncated at max_bytes=(\\d+): (\\d+) more lines omitted, starting in section \"([^\"]*)\"; raise max_bytes \\(at most 16000\\)\\.\\]$")
        assertTrue(fullBytes > 2000, full)
        for (limit in 256..fullBytes + 40 step 37) {
            val text = context(nodeSchema, document, "/cluster/node", limit)
            assertTrue(text.encodeToByteArray().size <= limit, "limit $limit: ${text.encodeToByteArray().size}")
            if (limit >= fullBytes) {
                assertEquals(full, text)
                continue
            }
            val kept = text.lines()
            val match = assertNotNull(notice.matchEntire(kept.last()), text)
            assertEquals(limit.toString(), match.groupValues[1])
            assertEquals(full.lines().take(kept.size - 1), kept.dropLast(1))
            assertEquals(full.lines().size - kept.size + 1, match.groupValues[2].toInt())
            val headingOfFirstOmitted = full.lines().take(kept.size).last { it.startsWith("#") }
            assertEquals(headingOfFirstOmitted.trimStart('#', ' '), match.groupValues[3])
            for (label in listOf("schema_pointer", "instance_pointer")) {
                assertEquals(Regex("$label=\"").findAll(text).count(), tokens(label, text).size, "limit $limit: a cut $label")
            }
        }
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
        assertEquals(listOf("Under C1 then (the guard does not hold now) and C2 then (when its guard holds):", "\"detail\" — required"),
            section(nested, "Allowed here (JSON insert text)").takeLast(2))
        val open = section(context("""{"type": "object", "properties": {"a": {"type": "string"}}, "patternProperties": {"^x-": {"type": "boolean"}},
            "additionalProperties": {"type": "integer"}}""", "{}", ""), "Allowed here (JSON insert text)")
        assertEquals(listOf("Now:", "\"a\" — absent; schema_pointer=\"/properties/a\": {\"type\":\"string\"}",
            "Keys matching \"^x-\": schema_pointer=\"/patternProperties/^x-\": {\"type\":\"boolean\"}",
            "Other keys: schema_pointer=\"/additionalProperties\": {\"type\":\"integer\"}"), open)
        assertEquals(listOf("Now:", "Values: none satisfies all of these schemas together."),
            section(context("""{"properties": {"c": {"allOf": [{"enum": ["a", "b"]}, {"enum": ["c"]}]}}}""", "{}", "/c"), "Allowed here (JSON insert text)"))
        assertEquals(listOf("Now:", "Item 0: schema_pointer=\"/properties/pair/items/0\": {\"type\":\"string\"}",
            "Item 1: schema_pointer=\"/properties/pair/items/1\": {\"enum\":[1,2]}", "Items after 1: schema_pointer=\"/properties/pair/additionalItems\": false"),
            section(context("""{"properties": {"pair": {"type": "array", "items": [{"type": "string"}, {"enum": [1, 2]}], "additionalItems": false}}}""", """{"pair": []}""", "/pair"),
                "Allowed here (JSON insert text)"))
        val items = (1..40).joinToString(",") { """{"on": true}""" }
        val listing = section(context("""{"type": "object", "properties": {"list": {"type": "array", "items": {"properties": {"on": {}},
            "if": {"properties": {"on": {"const": true}}}, "then": {"required": ["x"]}}}}}""", """{"list": [$items]}""", ""), "Conditional rules below this location")
        assertEquals(33, listing.size, listing.joinToString("\n"))
        assertEquals("[8 more conditional rules below omitted]", listing.last())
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

    /** The pointers a schema line gives for its own schema, after any scope in parentheses and before its excerpt. */
    private fun ownPointers(line: String): List<String> {
        val afterStatus = if (line.startsWith("Applies now: ") || line.startsWith("Candidate: ")) line.substringAfter(": ") else line.substringAfter("): ")
        return tokens("schema_pointer", afterStatus.substringBefore("\": ") + "\"")
    }

    /** The source ranges of the schemas a report says apply now or may apply, each read past its `$ref`s. */
    private fun applyingOrOpen(report: String, schemaRoot: KsonValue): Map<Range, KsonValue> =
        section(report, "Schemas at this location").filter { it.startsWith("Applies now") || it.startsWith("Candidate") }.associate { line ->
            val schema = assertNotNull(KsonValueWalker.navigate(schemaRoot, TreePointer(JsonPointer(ownPointers(line).last()))), line)
            with(schema.location) { Range(start.line, start.column, end.line, end.column) } to schema
        }

    @Test
    fun atEveryKeyTheSchemasThatApplyAgreeWithGoToDefinition() {
        val shapes = """
            {"type": "object", "properties": {"shape": {"$REF": "#/definitions/Shape"}},
             "definitions": {"Shape": {"allOf": [{"required": ["kind"]}, {"oneOf": [
                {"properties": {"kind": {"const": "circle"}, "radius": {"type": "number"}}, "required": ["radius"]},
                {"properties": {"kind": {"const": "square"}, "side": {"type": "number"}}, "required": ["side"]}]}]}}}
        """.trimIndent()
        val cases = listOf(nodeSchema to nodeDocument("      \"enabled\": true,\n      \"payload\": {\"size\": 2}"), shapes to "{\"shape\": {\"kind\": \"circle\", \"radius\": 2}}") +
            listOf(2, 8).map { chain(it).let { (schema, document, _) -> schema to document } }
        var compared = 0
        for ((schemaText, documentText) in cases) {
            val schema = KsonTooling.parse(schemaText)
            val document = KsonTooling.parse(documentText)
            val keys = Regex("\"([A-Za-z0-9_]+)\"\\s*:").findAll(documentText)
            for (key in keys) {
                val offset = key.range.first + 1
                val line = documentText.take(offset).count { it == '\n' }
                val column = offset - documentText.take(offset).lastIndexOf('\n') - 1
                val definitions = KsonTooling.getSchemaLocationAtLocation(document, schema, line, column).toSet()
                val pointer = KsonTooling.getInstancePointerAtLocation(document, line, column) + "/" + key.groupValues[1]
                val reported = applyingOrOpen(KsonTooling.getInstanceContext(document, schema, pointer, 16000), assertNotNull(schema.ksonValue))
                // go-to-definition leaves out `true` and `false` schemas wherever there is another
                assertEquals(definitions, reported.filterValues { it !is KsonBoolean }.keys.ifEmpty { reported.keys }, pointer)
                compared++
            }
        }
        assertTrue(compared >= 20, "compared $compared keys")
    }

    @Test
    fun theKeysOfAnObjectAgreeWithCompletionThere() {
        for (schemaText in listOf(nodeSchema, requiringNodeSchema)) {
            val schema = KsonTooling.parse(schemaText)
            for ((body, caretLine) in listOf("      \"enabled\": false,\n      " to 4, "      \"enabled\": true,\n      " to 4, "      " to 3)) {
                val text = nodeDocument(body)
                val document = KsonTooling.parse(text)
                val completion = KsonTooling.getCompletionsAtLocation(document, schema, caretLine, 6).filter { it.kind == CompletionKind.PROPERTY }.map { it.label }.toSet()
                val allowed = section(KsonTooling.getInstanceContext(document, schema, "/cluster/node", 16000), "Allowed here (JSON insert text)")
                val offeredNow = allowed.takeWhile { !it.startsWith("Under ") || it.endsWith("(undetermined now):") || it.endsWith("the editor keeps it open):") }
                    .filter { it.startsWith("\"") && (it.contains("\" — absent") || !it.contains(" — present")) }
                    .map { decoded(it.substringBefore(" — ")) }.toSet()
                assertEquals(completion, offeredNow, "$body\n${allowed.joinToString("\n")}")
            }
        }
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
