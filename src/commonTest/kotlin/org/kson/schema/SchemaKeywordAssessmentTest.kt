package org.kson.schema

import org.kson.parser.MessageSink
import org.kson.parser.messages.MessageType
import org.kson.schema.DecisionTestSupport.condition
import org.kson.schema.DecisionTestSupport.rulesOutBranch
import org.kson.schema.DecisionTestSupport.schema
import org.kson.schema.DecisionTestSupport.value
import org.kson.validation.SourceContext
import org.kson.validation.ValidationMode
import org.kson.value.EmbedBlock
import org.kson.value.KsonList
import org.kson.value.KsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SchemaKeywordAssessmentTest {
    private class Failure(
        val schema: String,
        val document: String,
        val type: MessageType,
        val details: List<String>,
        val incomplete: Boolean = false
    )

    private val failures = listOf(
        Failure("minimum: 2", "1", MessageType.SCHEMA_VALUE_TOO_SMALL, listOf(2.0.toString())),
        Failure("maximum: 2", "3", MessageType.SCHEMA_VALUE_TOO_LARGE, listOf(2.0.toString())),
        Failure("exclusiveMinimum: 2", "2", MessageType.SCHEMA_VALUE_TOO_SMALL_EXCLUSIVE, listOf(2.0.toString())),
        Failure("exclusiveMaximum: 2", "2", MessageType.SCHEMA_VALUE_TOO_LARGE_EXCLUSIVE, listOf(2.0.toString())),
        Failure("multipleOf: 2", "3", MessageType.SCHEMA_VALUE_MUST_BE_MULTIPLE_OF, listOf(2.0.toString())),
        Failure("minLength: 2", "a", MessageType.SCHEMA_STRING_LENGTH_TOO_SHORT, listOf("2", "1"), incomplete = true),
        Failure("maxLength: 1", "ab", MessageType.SCHEMA_STRING_LENGTH_TOO_LONG, listOf("1", "2")),
        Failure("pattern: '^a'", "b", MessageType.SCHEMA_STRING_PATTERN_MISMATCH, listOf("^a")),
        Failure("const: 2", "1", MessageType.SCHEMA_VALUE_NOT_EQUAL_TO_CONST, listOf("2")),
        Failure("enum: [1, 2]", "3", MessageType.SCHEMA_ENUM_VALUE_NOT_ALLOWED, listOf("1, 2")),
        Failure("required: [a, b]", "{}", MessageType.SCHEMA_REQUIRED_PROPERTY_MISSING, listOf("a, b", ""), incomplete = true),
        Failure("minProperties: 1", "{}", MessageType.SCHEMA_OBJECT_TOO_FEW_PROPERTIES, listOf("1", "0"), incomplete = true),
        Failure("maxProperties: 0", "{ a: 1 }", MessageType.SCHEMA_OBJECT_TOO_MANY_PROPERTIES, listOf("0", "1")),
        Failure("minItems: 1", "[]", MessageType.SCHEMA_ARRAY_TOO_SHORT, listOf("1", "0"), incomplete = true),
        Failure("maxItems: 0", "[1]", MessageType.SCHEMA_ARRAY_TOO_LONG, listOf("0", "1"))
    )

    @Test
    fun committedFailuresAndMissingInputHaveDifferentEvidence() {
        for (case in failures) {
            val compiled = schema(case.schema)
            val document = value(case.document)
            assertEquals(
                if (case.incomplete) Decision.UNDECIDED else Decision.NO_MATCH,
                condition(compiled, document), case.schema
            )
            assertEquals(!case.incomplete, rulesOutBranch(compiled, document), case.schema)
            if (document !is KsonObject && document !is KsonList) {
                assertEquals(Decision.UNDECIDED, condition(compiled, document, document.location), case.schema)
                assertFalse(rulesOutBranch(compiled, document, document.location), case.schema)
            }
        }
    }

    @Test
    fun typingAValueChangesNoCount() {
        val tooMany = value("{ a: 1 }") as KsonObject
        val tooLong = value("[1]") as KsonList
        for ((source, document, typed) in listOf(
            Triple("maxProperties: 0", tooMany, tooMany.propertyLookup.getValue("a").location),
            Triple("maxItems: 0", tooLong, tooLong.elements.single().location)
        )) {
            assertEquals(Decision.NO_MATCH, condition(schema(source), document, typed), source)
            assertTrue(rulesOutBranch(schema(source), document, typed), source)
        }
    }

    @Test
    fun fullAndPartialDiagnosticsKeepTheirContentsAndAnchors() {
        for (case in failures) {
            val compiled = schema(case.schema)
            val document = value(case.document)
            for (mode in ValidationMode.entries) {
                val sink = MessageSink()
                compiled.validate(document, sink, SourceContext(mode = mode))
                val messages = sink.loggedMessages()
                if (mode == ValidationMode.PARTIAL && case.incomplete) {
                    assertTrue(messages.isEmpty(), case.schema)
                } else {
                    val diagnostic = messages.single()
                    assertEquals(document.location, diagnostic.location, case.schema)
                    assertEquals(case.type.create(*case.details.toTypedArray()), diagnostic.message, case.schema)
                }
            }
        }
    }

    @Test
    fun typedKeywordsDoNotConstrainCommittedValuesOfOtherTypes() {
        for (source in listOf("minimum: 3", "maxLength: 1", "required: [a]", "maxItems: 0")) {
            val compiled = schema(source)
            val document = value("null")
            assertEquals(Decision.MATCH, condition(compiled, document), source)
            assertFalse(rulesOutBranch(compiled, document), source)
        }
    }

    @Test
    fun typedKeywordsDecideAValueOfAnotherTypeWhileAScalarInsideItIsTyped() {
        val document = value("{ a: 1 }") as KsonObject
        val typed = document.propertyLookup.getValue("a").location
        for (source in listOf("minimum: 3", "maxLength: 1", "pattern: '^b'", "minLength: 2", "uniqueItems: true")) {
            val compiled = schema(source)
            assertEquals(Decision.MATCH, condition(compiled, document, typed), source)
            assertFalse(rulesOutBranch(compiled, document, typed), source)
        }
    }

    @Test
    fun typingInsideAContainerChangesNotItsTypeButMayChangeItsValue() {
        val document = value("{ a: 1 }") as KsonObject
        val typed = document.propertyLookup.getValue("a").location
        assertEquals(Decision.NO_MATCH, condition(schema("type: array"), document, typed))
        assertTrue(rulesOutBranch(schema("type: array"), document, typed))
        for (source in listOf("const: { a: 2 }", "enum: [{ a: 2 }]")) {
            assertEquals(Decision.UNDECIDED, condition(schema(source), document, typed), source)
            assertFalse(rulesOutBranch(schema(source), document, typed), source)
        }
    }

    @Test
    fun aStringLongEnoughMayStillBeShortenedWhileItIsTyped() {
        val document = value("%tag\n  content\n%%") as EmbedBlock
        val longEnough = schema("minLength: 1")
        assertEquals(Decision.MATCH, condition(longEnough, document))
        assertEquals(Decision.UNDECIDED, condition(longEnough, document, document.embedContent.location))
    }

    @Test
    fun uniqueItemsFalseDecidesWhileAnItemIsTyped() {
        val document = value("[1, 1]") as KsonList
        assertEquals(Decision.MATCH, condition(schema("uniqueItems: false"), document, document.elements.last().location))
    }

    @Test
    fun equalityUnicodeAndNumericToleranceMatchOrdinaryValidation() {
        for ((source, input) in listOf(
            "multipleOf: 0.1" to "0.3",
            "const: { a: 1, b: [2] }" to "{ b: [2.0], a: 1.0 }",
            "enum: [{ a: 1 }]" to "{ a: 1.0 }",
            "{ minLength: 1, maxLength: 1 }" to "'😀'"
        )) {
            val compiled = schema(source)
            val document = value(input)
            assertEquals(Decision.MATCH, condition(compiled, document), source)
            assertFalse(rulesOutBranch(compiled, document), source)
            val sink = MessageSink()
            compiled.validate(document, sink, SourceContext())
            assertTrue(sink.loggedMessages().isEmpty(), source)
        }
    }

    @Test
    fun embeddedContentUsesStringChecksAndItsOwnAuthoringSpan() {
        val document = value("%tag\n  content\n%%") as EmbedBlock
        val compiled = schema("{ type: string, maxLength: 1 }")
        assertEquals(Decision.NO_MATCH, condition(compiled, document))
        assertTrue(rulesOutBranch(compiled, document))
        assertEquals(Decision.UNDECIDED, condition(compiled, document, document.embedContent.location))
        assertFalse(rulesOutBranch(compiled, document, document.embedContent.location))
        val sink = MessageSink()
        compiled.validate(document, sink, SourceContext())
        assertEquals(document.embedContent.location, sink.loggedMessages().single().location)
    }
}
