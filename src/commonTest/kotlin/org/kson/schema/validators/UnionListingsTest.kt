package org.kson.schema.validators

import org.kson.parser.Coordinates
import org.kson.parser.Location
import org.kson.parser.LoggedMessage
import org.kson.parser.messages.MessageType.*
import org.kson.schema.JsonSchemaTest
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * A failed `oneOf` or `anyOf` lists its branches in listings that explain one error rather than in errors of their
 * own.  Each listing gives the position of its union's value and names the outer branches it was found in, both in
 * its text and in its related messages, which a reader can point at one by one.
 */
class UnionListingsTest : JsonSchemaTest {
    /** A shape is a circle, square or triangle: each branch pins `kind`, is closed, and has a title */
    private val shapes = $$"""
        {
          "$schema": "http://json-schema.org/draft-07/schema#",
          "type": "object",
          "properties": {
            "shape": {
              "oneOf": [
                { "$ref": "#/$defs/circle" },
                { "$ref": "#/$defs/square" },
                { "$ref": "#/$defs/tri" }
              ]
            }
          },
          "$defs": {
            "circle": {
              "title": "Circle",
              "type": "object",
              "additionalProperties": false,
              "required": ["kind", "radius"],
              "properties": {
                "kind": { "const": "circle" },
                "radius": { "type": "number" }
              }
            },
            "square": {
              "title": "Square",
              "type": "object",
              "additionalProperties": false,
              "required": ["kind", "side"],
              "properties": {
                "kind": { "const": "square" },
                "side": { "type": "number" }
              }
            },
            "tri": {
              "title": "Tri",
              "type": "object",
              "additionalProperties": false,
              "required": ["kind", "base"],
              "properties": {
                "kind": { "const": "tri" },
                "base": { "type": "number" }
              }
            }
          }
        }
    """.trimIndent()

    private fun LoggedMessage.relatedAt() = relatedMessages().map { it.text to it.location.start }

    /** Where in the schema each related message's branch is declared */
    private fun LoggedMessage.relatedInSchema() = relatedMessages().map { it.schemaLocation?.start }

    /** Where in [shapes] the circle, square and tri are declared, which each branch's `$ref` names */
    private val circleSquareAndTri = listOf(Coordinates(13, 14), Coordinates(23, 14), Coordinates(33, 11))

    /** `circel` contradicts every branch's pin, so one error on it explains the whole failure. */
    @Test
    fun testATypoInThePinIsOneErrorWithEveryBranchListedBeneathIt() {
        val errors = assertKsonSchemaErrorAtLocation(
            """
                shape:
                  kind: circel
                  radius: 3
            """.trimIndent(),
            shapes,
            listOf(SCHEMA_ENUM_VALUE_NOT_ALLOWED),
            listOf(Location(Coordinates(1, 8), Coordinates(1, 14), 15, 21))
        )

        assertEquals("Value must be one of: \"circle\", \"square\", \"tri\"", errors[0].message.toString())
        assertEquals(
            "Value matches none of these sub-schemas:\n" +
                "- Circle:\n" +
                "    - Value must be exactly equal to \"circle\" (2:9)\n" +
                "- Square:\n" +
                "    - Value must be exactly equal to \"square\" (2:9)\n" +
                "    - Additional property 'radius' is not allowed. Allowed properties: kind, side (3:3)\n" +
                "    - Missing required properties: side (2:3)\n" +
                "- Tri:\n" +
                "    - Value must be exactly equal to \"tri\" (2:9)\n" +
                "    - Additional property 'radius' is not allowed. Allowed properties: kind, base (3:3)\n" +
                "    - Missing required properties: base (2:3)",
            errors[0].related.single().summary.toString()
        )
        assertEquals(
            listOf(
                "Circle: kind must be \"circle\"" to Coordinates(1, 2),
                "Square: kind must be \"square\"; 'radius' is not allowed; missing side" to Coordinates(1, 2),
                "Tri: kind must be \"tri\"; 'radius' is not allowed; missing base" to Coordinates(1, 2)
            ),
            errors[0].relatedAt()
        )
        assertEquals(circleSquareAndTri, errors[0].relatedInSchema())
    }

