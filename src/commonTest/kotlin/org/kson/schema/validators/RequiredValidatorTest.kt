package org.kson.schema.validators

import org.kson.parser.messages.MessageType.SCHEMA_ADDITIONAL_PROPERTIES_NOT_ALLOWED
import org.kson.parser.messages.MessageType.SCHEMA_DEPENDENCIES_SCHEMA_ERROR
import org.kson.parser.messages.MessageType.SCHEMA_REQUIRED_PROPERTY_MISSING
import org.kson.schema.JsonSchemaTest
import kotlin.test.Test
import kotlin.test.assertEquals

class RequiredValidatorTest : JsonSchemaTest {
    @Test
    fun testErrorMessageListsTheMissingProperties() {
        val errors = assertKsonSchemaErrors(
            "color: red",
            """
                {
                    "required": ["kind", "radius"]
                }
            """,
            listOf(SCHEMA_REQUIRED_PROPERTY_MISSING)
        )

        assertEquals("Missing required properties: kind, radius", errors[0].message.toString())
    }

    /** A name is listed as it is, though it holds a line break or a backslash before an `n`, or is empty */
    @Test
    fun testErrorMessageListsEachNameWhole() {
        val errors = assertKsonSchemaErrors(
            "{}",
            """
                {
                    "required": ["foo\nbar", "", "back\\nslash"]
                }
            """,
            listOf(SCHEMA_REQUIRED_PROPERTY_MISSING)
        )

        assertEquals("Missing required properties: foo\nbar, , back\\nslash", errors[0].message.toString())
    }

    @Test
    fun testErrorMessageNamesTheSchemaByItsTitleBeforeTheList() {
        val errors = assertKsonSchemaErrors(
            "color: red",
            """
                {
                    "title": "Circle",
                    "required": ["kind", "radius"]
                }
            """,
            listOf(SCHEMA_REQUIRED_PROPERTY_MISSING)
        )

        assertEquals("Missing required properties in Circle: kind, radius", errors[0].message.toString())
    }

    /** An empty title names no schema, in this message as in the additional-property one. */
    @Test
    fun testErrorMessagesNameNoSchemaWithAnEmptyTitle() {
        val errors = assertKsonSchemaErrors(
            "color: red",
            """
                {
                    "title": "",
                    "properties": {
                        "kind": {}
                    },
                    "additionalProperties": false,
                    "required": ["kind"]
                }
            """,
            listOf(SCHEMA_ADDITIONAL_PROPERTIES_NOT_ALLOWED, SCHEMA_REQUIRED_PROPERTY_MISSING)
        )

        assertEquals(
            listOf(
                "Additional property 'color' is not allowed. Allowed properties: kind",
                "Missing required properties: kind"
            ),
            errors.map { it.message.toString() }
        )
    }

    /** A Draft 7 `$ref` hides the keywords beside it, so only the schema it leads to reports, under its own title. */
    @Test
    fun testOnlyTheTargetOfADraft7RefReportsUnderItsTitle() {
        val errors = assertKsonSchemaErrors(
            "radiuss: 3",
            $$"""
                {
                    "$schema": "http://json-schema.org/draft-07/schema#",
                    "title": "Shape",
                    "$ref": "#/definitions/circle",
                    "required": ["label"],
                    "definitions": {
                        "circle": {
                            "title": "Circle",
                            "properties": {
                                "radius": {"type": "number"}
                            },
                            "additionalProperties": false,
                            "required": ["radius"]
                        }
                    }
                }
            """,
            listOf(SCHEMA_ADDITIONAL_PROPERTIES_NOT_ALLOWED, SCHEMA_REQUIRED_PROPERTY_MISSING)
        )

        assertEquals(
            listOf(
                "Additional property 'radiuss' is not allowed in Circle. Allowed properties: radius",
                "Missing required properties in Circle: radius"
            ),
            errors.map { it.message.toString() }
        )
    }

