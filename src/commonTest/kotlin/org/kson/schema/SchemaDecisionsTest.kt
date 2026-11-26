package org.kson.schema

import org.kson.parser.Location
import org.kson.parser.MessageSink
import org.kson.schema.DecisionTestSupport.compile
import org.kson.schema.DecisionTestSupport.condition
import org.kson.schema.DecisionTestSupport.evaluate
import org.kson.schema.DecisionTestSupport.locationOf
import org.kson.schema.DecisionTestSupport.rulesOutBranch
import org.kson.schema.DecisionTestSupport.schema
import org.kson.schema.DecisionTestSupport.value
import org.kson.uri.UriReference
import org.kson.value.KsonObject
import org.kson.value.KsonValue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** What a schema decides about a value, and which union branches and `if` outcomes the value leaves open */
class SchemaDecisionsTest {
    private fun compiled(schema: String): JsonSchema = schema(schema)

    private fun kson(source: String) = value(source)

    private fun compileNode(node: SchemaNode): JsonSchema? = SchemaParser.parseSchemaElement(node, MessageSink())

    /** The open branches of each union step at the root of [schema], by keyword */
    private fun unionsOf(schema: String, document: KsonValue, authoring: Location? = null): Map<String, List<Int>> =
        evaluate(compiled(schema), document, authoring).steps.filterIsInstance<Union>()
            .associate { (if (it.exclusive) "oneOf" else "anyOf") to it.open }

    /** Which of `then` and `else` the root `if` leaves open, `then` unless it fails and `else` unless it holds */
    private fun outcomesOf(schema: String, document: KsonValue): Pair<Boolean, Boolean>? {
        val conditional = evaluate(compiled(schema), document).steps.filterIsInstance<Conditional>().singleOrNull()
            ?: return null
        val decision = conditional.condition.condition
        return (decision != Decision.NO_MATCH) to (decision != Decision.MATCH)
    }

    @Test
    fun inPlaceGivesAllOfMembersAlwaysAndEachUnionAsAChoiceOfItsList() {
        val root = """
            {
              "allOf": [{ "title": "Shape" }],
              "anyOf": [{ "type": "object" }, { "type": "string" }],
              "oneOf": [{ "required": ["kind"] }]
            }
        """.trimIndent()
        // a property still missing rules out no branch
        assertEquals(mapOf("anyOf" to listOf(0), "oneOf" to listOf(0)), unionsOf(root, kson("radius: 3")))
    }

    @Test
    fun inPlaceLeavesOpenTheUnionBranchesTheValueBeingTypedMayStillFit() {
        val root = """
            {
              "oneOf": [
                { "properties": { "kind": { "const": "circle" } } },
                { "properties": { "kind": { "const": "square" } } }
              ]
            }
        """.trimIndent()
        val document = kson("kind: circle")

        assertEquals(mapOf("oneOf" to listOf(0)), unionsOf(root, document))
        assertEquals(mapOf("oneOf" to listOf(0, 1)), unionsOf(root, document, authoring = locationOf("kind", document)))
    }

    @Test
    fun inPlaceGivesAnIfAsAChoiceOfItsConditionWithTheOutcomesTheValueLeavesOpen() {
        val root = """
            {
              "if": { "properties": { "kind": { "const": "circle" } }, "required": ["kind"] },
              "then": { "required": ["radius"] }
            }
        """.trimIndent()

        assertEquals(true to false, outcomesOf(root, kson("kind: circle")))
        assertEquals(false to true, outcomesOf(root, kson("kind: square")))
        assertEquals(true to true, outcomesOf(root, kson("{}")), "a missing discriminator decides nothing")
    }