    /**
     * `kind: circle` chooses the circle, whose two errors are reported on their own.  The other branches are
     * listed once, beneath the first of them, so a reader sees each branch once.
     */
    @Test
    fun testTheFirstOfSeveralErrorsCarriesTheListing() {
        val errors = assertKsonSchemaErrorAtLocation(
            """
                shape:
                  kind: circle
                  radiuss: 3
            """.trimIndent(),
            shapes,
            listOf(SCHEMA_ADDITIONAL_PROPERTIES_NOT_ALLOWED, SCHEMA_REQUIRED_PROPERTY_MISSING),
            listOf(
                Location(Coordinates(2, 2), Coordinates(2, 9), 24, 31),
                Location(Coordinates(1, 2), Coordinates(1, 7), 9, 14)
            )
        )

        assertEquals(
            "Additional property 'radiuss' is not allowed in Circle. Allowed properties: kind, radius",
            errors[0].message.toString()
        )
        assertEquals("Missing required properties in Circle: radius", errors[1].message.toString())
        assertEquals(
            "Other sub-schemas tried:\n" +
                "- Square:\n" +
                "    - Value must be exactly equal to \"square\" (2:9)\n" +
                "    - Additional property 'radiuss' is not allowed. Allowed properties: kind, side (3:3)\n" +
                "    - Missing required properties: side (2:3)\n" +
                "- Tri:\n" +
                "    - Value must be exactly equal to \"tri\" (2:9)\n" +
                "    - Additional property 'radiuss' is not allowed. Allowed properties: kind, base (3:3)\n" +
                "    - Missing required properties: base (2:3)",
            errors[0].related.single().summary.toString()
        )
        assertEquals(
            listOf(
                "Square: kind must be \"square\"; 'radiuss' is not allowed; missing side" to Coordinates(1, 2),
                "Tri: kind must be \"tri\"; 'radiuss' is not allowed; missing base" to Coordinates(1, 2)
            ),
            errors[0].relatedAt()
        )
        assertEquals(circleSquareAndTri.drop(1), errors[0].relatedInSchema())
        assertListings(errors[1])
    }

    /** `base` is a property only Tri knows, so Tri's own error is reported, and the other branches are a line each */
    @Test
    fun testEachOtherBranchIsOneLineAtWhereItIsDeclared() {
        val errors = assertKsonSchemaErrors("shape: { base: 15 }", shapes, listOf(SCHEMA_REQUIRED_PROPERTY_MISSING))

        assertEquals("Missing required properties in Tri: kind", errors.single().message.toString())
        assertEquals(
            listOf(
                "Circle: 'base' is not allowed; missing kind, radius" to Coordinates(0, 7),
                "Square: 'base' is not allowed; missing kind, side" to Coordinates(0, 7)
            ),
            errors.single().relatedAt()
        )
        assertEquals(circleSquareAndTri.take(2), errors.single().relatedInSchema())
    }

    /**
     * Only a title equal to the branch's label is left out of the summary: other schemas', and under a description,
     * stay.  A branch's line says what is wrong in short, naming the property it is wrong in rather than the schema.
     */
    @Test
    fun testAListingNamesEachBranchOnce() {
        val errors = assertKsonSchemaErrors(
            """
                kind: x
                extra: 1
                size:
                  depth: 2
            """.trimIndent(),
            $$"""
                {
                  "oneOf": [
                    {"title": "Square", "additionalProperties": false, "properties": {"kind": {}, "size": {}}},
                    {"title": "Tri", "description": "pointy", "additionalProperties": false,
                      "properties": {"kind": {}, "size": {}}},
                    {"title": "Box", "properties": {"kind": {},
                      "size": {"title": "Size", "additionalProperties": false, "properties": {"width": {}}}}},
                    {"title": "Ring", "allOf": [{"$ref": "#/definitions/closed"}]}
                  ],
                  "definitions": {
                    "closed": {"title": "Closed", "additionalProperties": false, "properties": {"kind": {}, "size": {}}}
                  }
                }
            """.trimIndent(),
            listOf(SCHEMA_ONE_OF_VALIDATION_FAILED)
        )

        assertEquals(
            "Value matches none of these sub-schemas:\n" +
                "- Square:\n" +
                "    - Additional property 'extra' is not allowed. Allowed properties: kind, size (2:1)\n" +
                "- pointy:\n" +
                "    - Additional property 'extra' is not allowed in Tri. Allowed properties: kind, size (2:1)\n" +
                "- Box:\n" +
                "    - Additional property 'depth' is not allowed in Size. Allowed properties: width (4:3)\n" +
                "- Ring:\n" +
                "    - Additional property 'extra' is not allowed in Closed. Allowed properties: kind, size (2:1)",
            errors[0].related.single().summary.toString()
        )
        assertEquals(
            listOf(
                "Square: 'extra' is not allowed" to Coordinates(0, 0),
                "pointy: 'extra' is not allowed" to Coordinates(0, 0),
                "Box: 'depth' is not allowed in size" to Coordinates(0, 0),
                "Ring: 'extra' is not allowed" to Coordinates(0, 0)
            ),
            errors[0].relatedAt()
        )
    }

