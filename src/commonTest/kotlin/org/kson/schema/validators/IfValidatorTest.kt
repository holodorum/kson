package org.kson.schema.validators

import org.kson.parser.messages.MessageType.SCHEMA_REF_RESOLUTION_FAILED
import org.kson.schema.JsonSchemaTest
import kotlin.test.Test
import kotlin.test.assertEquals

class IfValidatorTest : JsonSchemaTest {
    @Test
    fun anIfThatDoesNotCompileAppliesNeitherThenNorElse() {
        // `then` and `else` both reject every value, so a value that passes shows that neither applied
        val schema = $$"""{ "if": { "$ref": "#/missing" }, "then": false, "else": false }"""
        assertEquals(emptyList(), validateAgainstSchemaWithErrors("a: 1", schema, listOf(SCHEMA_REF_RESOLUTION_FAILED)))
    }
}