    @Test
    fun inPlaceDecidesAnIfThroughItsRefAndNamesTheConditionAsRead() {
        val root = $$"""
            {
              "definitions": {
                "isCircle": { "properties": { "kind": { "const": "circle" } }, "required": ["kind"] }
              },
              "if": { "$ref": "#/definitions/isCircle" },
              "else": { "required": ["side"] }
            }
        """.trimIndent()

        assertEquals(false to true, outcomesOf(root, kson("kind: square")))
        assertEquals(true to true, outcomesOf(root, kson("{}")))
    }

    /** An `if` that doesn't compile records no step, so nothing decides between its outcomes */
    @Test
    fun inPlaceLeavesBothOutcomesOpenWhenTheConditionIsNoSchema() {
        val root = $$"""{ "if": { "$ref": "#/definitions/missing" }, "then": { "required": ["radius"] } }"""

        assertNull(outcomesOf(root, kson("kind: square")))
        assertEquals(Decision.MATCH, condition(compiled(root), kson("kind: square")))
    }

    @Test
    fun compileFollowsARef() {
        val schema = compiled(
            $$"""
                '$ref': '#/$defs/count'
                '$defs':
                  count:
                    type: number
            """.trimIndent()
        )

        assertFalse(rulesOutBranch(schema, kson("3")))
        assertTrue(rulesOutBranch(schema, kson("three")))
    }

    @Test
    fun compileReadsRefsUnderTheBaseUriItIsGiven() {
        val root = kson(
            $$"""
                '$ref': '#/$defs/count'
                '$defs':
                  count: {}
            """.trimIndent()
        )
        val indexedDocuments =
            IndexedSchemaDocuments(SchemaDocument(root, UriReference.parse("https://example.org/root")))

        val elsewhere = UriReference.parse("https://example.org/elsewhere")

        assertNotNull(compileNode(indexedDocuments.rootSchema))
        assertNull(compileNode(indexedDocuments.rootSchema.copy(baseUri = elsewhere)))
    }

    @Test
    fun compileAnswersNullForWhatIsNoSchema() {
        assertNull(compile(kson("3")))
        assertNull(compile(kson($$"'$ref': '#/$defs/missing'")))
        assertNull(compile(kson($$"'$ref': '#/$defs/a~2b'")))
    }

    @Test
    fun compileLeavesAMalformedKeywordUnconstraining() {
        val schema = compiled(
            """
                type: 5
                const: circle
            """.trimIndent()
        )

        assertFalse(rulesOutBranch(schema, kson("circle")))
        assertTrue(rulesOutBranch(schema, kson("square")))
    }

    @Test
    fun compileAcceptsBooleanSchemas() {
        assertFalse(rulesOutBranch(compiled("true"), kson("anything")))
        assertTrue(rulesOutBranch(compiled("false"), kson("anything")))
    }

    private val kindCircleRequired = """
        properties:
          kind:
            const: circle
            .
          .
        required:
          - kind
    """.trimIndent()

    @Test
    fun aValueThatFitsLeavesItsBranchOpen() {
        assertFalse(rulesOutBranch(compiled(kindCircleRequired), kson("kind: circle")))
    }

    @Test
    fun whatIsOnlyMissingLeavesItsBranchOpen() {
        assertFalse(rulesOutBranch(compiled(kindCircleRequired), kson("radius: 3")))
    }

    @Test
    fun aPresentValueTheSchemaForbidsRulesItsBranchOut() {
        assertTrue(rulesOutBranch(compiled("type: object"), kson("[1, 2]")))
        assertTrue(rulesOutBranch(compiled("properties: { kind: { const: circle } }"), kson("kind: square")))
        assertTrue(rulesOutBranch(compiled("additionalProperties: false"), kson("radius: 3")))
    }

    @Test
    fun aProblemInsideTheForgivenSpanRulesOutNothing() {
        val schema = compiled(
            """
                properties:
                  kind:
                    const: circle
            """.trimIndent()
        )
        val document = kson("kind: cir")

        assertTrue(rulesOutBranch(schema, document))
        assertFalse(rulesOutBranch(schema, document, authoring = locationOf("kind", document)))
    }