    /** Each error both branches log is reported once: without a title where their titles differ. */
    @Test
    fun testBranchesShareAnErrorThatDiffersOnlyByTheirTitles() {
        val errors = assertKsonSchemaErrors(
            """
                extra: 1
                size:
                  depth: 2
            """.trimIndent(),
            $$"""
                {
                  "oneOf": [
                    {"title": "Square", "additionalProperties": false,
                      "properties": {"kind": {"const": "square"}, "size": {"$ref": "#/definitions/size"}}},
                    {"title": "Tri", "additionalProperties": false,
                      "properties": {"kind": {"const": "tri"}, "size": {"$ref": "#/definitions/size"}}}
                  ],
                  "definitions": {
                    "size": {"title": "Size", "additionalProperties": false, "properties": {"width": {}}}
                  }
                }
            """.trimIndent(),
            listOf(SCHEMA_ADDITIONAL_PROPERTIES_NOT_ALLOWED, SCHEMA_ADDITIONAL_PROPERTIES_NOT_ALLOWED)
        )

        assertEquals(
            listOf(
                "Additional property 'depth' is not allowed in Size. Allowed properties: width",
                "Additional property 'extra' is not allowed. Allowed properties: kind, size"
            ),
            errors.map { it.message.toString() }
        )
        errors.forEach { assertListings(it) }
    }

    /** Branches listed by their descriptions share an error that differs only by their titles. */
    @Test
    fun testDescribedBranchesShareAnErrorThatDiffersOnlyByTheirTitles() {
        val errors = assertKsonSchemaErrors(
            "extra: 1",
            """
                {"oneOf": [
                  {"title": "A", "description": "first", "additionalProperties": false,
                    "properties": {"kind": {}, "size": {}}},
                  {"title": "B", "description": "second", "additionalProperties": false,
                    "properties": {"kind": {}, "size": {}}}
                ]}
            """.trimIndent(),
            listOf(SCHEMA_ADDITIONAL_PROPERTIES_NOT_ALLOWED)
        )

        assertEquals(
            "Additional property 'extra' is not allowed. Allowed properties: kind, size",
            errors.single().message.toString()
        )
        assertListings(errors.single())
    }

    /** A branch titled `Size` and one that reaches a schema titled `Size` share an error that keeps that title. */
    @Test
    fun testAnErrorThatReadsTheSameInEachBranchKeepsItsTitle() {
        val errors = assertKsonSchemaErrors(
            "x: 1",
            $$"""
                {
                  "oneOf": [
                    {"title": "Size", "additionalProperties": false, "properties": {"k": {}}},
                    {"title": "Box", "allOf": [{"$ref": "#/definitions/size"}]}
                  ],
                  "definitions": {
                    "size": {"title": "Size", "additionalProperties": false, "properties": {"k": {}}}
                  }
                }
            """.trimIndent(),
            listOf(SCHEMA_ADDITIONAL_PROPERTIES_NOT_ALLOWED)
        )

        assertEquals("Additional property 'x' is not allowed in Size. Allowed properties: k", errors.single().message.toString())
        assertListings(errors.single())
    }

    /** A branch whose two `additionalProperties: false` layers reject `z` lists the error once. */
    @Test
    fun testABranchListsAnErrorItsLayersRepeatOnce() {
        val errors = assertKsonSchemaErrors(
            "z: 1",
            """
                {"oneOf": [
                  {"title": "A", "additionalProperties": false, "properties": {"k": {}},
                    "allOf": [{"additionalProperties": false, "properties": {"k": {}}}]},
                  {"title": "B", "required": ["x"], "properties": {"b": {}}}
                ]}
            """.trimIndent(),
            listOf(SCHEMA_ONE_OF_VALIDATION_FAILED)
        )

        assertEquals(
            "Value matches none of these sub-schemas:\n" +
                "- A:\n" +
                "    - Additional property 'z' is not allowed. Allowed properties: k (1:1)\n" +
                "- B:\n" +
                "    - Missing required properties: x (1:1)",
            errors.single().related.single().summary.toString()
        )
        assertEquals(
            listOf(
                "A: 'z' is not allowed" to Coordinates(0, 0),
                "B: missing x" to Coordinates(0, 0)
            ),
            errors.single().relatedAt()
        )
    }

    /** A `required` error leaves out a title equal to its branch's label, and keeps one under a description. */
    @Test
    fun testAListedRequiredErrorNamesItsBranchOnce() {
        val errors = assertKsonSchemaErrors(
            "{}",
            """
                {"oneOf": [
                  {"title": "Circle", "description": "round", "required": ["radius"]},
                  {"title": "Square", "required": ["side"]}
                ]}
            """.trimIndent(),
            listOf(SCHEMA_ONE_OF_VALIDATION_FAILED)
        )

        assertEquals(
            listOf(
                "round: missing radius" to Coordinates(0, 0),
                "Square: missing side" to Coordinates(0, 0)
            ),
            errors[0].relatedAt()
        )
    }

    /** Titled branches that both lack only `id` share one error without a title. */
    @Test
    fun testTitledBranchesThatLackTheSamePropertyShareOneError() {
        val errors = assertKsonSchemaErrors(
            "name: x",
            """
                {"oneOf": [
                  {"title": "A", "required": ["id"], "properties": {"name": {}, "a": {}}},
                  {"title": "B", "required": ["id"], "properties": {"name": {}, "b": {}}}
                ]}
            """.trimIndent(),
            listOf(SCHEMA_REQUIRED_PROPERTY_MISSING)
        )

        assertEquals("Missing required properties: id", errors.single().message.toString())
        assertListings(errors.single())
    }