    /** Both schemas of a Draft 2020-12 `$ref` report under their own titles, as their missing lists differ. */
    @Test
    fun testBothSchemasOfADraft2020RefReportUnderTheirOwnTitles() {
        val errors = assertKsonSchemaErrors(
            "radiuss: 3",
            $$"""
                {
                    "$schema": "https://json-schema.org/draft/2020-12/schema",
                    "title": "Labelled circle",
                    "$ref": "#/$defs/circle",
                    "properties": {
                        "radius": {},
                        "label": {}
                    },
                    "additionalProperties": false,
                    "required": ["radius", "label"],
                    "$defs": {
                        "circle": {
                            "title": "Circle",
                            "properties": {
                                "radius": {"type": "number"},
                                "label": {}
                            },
                            "additionalProperties": false,
                            "required": ["radius"]
                        }
                    }
                }
            """,
            listOf(
                SCHEMA_ADDITIONAL_PROPERTIES_NOT_ALLOWED,
                SCHEMA_REQUIRED_PROPERTY_MISSING,
                SCHEMA_ADDITIONAL_PROPERTIES_NOT_ALLOWED,
                SCHEMA_REQUIRED_PROPERTY_MISSING
            )
        )

        assertEquals(
            listOf(
                "Additional property 'radiuss' is not allowed in Circle. Allowed properties: radius, label",
                "Missing required properties in Circle: radius",
                "Additional property 'radiuss' is not allowed in Labelled circle. Allowed properties: radius, label",
                "Missing required properties in Labelled circle: radius, label"
            ),
            errors.map { it.message.toString() }
        )
    }

    /** A Draft 2020-12 schema and its `$ref` target that lack the same property report it once, naming the target. */
    @Test
    fun testADraft2020RefAndItsTargetReportTheSameMissingPropertyOnce() {
        val errors = assertKsonSchemaErrors(
            "label: x",
            $$"""
                {
                    "$schema": "https://json-schema.org/draft/2020-12/schema",
                    "title": "Labelled circle",
                    "$ref": "#/$defs/circle",
                    "required": ["radius"],
                    "$defs": {
                        "circle": {"title": "Circle", "required": ["radius"]}
                    }
                }
            """,
            listOf(SCHEMA_REQUIRED_PROPERTY_MISSING)
        )

        assertEquals("Missing required properties in Circle: radius", errors.single().message.toString())
    }

    /** A titled variant and the untitled base it extends both lack `kind`: one error names the variant. */
    @Test
    fun testAVariantAndItsBaseReportTheSameMissingPropertyOnce() {
        val errors = assertKsonSchemaErrors(
            "radius: 1",
            $$"""
                {
                    "$schema": "http://json-schema.org/draft-07/schema#",
                    "title": "Circle",
                    "allOf": [{"$ref": "#/definitions/base"}],
                    "required": ["kind", "radius"],
                    "definitions": {
                        "base": {"required": ["kind"]}
                    }
                }
            """,
            listOf(SCHEMA_REQUIRED_PROPERTY_MISSING)
        )

        assertEquals("Missing required properties in Circle: kind", errors.single().message.toString())
    }

    /** Of two errors for the same missing property, the one kept names its schema, though it comes second. */
    @Test
    fun testTheErrorKeptForAMissingPropertyNamesItsSchema() {
        val errors = assertKsonSchemaErrors(
            "radius: 1",
            """
                {
                    "required": ["kind"],
                    "allOf": [{"title": "Base", "required": ["kind"]}]
                }
            """,
            listOf(SCHEMA_REQUIRED_PROPERTY_MISSING)
        )

        assertEquals("Missing required properties in Base: kind", errors.single().message.toString())
    }

    /** A dependency schema's error quotes its `required` error, title included. */
    @Test
    fun testADependencySchemasErrorQuotesTheTitle() {
        val errors = assertKsonSchemaErrors(
            "a: 1",
            """
                {
                    "dependencies": {
                        "a": {"title": "Pair", "required": ["b"]}
                    }
                }
            """,
            listOf(SCHEMA_DEPENDENCIES_SCHEMA_ERROR)
        )

        assertEquals(
            "Error from 'a' dependency schema: 'Missing required properties in Pair: b'",
            errors.single().message.toString()
        )
    }
}