    @Test
    fun aRejectedNameInsideTheForgivenSpanRulesOutNothing() {
        val schema = compiled("additionalProperties: false")
        val document = kson("radius: 3")
        val name = (document as KsonObject).propertyMap.getValue("radius").propName.location

        assertTrue(rulesOutBranch(schema, document))
        assertFalse(rulesOutBranch(schema, document, authoring = name))
    }

    @Test
    fun aProblemOutsideTheForgivenSpanStillRulesItsBranchOut() {
        val schema = compiled(
            """
                properties:
                  kind:
                    const: circle
                    .
                  radius:
                    type: number
            """.trimIndent()
        )
        val document = kson(
            """
                kind: cir
                radius: big
            """.trimIndent()
        )

        assertTrue(rulesOutBranch(schema, document, authoring = locationOf("kind", document)))
    }

    @Test
    fun aValueThatFitsMatchesAsACondition() {
        assertEquals(Decision.MATCH, condition(compiled(kindCircleRequired), kson("kind: circle")))
    }

    @Test
    fun aPresentValueTheSchemaForbidsFailsAsACondition() {
        assertEquals(Decision.NO_MATCH, condition(compiled("type: object"), kson("[1, 2]")))
        assertEquals(
            Decision.NO_MATCH,
            condition(compiled("properties: { kind: { const: circle } }"), kson("kind: square"))
        )
        assertEquals(Decision.NO_MATCH, condition(compiled("additionalProperties: false"), kson("radius: 3")))
    }

    @Test
    fun whatIsOnlyUnfinishedRulesOutNoBranch() {
        val unfinished = listOf(
            "required: [kind]" to "radius: 3",
            "minProperties: 2" to "radius: 3",
            "minItems: 2" to "[1]",
            "minLength: 2" to "a",
            "contains: { const: 1 }" to "[2]",
            "dependencies: { radius: [kind] }" to "radius: 3",
            "not: { type: string }" to "a",
            "oneOf: [true, true]" to "a"
        )

        for ((source, document) in unfinished) {
            val schema = compiled(source)
            val value = kson(document)

            assertFalse(evaluate(schema, value).valid, "$source should reject $document as it stands")
            assertFalse(rulesOutBranch(schema, value), "rulesOutBranch: $source")
        }
    }

    private val pinnedUnion = """
        { oneOf: [
            { properties: { kind: { const: circle }, radius: { type: number } } }
            { properties: { kind: { const: square }, side: { type: number } } }
        ] }
    """.trimIndent()

    @Test
    fun aMistypedPinInANestedUnionRulesOutNothing() {
        assertFalse(rulesOutBranch(compiled(pinnedUnion), kson("kind: circel")))
    }

    @Test
    fun aNestedUnionWhoseBranchesRejectDifferentPropertiesRulesOutNothing() {
        for (keyword in listOf("oneOf", "anyOf")) {
            val schema = compiled(
                """
                    $keyword:
                      - properties:
                          kind:
                            const: circle
                            .
                          .
                        additionalProperties: false

                      - properties:
                          mode:
                            const: fast
                            .
                          .
                        additionalProperties: false
                """.trimIndent()
            )

            assertFalse(rulesOutBranch(schema, kson("{ kind: x, mode: y }")), keyword)
        }
    }

    @Test
    fun aNestedLoneBranchItsPinRejectsRulesOutNothing() {
        val schema = compiled(
            """
                oneOf:
                  - properties:
                      kind:
                        const: circle
            """.trimIndent()
        )

        assertFalse(rulesOutBranch(schema, kson("kind: circel")))
    }

    @Test
    fun whatIsWrongInsideTheBranchANestedUnionSelectsRulesOutNothing() {
        val document = kson(
            """
                kind: circle
                radius: big
            """.trimIndent()
        )

        assertFalse(rulesOutBranch(compiled(pinnedUnion), document))
    }