    /** Branches listed by their descriptions share the `id` both lack, though each error names its own title. */
    @Test
    fun testDescribedBranchesThatLackTheSamePropertyShareOneError() {
        val errors = assertKsonSchemaErrors(
            "name: x",
            """
                {"oneOf": [
                  {"title": "A", "description": "first", "required": ["id"], "properties": {"name": {}, "a": {}}},
                  {"title": "B", "description": "second", "required": ["id"], "properties": {"name": {}, "b": {}}}
                ]}
            """.trimIndent(),
            listOf(SCHEMA_REQUIRED_PROPERTY_MISSING)
        )

        assertEquals("Missing required properties: id", errors.single().message.toString())
        assertListings(errors.single())
    }

    /** A `kind` one branch requires through a titled base and another requires itself is one shared error. */
    @Test
    fun testAnInheritedAndAnOwnRequiredErrorAreShared() {
        val errors = assertKsonSchemaErrors(
            "{}",
            $$"""
                {
                  "oneOf": [
                    {"title": "Circle", "allOf": [{"$ref": "#/definitions/shape"}]},
                    {"title": "Square", "required": ["kind"]}
                  ],
                  "definitions": {
                    "shape": {"title": "Shape", "required": ["kind"]}
                  }
                }
            """.trimIndent(),
            listOf(SCHEMA_REQUIRED_PROPERTY_MISSING)
        )

        assertEquals("Missing required properties: kind", errors.single().message.toString())
        assertListings(errors.single())
    }

    /** A branch whose own `required` and an `allOf` member's both lack `id` lists it once. */
    @Test
    fun testABranchListsARequiredErrorItsLayersRepeatOnce() {
        val errors = assertKsonSchemaErrors(
            "q: 1",
            """
                {"oneOf": [
                  {"title": "A", "required": ["id"], "allOf": [{"required": ["id"]}], "properties": {"a": {}}},
                  {"title": "B", "required": ["x"], "properties": {"b": {}}}
                ]}
            """.trimIndent(),
            listOf(SCHEMA_ONE_OF_VALIDATION_FAILED)
        )

        assertEquals(
            "Value matches none of these sub-schemas:\n" +
                "- A:\n" +
                "    - Missing required properties: id (1:1)\n" +
                "- B:\n" +
                "    - Missing required properties: x (1:1)",
            errors.single().related.single().summary.toString()
        )
        assertEquals(
            listOf(
                "A: missing id" to Coordinates(0, 0),
                "B: missing x" to Coordinates(0, 0)
            ),
            errors.single().relatedAt()
        )
    }

    /**
     * An empty shape lacks `kind` in every branch and a different property besides in each: its one error names `kind`
     * where a missing property is reported, and lists what each branch lacks.
     */
    @Test
    fun testAnEmptyShapeNamesThePropertyEveryBranchLacks() {
        val errors = assertKsonSchemaErrorAtLocation(
            "shape: {}",
            shapes,
            listOf(SCHEMA_REQUIRED_PROPERTY_MISSING),
            listOf(Location(Coordinates(0, 7), Coordinates(0, 9), 7, 9))
        )

        assertEquals("Missing required properties: kind", errors.single().message.toString())
        assertEquals(
            "Value matches none of these sub-schemas:\n" +
                "- Circle:\n" +
                "    - Missing required properties: kind, radius (1:8)\n" +
                "- Square:\n" +
                "    - Missing required properties: kind, side (1:8)\n" +
                "- Tri:\n" +
                "    - Missing required properties: kind, base (1:8)",
            errors.single().related.single().summary.toString()
        )
        assertEquals(
            listOf(
                "Circle: missing kind, radius" to Coordinates(0, 7),
                "Square: missing kind, side" to Coordinates(0, 7),
                "Tri: missing kind, base" to Coordinates(0, 7)
            ),
            errors.single().relatedAt()
        )
    }

    /** Both branches lack `kind` and `version`, which `oneOf` and `anyOf` name in the first branch's order */
    @Test
    fun testEveryPropertyEachBranchLacksIsNamed() {
        for (keyword in listOf("oneOf", "anyOf")) {
            val errors = assertKsonSchemaErrors(
                "{}",
                """
                    {"$keyword": [
                      {"title": "A", "required": ["kind", "a", "version"]},
                      {"title": "B", "required": ["version", "b", "kind"]}
                    ]}
                """.trimIndent(),
                listOf(SCHEMA_REQUIRED_PROPERTY_MISSING),
                keyword
            )

            assertEquals("Missing required properties: kind, version", errors.single().message.toString(), keyword)
            assertListings(errors.single(), SCHEMA_SUB_SCHEMA_ERRORS)
        }
    }