    @Test
    fun aNestedUnionWhosePinsRemovedBranchesRulesOutNothing() {
        val schema = compiled(
            """
                anyOf:
                  - properties:
                      kind:
                        const: circle
                  - properties:
                      kind:
                        const: square
                  - type: 'null'
            """.trimIndent()
        )

        assertFalse(rulesOutBranch(schema, kson("kind: circel")))
    }

    @Test
    fun aNestedUnionWithNoPinInformationRulesItsBranchOut() {
        val closedShapes = """
            oneOf:
              - additionalProperties: false
                properties:
                  kind:
                    const: circle
                    .
                  radius:
                    type: number

              - additionalProperties: false
                properties:
                  kind:
                    const: square
                    .
                  side:
                    type: number
        """.trimIndent()
        val cases = listOf(
            "oneOf: [{ type: string }, { type: number }]" to "[1, 2]",
            "anyOf: [{ const: A }, { const: B }]" to "C",
            "oneOf: [{ type: string }, { type: number }]" to "kind: circle",
            closedShapes to "radius: big",
            "oneOf: []" to "kind: circle",
            "anyOf: []" to "kind: circle"
        )

        for ((schema, document) in cases) {
            assertTrue(rulesOutBranch(compiled(schema), kson(document)), "$document against $schema")
        }
    }

    @Test
    fun aProblemBesideANestedUnionStillRulesItsBranchOut() {
        val schema = compiled(
            """
                allOf:
                  - properties:
                      name:
                        type: string
                  - $pinnedUnion
            """.trimIndent()
        )
        val document = kson(
            """
                name: 5
                kind: circel
            """.trimIndent()
        )

        assertTrue(rulesOutBranch(schema, document))
    }

    @Test
    fun aNestedUnionsMistakeRulesOutNothingWhereverItIsNested() {
        val shapeWithTypo = "{ kind: circel }"
        val cases = listOf(
            $$"{ '$ref': '#/$defs/Shape', '$defs': { Shape: $$pinnedUnion } }" to shapeWithTypo,
            "allOf: [$pinnedUnion]" to shapeWithTypo,
            "properties: { foo: $pinnedUnion }" to "foo: $shapeWithTypo",
            "patternProperties: { '^f': $pinnedUnion }" to "foo: $shapeWithTypo",
            "additionalProperties: $pinnedUnion" to "foo: $shapeWithTypo",
            "dependencies: { kind: $pinnedUnion }" to shapeWithTypo,
            "items: $pinnedUnion" to "[$shapeWithTypo]",
            "items: [$pinnedUnion]" to "[$shapeWithTypo]",
            "{ items: [], additionalItems: $pinnedUnion }" to "[$shapeWithTypo]",
            "{ if: { maxProperties: 1 }, then: $pinnedUnion }" to shapeWithTypo,
            "{ if: { maxProperties: 0 }, else: $pinnedUnion }" to shapeWithTypo
        )

        for ((schema, document) in cases) {
            assertFalse(rulesOutBranch(compiled(schema), kson(document)), "$document against $schema")
        }
    }

    @Test
    fun aNestedUnionWithNoPinInformationRulesOutNothingInsideTheForgivenSpan() {
        val schema = compiled(
            """
                oneOf:
                  - properties:
                      a:
                        type: number
                        .
                      size:
                        type: number

                  - properties:
                      b:
                        type: number
                        .
                      size:
                        type: number
            """.trimIndent()
        )
        val document = kson(
            """
                a: 1
                size: bi
            """.trimIndent()
        )

        assertTrue(rulesOutBranch(schema, document))
        assertFalse(rulesOutBranch(schema, document, authoring = locationOf("size", document)))
    }

    @Test
    fun compatibilityStopsAfterAnAnyOfBranchAcceptsTheValue() {
        val schema = compiled(
            $$"""
                {
                    anyOf: [true, { properties: { child: { '$ref': '#/$defs/Bad' } } }],
                    '$defs': { Bad: { '$ref': '#/$defs/a~2b' } }
                }
            """.trimIndent()
        )

        assertFalse(rulesOutBranch(schema, kson("child: 1")))
    }

    @Test
    fun compatibilityForgivesDifferentLeafErrorsBeforeAUnionSummarizesThem() {
        val schema = compiled(
            "oneOf: [{ properties: { size: { type: number } } }, { properties: { size: { type: boolean } } }]"
        )
        val document = kson("size: bi")

        assertTrue(rulesOutBranch(schema, document))
        assertFalse(rulesOutBranch(schema, document, authoring = locationOf("size", document)))
    }

    @Test
    fun compatibilityForgivesAValueBeforeAdditionalPropertiesWrapsItsError() {
        val schema = compiled("additionalProperties: { type: number }")
        val document = kson("size: bi")

        assertTrue(rulesOutBranch(schema, document))
        assertFalse(rulesOutBranch(schema, document, authoring = locationOf("size", document)))
    }

    @Test
    fun compatibilityStillRejectsAnUnforgivenLeafInEveryUnionBranch() {
        val schema = compiled(
            """
                oneOf:
                  - properties: { size: { type: number }, count: { type: number } }
                  - properties: { size: { type: boolean }, count: { type: boolean } }
            """.trimIndent()
        )
        val document = kson("{ size: bi, count: bad }")

        assertTrue(rulesOutBranch(schema, document, authoring = locationOf("size", document)))
    }

    private val unionCondition = """
        if: $pinnedUnion
        then:
          properties:
            color:
              const: red
              .
            .
          .
        else:
          properties:
            color:
              const: blue
    """.trimIndent()

    @Test
    fun aMistypedPinInAConditionMakesTheIfFalse() {
        val schema = compiled(unionCondition)

        assertFalse(rulesOutBranch(schema, kson("{ kind: circel, color: blue }")))
        assertTrue(rulesOutBranch(schema, kson("{ kind: circel, color: red }")))
    }

    @Test
    fun whatIsWrongInsideAPinSelectedBranchStillDecidesAnIf() {
        val schema = compiled(unionCondition)

        assertFalse(rulesOutBranch(schema, kson("{ kind: circle, radius: big, color: blue }")))
        assertTrue(rulesOutBranch(schema, kson("{ kind: circle, radius: big, color: red }")))
    }

    @Test
    fun anUndecidedIfKeepsEitherPinCompatibleBranch() {
        val schema = compiled(
            """
                if:
                  required:
                    - trigger
                  .
                then:
                  properties:
                    color:
                      const: red
                      .
                    .
                  .
                else: $pinnedUnion
            """.trimIndent()
        )

        assertFalse(rulesOutBranch(schema, kson("{ kind: circel, color: blue }")))
        assertFalse(rulesOutBranch(schema, kson("{ kind: circel, color: red }")))
    }

    @Test
    fun theBranchesAPinPicksKeepOpenTheOthersThatNothingRulesOut() {
        val root = "oneOf: [{ properties: { kind: { const: circle } } }, { properties: { size: { type: number } } }]"

        assertEquals(mapOf("oneOf" to listOf(0)), unionsOf(root, kson("{ kind: circle, size: big }")))
        assertEquals(mapOf("oneOf" to listOf(0, 1)), unionsOf(root, kson("{ kind: circle, size: 1 }")))
    }

    @Test
    fun aBranchThatDoesNotCompileKeepsItsPositionAndStaysOpen() {
        val root = $$"oneOf: [{ '$ref': '#/missing' }, { type: string }, { type: number }]"
        val union = evaluate(compiled(root), kson("a")).steps.filterIsInstance<Union>().single()

        assertEquals(listOf(0, 1), union.open)
        assertNull(union.branchAt(0))
        assertTrue(assertNotNull(union.branchAt(1)).valid)
        assertFalse(assertNotNull(union.branchAt(2)).valid)
    }
}