    /** A union whose own schema requires the `kind` every branch lacks reports it once, explained by the listing */
    @Test
    fun testAPropertyTheUnionsSchemaAndEveryBranchRequireIsOneError() {
        val errors = assertKsonSchemaErrors(
            "{}",
            """
                {"title": "Shape", "required": ["kind"], "oneOf": [
                  {"title": "Circle", "required": ["kind", "radius"]},
                  {"title": "Square", "required": ["kind", "side"]}
                ]}
            """.trimIndent(),
            listOf(SCHEMA_REQUIRED_PROPERTY_MISSING)
        )

        assertEquals("Missing required properties in Shape: kind", errors.single().message.toString())
        assertEquals(
            listOf(
                "Circle: missing kind, radius" to Coordinates(0, 0),
                "Square: missing kind, side" to Coordinates(0, 0)
            ),
            errors.single().relatedAt()
        )
    }

    /** What every branch requires of the value of `size` is not what the union's value lacks, so it is not named */
    @Test
    fun testAPropertyEveryBranchRequiresOfAPropertysValueIsNotNamed() {
        val errors = assertKsonSchemaErrors(
            "size: {}",
            """
                {"oneOf": [
                  {"title": "A", "properties": {"size": {"required": ["width", "depth"]}}},
                  {"title": "B", "properties": {"size": {"required": ["width", "height"]}}}
                ]}
            """.trimIndent(),
            listOf(SCHEMA_ONE_OF_VALIDATION_FAILED)
        )

        assertEquals(
            listOf(
                "A: size lacks width, depth" to Coordinates(0, 0),
                "B: size lacks width, height" to Coordinates(0, 0)
            ),
            errors.single().relatedAt()
        )
    }

    /** A's name with a line break is one property, not `foo` and `bar`, and A's line keeps it whole */
    @Test
    fun testANameWithALineBreakIsOneProperty() {
        val errors = assertKsonSchemaErrors(
            "{}",
            """
                {"oneOf": [
                  {"title": "A", "required": ["foo\nbar", "a"]},
                  {"title": "B", "required": ["foo", "bar"]}
                ]}
            """.trimIndent(),
            listOf(SCHEMA_ONE_OF_VALIDATION_FAILED)
        )

        assertEquals(
            listOf(
                "A: missing foo\nbar, a" to Coordinates(0, 0),
                "B: missing foo, bar" to Coordinates(0, 0)
            ),
            errors.single().relatedAt()
        )
    }

    /** The first branch fails only on the shared error, so it is named at the union's value. */
    @Test
    fun testABranchWithNoOtherErrorIsNamedAtTheUnion() {
        val errors = assertKsonSchemaErrors(
            "description: 99",
            """
                anyOf:
                  - title: Described
                    properties:
                      description:
                        type: string
                        .
                      .

                  - title: Required
                    properties:
                      description:
                        type: string
                        .
                      .
                    required:
                      - required_prop
            """.trimIndent(),
            listOf(SCHEMA_VALUE_TYPE_MISMATCH, SCHEMA_ANY_OF_VALIDATION_FAILED)
        )

        assertListings(errors[0])
        assertEquals(
            listOf(
                "Described: no errors beyond those reported separately" to Coordinates(0, 0),
                "Required: missing required_prop" to Coordinates(0, 0)
            ),
            errors[1].relatedAt()
        )
        assertEquals(listOf(Coordinates(1, 4), Coordinates(8, 4)), errors[1].relatedInSchema())
    }

    /** A branch's own failed union is listed by its no-match error, followed by that union's listing. */
    @Test
    fun testANestedUnionsListingFollowsItsErrorUnderTheOuterBranch() {
        val errors = assertKsonSchemaErrors(
            "z: 1",
            """
                oneOf:
                  - title: P
                    required:
                      - p
                      =

                  - title: Q
                    oneOf:
                      - title: Q1
                        properties:
                          z:
                            type: string

                      - title: Q2
                        properties:
                          z:
                            type: boolean
            """.trimIndent(),
            listOf(SCHEMA_ONE_OF_VALIDATION_FAILED)
        )

        assertEquals(
            listOf(
                "P: missing p" to Coordinates(0, 0),
                "Q: Value must match exactly one of the specified schemas" to Coordinates(0, 0),
                "Q: Q1: Property 'z': Expected one of: string, but got: integer (1:4)" to Coordinates(0, 0),
                "Q: Q2: Property 'z': Expected one of: boolean, but got: integer (1:4)" to Coordinates(0, 0)
            ),
            errors[0].relatedAt()
        )
    }

    /** A nested listing names each of its branches once, after the outer branch it was found in. */
    @Test
    fun testANestedListingNamesEachOfItsBranchesOnce() {
        val errors = assertKsonSchemaErrors(
            "z: 1",
            """
                {"oneOf": [
                  {"title": "P", "required": ["p"]},
                  {"title": "Q", "oneOf": [
                    {"title": "Q1", "additionalProperties": false, "properties": {"a": {}}},
                    {"title": "Q2", "additionalProperties": false, "properties": {"b": {}}}
                  ]}
                ]}
            """.trimIndent(),
            listOf(SCHEMA_ONE_OF_VALIDATION_FAILED)
        )

        assertEquals(
            "Value must match exactly one of the specified schemas\n" +
                "Value matches none of these sub-schemas: (1:1)\n" +
                "- P:\n" +
                "    - Missing required properties: p (1:1)\n" +
                "- Q:\n" +
                "    - Value must match exactly one of the specified schemas (1:1)\n" +
                "      Value matches none of these sub-schemas: (1:1)\n" +
                "      - Q1:\n" +
                "          - Additional property 'z' is not allowed. Allowed properties: a (1:1)\n" +
                "      - Q2:\n" +
                "          - Additional property 'z' is not allowed. Allowed properties: b (1:1)",
            errors[0].fullText()
        )
        assertEquals(
            listOf(
                "P: missing p" to Coordinates(0, 0),
                "Q: Value must match exactly one of the specified schemas" to Coordinates(0, 0),
                "Q: Q1: 'z' is not allowed" to Coordinates(0, 0),
                "Q: Q2: 'z' is not allowed" to Coordinates(0, 0)
            ),
            errors[0].relatedAt()
        )
    }

    /** The union's enum error is the error `properties` reports beside it, which so gains the union's listing. */
    @Test
    fun testAnErrorReportedBesideAUnionGainsItsListing() {
        val errors = assertKsonSchemaErrors(
            "kind: Z",
            """
                properties:
                  kind:
                    enum:
                      - A
                      - B
                    .
                  .
                oneOf:
                  - title: A
                    properties:
                      kind:
                        const: A
                        .
                      .

                  - title: B
                    properties:
                      kind:
                        const: B
            """.trimIndent(),
            listOf(SCHEMA_ENUM_VALUE_NOT_ALLOWED)
        )

        assertEquals(
            listOf(
                "A: kind must be \"A\"" to Coordinates(0, 0),
                "B: kind must be \"B\"" to Coordinates(0, 0)
            ),
            errors[0].relatedAt()
        )
    }

    /**
     * The leading branches X and Y share the enum error on `kind`, which Y explains with its own union's listing: that
     * listing names Y and gives the position of the union's value, apart from the outer union's listing of Z.
     */
    @Test
    fun testAListingFromABranchNamesTheBranchAndItsUnionsValue() {
        val errors = assertKsonSchemaErrors(
            """
                type: x
                spec: {kind: Q}
            """.trimIndent(),
            """
                {"oneOf": [
                  {"title": "X", "required": ["type"], "properties": {"type": {"const": "x"},
                    "spec": {"properties": {"kind": {"enum": ["A", "B"]}}}}},
                  {"title": "Y", "required": ["type"], "properties": {"type": {"const": "x"}, "spec": {"oneOf": [
                    {"title": "A", "properties": {"kind": {"const": "A"}}},
                    {"title": "B", "properties": {"kind": {"const": "B"}}}
                  ]}}},
                  {"title": "Z", "required": ["type", "zz"], "properties": {"type": {"const": "z"}, "zz": {"type": "number"}}}
                ]}
            """.trimIndent(),
            listOf(SCHEMA_ENUM_VALUE_NOT_ALLOWED)
        )

        assertEquals(
            "Value must be one of: \"A\", \"B\"\n" +
                "Y: Value matches none of these sub-schemas: (2:7)\n" +
                "- A:\n" +
                "    - Value must be exactly equal to \"A\" (2:14)\n" +
                "- B:\n" +
                "    - Value must be exactly equal to \"B\" (2:14)\n" +
                "Other sub-schemas tried: (1:1)\n" +
                "- Z:\n" +
                "    - Value must be exactly equal to \"z\" (1:7)\n" +
                "    - Missing required properties: zz (1:1)",
            errors[0].fullText()
        )
        assertEquals(
            listOf(
                "Y: A: kind must be \"A\"" to Coordinates(1, 6),
                "Y: B: kind must be \"B\"" to Coordinates(1, 6),
                "Z: type must be \"z\"; missing zz" to Coordinates(0, 0)
            ),
            errors[0].relatedAt()
        )
    }

    /** Two unions at one value fail with the same no-match error, which keeps both their listings. */
    @Test
    fun testTwoUnionsAtOneValueEachKeepTheirListing() {
        val errors = assertKsonSchemaErrors(
            "x: \"hello\"",
            """
                {"properties": {"x": {"allOf": [
                  {"oneOf": [{"title": "N", "type": "number"}, {"title": "B", "type": "boolean"}]},
                  {"oneOf": [{"title": "N2", "type": "number"}, {"title": "B2", "type": "boolean"}]}
                ]}}}
            """.trimIndent(),
            listOf(SCHEMA_ONE_OF_VALIDATION_FAILED)
        )

        assertEquals(
            "Value must match exactly one of the specified schemas\n" +
                "Value matches none of these sub-schemas: (1:5)\n" +
                "- N:\n" +
                "    - Expected one of: number, but got: string (1:5)\n" +
                "- B:\n" +
                "    - Expected one of: boolean, but got: string (1:5)\n" +
                "Value matches none of these sub-schemas: (1:5)\n" +
                "- N2:\n" +
                "    - Expected one of: number, but got: string (1:5)\n" +
                "- B2:\n" +
                "    - Expected one of: boolean, but got: string (1:5)",
            errors[0].fullText()
        )
        assertEquals(
            listOf(
                "N: Expected one of: number, but got: string" to Coordinates(0, 4),
                "B: Expected one of: boolean, but got: string" to Coordinates(0, 4),
                "N2: Expected one of: number, but got: string" to Coordinates(0, 4),
                "B2: Expected one of: boolean, but got: string" to Coordinates(0, 4)
            ),
            errors[0].relatedAt()
        )
    }

    /**
     * Unions three deep each list their other branches under the innermost no-match error, each listing naming the
     * branches it was found in and giving its own union's value.
     */
    @Test
    fun testListingsFromThreeLevelsKeepTheirUnionsApart() {
        val errors = assertKsonSchemaErrors(
            "v: {w: \"s\"}",
            """
                {"oneOf": [
                  {"title": "L1a", "properties": {"v": {"oneOf": [
                    {"title": "L2a", "properties": {"w": {"oneOf": [{"title": "L3a", "type": "number"}, {"title": "L3b", "type": "boolean"}]}}},
                    {"title": "L2b", "required": ["q"]}
                  ]}}},
                  {"title": "L1b", "required": ["r"]}
                ]}
            """.trimIndent(),
            listOf(SCHEMA_ONE_OF_VALIDATION_FAILED)
        )

        assertEquals(
            "Value must match exactly one of the specified schemas\n" +
                "L1a: L2a: Value matches none of these sub-schemas: (1:9)\n" +
                "- L3a:\n" +
                "    - Expected one of: number, but got: string (1:9)\n" +
                "- L3b:\n" +
                "    - Expected one of: boolean, but got: string (1:9)\n" +
                "L1a: Other sub-schemas tried: (1:4)\n" +
                "- L2b:\n" +
                "    - Missing required properties: q (1:4)\n" +
                "Other sub-schemas tried: (1:1)\n" +
                "- L1b:\n" +
                "    - Missing required properties: r (1:1)",
            errors[0].fullText()
        )
        assertEquals(
            listOf(
                "L1a: L2a: L3a: Expected one of: number, but got: string" to Coordinates(0, 8),
                "L1a: L2a: L3b: Expected one of: boolean, but got: string" to Coordinates(0, 8),
                "L1a: L2b: missing q" to Coordinates(0, 3),
                "L1b: missing r" to Coordinates(0, 0)
            ),
            errors[0].relatedAt()
        )
    }

    /** `kind: o1` and `t: i1` each choose a branch, and both unions list their other branch under the one error. */
    @Test
    fun testAPinnedUnionInsideAPinnedBranchKeepsBothOtherBranchesApart() {
        val errors = assertKsonSchemaErrors(
            """
                kind: o1
                s:
                  t: i1
            """.trimIndent(),
            """
                {"oneOf": [
                  {"title": "O1", "required": ["kind"], "properties": {"kind": {"const": "o1"}, "s": {"oneOf": [
                    {"title": "I1", "required": ["t", "need1"], "properties": {"t": {"const": "i1"}}},
                    {"title": "I2", "required": ["t", "need2"], "properties": {"t": {"const": "i2"}}}
                  ]}}},
                  {"title": "O2", "required": ["kind", "other"], "properties": {"kind": {"const": "o2"}}}
                ]}
            """.trimIndent(),
            listOf(SCHEMA_REQUIRED_PROPERTY_MISSING)
        )

        assertEquals(
            "Missing required properties in I1: need1\n" +
                "O1: Other sub-schemas tried: (3:3)\n" +
                "- I2:\n" +
                "    - Value must be exactly equal to \"i2\" (3:6)\n" +
                "    - Missing required properties: need2 (3:3)\n" +
                "Other sub-schemas tried: (1:1)\n" +
                "- O2:\n" +
                "    - Value must be exactly equal to \"o2\" (1:7)\n" +
                "    - Missing required properties: other (1:1)",
            errors[0].fullText()
        )
        assertEquals(
            listOf(
                "O1: I2: t must be \"i2\"; missing need2" to Coordinates(2, 2),
                "O2: kind must be \"o2\"; missing other" to Coordinates(0, 0)
            ),
            errors[0].relatedAt()
        )
    }

    /**
     * Both untitled outer branches reject `kind: Z`, and each explains it with a union of its own.  Both listings
     * stay, each naming its branch, and lines that read the same stay apart where their branches are declared apart.
     */
    @Test
    fun testBranchesThatExplainASharedErrorDifferentlyKeepBothListings() {
        val errors = assertKsonSchemaErrors(
            "spec: {kind: Z}",
            """
                {"oneOf": [
                  {"properties": {"spec": {"oneOf": [
                    {"title": "A", "properties": {"kind": {"const": "A"}}},
                    {"title": "B", "properties": {"kind": {"const": "B"}}}
                  ]}}},
                  {"properties": {"spec": {"anyOf": [
                    {"title": "A", "properties": {"kind": {"const": "A"}}},
                    {"title": "B", "properties": {"kind": {"const": "B"}}, "required": ["extra"]}
                  ]}}}
                ]}
            """.trimIndent(),
            listOf(SCHEMA_ENUM_VALUE_NOT_ALLOWED)
        )

        assertEquals(
            "Value must be one of: \"A\", \"B\"\n" +
                "JSON Object Schema: Value matches none of these sub-schemas: (1:7)\n" +
                "- A:\n" +
                "    - Value must be exactly equal to \"A\" (1:14)\n" +
                "- B:\n" +
                "    - Value must be exactly equal to \"B\" (1:14)\n" +
                "JSON Object Schema: Value matches none of these sub-schemas: (1:7)\n" +
                "- A:\n" +
                "    - Value must be exactly equal to \"A\" (1:14)\n" +
                "- B:\n" +
                "    - Value must be exactly equal to \"B\" (1:14)\n" +
                "    - Missing required properties: extra (1:7)",
            errors[0].fullText()
        )
        assertEquals(
            listOf(
                "JSON Object Schema: A: kind must be \"A\"" to Coordinates(0, 6),
                "JSON Object Schema: B: kind must be \"B\"" to Coordinates(0, 6),
                "JSON Object Schema: A: kind must be \"A\"" to Coordinates(0, 6),
                "JSON Object Schema: B: kind must be \"B\"; missing extra" to Coordinates(0, 6)
            ),
            errors[0].relatedAt()
        )
    }

    /** A dependency schema's error says which property it depends on, and keeps the listing that explains it. */
    @Test
    fun testADependencySchemasErrorKeepsItsListing() {
        val errors = assertKsonSchemaErrors(
            """
                a: 1
                kind: Z
            """.trimIndent(),
            """
                dependencies:
                  a:
                    oneOf:
                      - title: A
                        properties:
                          kind:
                            const: A
                            .
                          .

                      - title: B
                        properties:
                          kind:
                            const: B
            """.trimIndent(),
            listOf(SCHEMA_DEPENDENCIES_SCHEMA_ERROR)
        )

        assertEquals(
            "Error from 'a' dependency schema: 'Value must be one of: \"A\", \"B\"'",
            errors[0].message.toString()
        )
        assertListings(errors[0], SCHEMA_SUB_SCHEMA_ERRORS)
    }

    /** A short nested object is the property's, not the union's value: its line names the property it is in */
    @Test
    fun testAnErrorInAPropertysObjectNamesTheProperty() {
        val errors = assertKsonSchemaErrors(
            "kind: x\nsize: {}",
            """
                {
                  "oneOf": [
                    {"title": "A", "properties": {"kind": {"const": "a"}, "size": {"required": ["width"]}}},
                    {"title": "B", "properties": {"kind": {"enum": ["b", "c"]}}}
                  ]
                }
            """.trimIndent(),
            listOf(SCHEMA_ENUM_VALUE_NOT_ALLOWED)
        )

        assertEquals(
            listOf(
                "A: kind must be \"a\"; size lacks width" to Coordinates(0, 0),
                "B: kind must be one of \"b\", \"c\"" to Coordinates(0, 0)
            ),
            errors.single().relatedAt()
        )
    }

    /**
     * A branch is pointed at where it is declared in the schema being applied, also when it has no errors left, and a
     * `$ref` to a boolean schema or to another document at the `$ref` itself
     */
    @Test
    fun testEachLineIsAtItsBranchInTheSchema() {
        val errors = assertKsonSchemaErrors(
            "kind: circel",
            $$"""
                {
                  "oneOf": [
                    {"title": "Described", "required": ["side"]},
                    {"$ref": "#/definitions/never"},
                    {"$ref": "https://example.com/other.json"}
                  ],
                  "definitions": {"never": false}
                }
            """.trimIndent(),
            listOf(SCHEMA_ONE_OF_VALIDATION_FAILED),
            externalSchemaSources =
                mapOf("https://example.com/other.json" to """{"title": "Other", "required": ["x"]}""")
        )

        assertEquals(
            listOf(Coordinates(2, 4), Coordinates(3, 4), Coordinates(4, 4)),
            errors.single().relatedInSchema()
        )
    }
}
