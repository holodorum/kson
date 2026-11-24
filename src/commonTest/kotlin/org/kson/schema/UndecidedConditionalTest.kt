package org.kson.schema

import org.kson.parser.Coordinates
import org.kson.parser.Location
import org.kson.parser.LoggedMessage
import org.kson.parser.messages.MessageType.SCHEMA_ADDITIONAL_PROPERTIES_NOT_ALLOWED
import org.kson.parser.messages.MessageType.SCHEMA_ENUM_VALUE_NOT_ALLOWED
import org.kson.parser.messages.MessageType.SCHEMA_IF_UNDECIDED
import org.kson.parser.messages.MessageType.SCHEMA_REQUIRED_PROPERTY_MISSING
import org.kson.parser.messages.MessageType.SCHEMA_VALUE_TYPE_MISMATCH
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * An `if` that holds only because the object lacks a property it tests is reported as one error that names the
 * property, with a line for what each case requires, rather than as what `then` finds in the object, which the author
 * never chose.  An `if` the document decides is reported as before.
 */
class UndecidedConditionalTest : JsonSchemaTest {
    /**
     * A payment by card needs what [then] says, a card number, and one by bank transfer what [otherwise] says, an IBAN,
     * unless it is null.  [condition] is the `if` that tells a payment by card, and [required], if given, lists what
     * every payment needs.
     */
    private fun payment(
        condition: String = """{ "properties": { "method": { "const": "card" } } }""",
        then: String = """{ "required": ["cardNumber"], "properties": { "cardNumber": { "type": "string" } } }""",
        otherwise: String? = """{ "required": ["iban"], "properties": { "iban": { "type": "string" } } }""",
        required: String? = null,
        method: String = """{ "enum": ["card", "bank"] }"""
    ) = """
        {
          "type": "object",
          ${required?.let { """"required": $it,""" }.orEmpty()}
          "properties": { "amount": { "type": "number" }, "method": $method },
          "if": $condition,
          "then": $then
          ${otherwise?.let { """, "else": $it""" }.orEmpty()}
        }
    """.trimIndent()

    /**
     * Where a `required` error about an object lies: on the start of its first line, which is at [line] and [column],
     * [offset] characters into the document
     */
    private fun firstLineOfObjectAt(line: Int, column: Int, offset: Int) =
        Location(Coordinates(line, column), Coordinates(line, column + 5), offset, offset + 5)

    /** Where the value of [keyword] starts in [schema], which has [keyword] on a line of its own */
    private fun valueOf(keyword: String, schema: String): Coordinates {
        val lines = schema.lines()
        val line = lines.indexOfFirst { it.contains("\"$keyword\": ") }
        return Coordinates(line, lines[line].indexOf("\"$keyword\": ") + keyword.length + 4)
    }

    private fun messagesOf(errors: List<LoggedMessage>) = errors.map { it.message.toString() }

    private fun LoggedMessage.relatedTexts() = relatedMessages().map { it.text }

    /** Each related message, with where it is in the document and where in the schema */
    private fun LoggedMessage.relatedAt() =
        relatedMessages().map { Triple(it.text, it.location.start, it.schemaLocation?.start) }

    private val unsetMethod = "`method` is not set, and what is required here depends on it"

    @Test
    fun anUnsetMethodIsNamedWithALineForWhatEachOfItsValuesRequires() {
        val schema = payment()
        val errors = assertKsonSchemaErrorAtLocation(
            "amount: 10",
            schema,
            listOf(SCHEMA_IF_UNDECIDED),
            listOf(firstLineOfObjectAt(0, 0, 0))
        )
        assertEquals(listOf(unsetMethod), messagesOf(errors))
        assertEquals(
            listOf(
                Triple("If `method` is `card`: missing cardNumber", Coordinates(0, 0), valueOf("then", schema)),
                Triple("If `method` is `bank`: missing iban", Coordinates(0, 0), valueOf("else", schema))
            ),
            errors.single().relatedAt()
        )
        assertEquals(
            "$unsetMethod\n" +
                "Depending on `method`: (1:1)\n" +
                "- If `method` is `card`: missing cardNumber\n" +
                "- If `method` is `bank`: missing iban",
            errors.single().fullText()
        )
    }

    @Test
    fun aMethodTheDocumentSetsDecidesTheIfAsBefore() {
        val byCard = assertKsonSchemaErrors("amount: 10\nmethod: card", payment(), listOf(SCHEMA_REQUIRED_PROPERTY_MISSING))
        assertEquals(listOf("Missing required properties: cardNumber"), messagesOf(byCard))

        val byBank = assertKsonSchemaErrors("amount: 10\nmethod: bank", payment(), listOf(SCHEMA_REQUIRED_PROPERTY_MISSING))
        assertEquals(listOf("Missing required properties: iban"), messagesOf(byBank))

        val byCash = assertKsonSchemaErrors(
            "amount: 10\nmethod: cash",
            payment(),
            listOf(SCHEMA_ENUM_VALUE_NOT_ALLOWED, SCHEMA_REQUIRED_PROPERTY_MISSING)
        )
        assertEquals(listOf("Value must be one of: \"card\", \"bank\"", "Missing required properties: iban"), messagesOf(byCash))
    }

    @Test
    fun anUnsetMethodWhoseThenPassesIsValid() {
        assertKsonEnforcesSchema("amount: 10\ncardNumber: \"4111\"", payment(), true)
    }

    @Test
    fun anIfWithoutElseHasALineForThenOnly() {
        val errors = assertKsonSchemaErrors("amount: 10", payment(otherwise = null), listOf(SCHEMA_IF_UNDECIDED))
        assertEquals(listOf("If `method` is `card`: missing cardNumber"), errors.single().relatedTexts())
    }

    @Test
    fun anIfThatRequiresTheMethodFailsWithoutItSoElseIsReportedAsBefore() {
        val requiringIf = payment(condition = """{ "required": ["method"], "properties": { "method": { "const": "card" } } }""")
        val errors = assertKsonSchemaErrors("amount: 10", requiringIf, listOf(SCHEMA_REQUIRED_PROPERTY_MISSING))
        assertEquals(listOf("Missing required properties: iban"), messagesOf(errors))
    }

    /** Setting the method comes first: the schema with the `if` requires it, so nothing else is reported until it is set */
    @Test
    fun aMethodTheSchemaOfTheIfRequiresIsReportedMissingAlone() {
        val methodRequired = payment(required = """["method"]""")
        val errors = assertKsonSchemaErrors("amount: 10\ncardNumber: 3", methodRequired, listOf(SCHEMA_REQUIRED_PROPERTY_MISSING))
        assertEquals(listOf("Missing required properties: method"), messagesOf(errors))

        val byCard = assertKsonSchemaErrors("amount: 10\nmethod: card", methodRequired, listOf(SCHEMA_REQUIRED_PROPERTY_MISSING))
        assertEquals(listOf("Missing required properties: cardNumber"), messagesOf(byCard))
    }

    /** A `required` on another schema than the one with the `if` is reported beside the undecided `if` */
    @Test
    fun aMethodRequiredElsewhereIsReportedBesideTheUndecidedIf() {
        val ruleInAllOf = """{ "required": ["method"], "allOf": [${payment()}] }"""
        val errors =
            assertKsonSchemaErrors("amount: 10", ruleInAllOf, listOf(SCHEMA_REQUIRED_PROPERTY_MISSING, SCHEMA_IF_UNDECIDED))
        assertEquals(listOf("Missing required properties: method", unsetMethod), messagesOf(errors))
    }

    @Test
    fun aNestedObjectIsReportedWhereItsRequiredErrorsAre() {
        val errors = assertKsonSchemaErrorAtLocation(
            "payment:\n  amount: 10",
            """{ "type": "object", "properties": { "payment": ${payment()} } }""",
            listOf(SCHEMA_IF_UNDECIDED),
            listOf(firstLineOfObjectAt(1, 2, 11))
        )
        assertEquals(listOf(unsetMethod), messagesOf(errors))
        assertEquals(
            listOf("If `method` is `card`: missing cardNumber", "If `method` is `bank`: missing iban"),
            errors.single().relatedTexts()
        )
    }

    /** While both are unset no value says when `then` applies; once `country` holds, `method` alone decides */
    @Test
    fun anIfOnSeveralPropertiesNamesThoseUnset() {
        val byCountryAndMethod =
            payment(condition = """{ "properties": { "country": { "const": "NL" }, "method": { "const": "card" } } }""")

        val bothUnset = assertKsonSchemaErrors("amount: 10", byCountryAndMethod, listOf(SCHEMA_IF_UNDECIDED))
        assertEquals(
            listOf("`country` and `method` are not set, and what is required here depends on them"),
            messagesOf(bothUnset)
        )
        assertEquals(listOf("While `country` and `method` are not set: missing cardNumber"), bothUnset.single().relatedTexts())

        val countryHolds = assertKsonSchemaErrors("amount: 10\ncountry: NL", byCountryAndMethod, listOf(SCHEMA_IF_UNDECIDED))
        assertEquals(
            listOf("If `method` is `card`: missing cardNumber", "If `method` is `bank`: missing iban"),
            countryHolds.single().relatedTexts()
        )

        val countryFails =
            assertKsonSchemaErrors("amount: 10\ncountry: BE", byCountryAndMethod, listOf(SCHEMA_REQUIRED_PROPERTY_MISSING))
        assertEquals(listOf("Missing required properties: iban"), messagesOf(countryFails))
    }

    /** A `minimum` names no value that makes the `if` hold, so the line says what applies while the amount is unset */
    @Test
    fun anIfThatPinsNoValueSaysWhatThenRequiresWhileThePropertyIsUnset() {
        val approval = """
            {
              "if": { "properties": { "amount": { "minimum": 100 } } },
              "then": { "required": ["approval"] },
              "else": { "required": ["receipt"] }
            }
        """.trimIndent()
        val errors = assertKsonSchemaErrors("currency: EUR", approval, listOf(SCHEMA_IF_UNDECIDED))
        assertEquals(listOf("`amount` is not set, and what is required here depends on it"), messagesOf(errors))
        assertEquals(listOf("While `amount` is not set: missing approval"), errors.single().relatedTexts())
    }

    @Test
    fun valuesAreWrittenAsTheDocumentWouldWriteThem() {
        val tiers = """
            {
              "if": { "properties": { "tier": { "enum": [1, "two words", "true"] } } },
              "then": { "required": ["limit"] }
            }
        """.trimIndent()
        val errors = assertKsonSchemaErrors("name: x", tiers, listOf(SCHEMA_IF_UNDECIDED))
        assertEquals(listOf("If `tier` is `1`, `\"two words\"` or `\"true\"`: missing limit"), errors.single().relatedTexts())
    }

    /** What `then` finds in a property's value is reported there, as before; only what it finds in the object is a line */
    @Test
    fun whatThenFindsInAPropertysValueIsReportedThere() {
        val typeOnly = assertKsonSchemaErrors("amount: 10\ncardNumber: 3", payment(), listOf(SCHEMA_VALUE_TYPE_MISMATCH))
        assertEquals(Coordinates(1, 12), typeOnly.single().location.start)

        val withExpiry =
            payment(then = """{ "required": ["cardNumber", "expiry"], "properties": { "cardNumber": { "type": "string" } } }""")
        val errors = assertKsonSchemaErrors(
            "amount: 10\ncardNumber: 3",
            withExpiry,
            listOf(SCHEMA_IF_UNDECIDED, SCHEMA_VALUE_TYPE_MISMATCH)
        )
        assertEquals(listOf(Coordinates(0, 0), Coordinates(1, 12)), errors.map { it.location.start })
        assertEquals(
            listOf("If `method` is `card`: missing expiry", "If `method` is `bank`: missing iban"),
            errors[0].relatedTexts()
        )
    }

    /** `else` doesn't apply now, so its line says what it finds wrong with the object itself, as `then`'s does */
    @Test
    fun theElseLineSaysWhatElseFindsWrongWithTheObjectItself() {
        val transferInEuros = payment(otherwise = """{ "required": ["iban"], "properties": { "currency": { "const": "EUR" } } }""")
        val errors = assertKsonSchemaErrors("amount: 10\ncurrency: USD", transferInEuros, listOf(SCHEMA_IF_UNDECIDED))
        assertEquals(
            listOf("If `method` is `card`: missing cardNumber", "If `method` is `bank`: missing iban"),
            errors.single().relatedTexts()
        )
    }

    /** What the object starts with, such as a first key of five letters, doesn't make its own errors those of a part */
    @Test
    fun anObjectWhoseFirstKeyHasFiveLettersIsReportedTheSame() {
        val errors = assertKsonSchemaErrors("price: 10", payment(), listOf(SCHEMA_IF_UNDECIDED))
        assertEquals(listOf(unsetMethod), messagesOf(errors))
    }

    /** A key `then` doesn't allow is a part of the object, so its error stays on the key */
    @Test
    fun aKeyThenDoesNotAllowIsReportedOnTheKey() {
        val closedCard = payment(
            then = """{ "required": ["cardNumber"], "additionalProperties": false, "properties": { "amount": {}, "cardNumber": {} } }"""
        )
        val errors = assertKsonSchemaErrors(
            "amount: 10\nextra: 1",
            closedCard,
            listOf(SCHEMA_IF_UNDECIDED, SCHEMA_ADDITIONAL_PROPERTIES_NOT_ALLOWED)
        )
        assertEquals(listOf(Coordinates(0, 0), Coordinates(1, 0)), errors.map { it.location.start })
        assertEquals(listOf("If `method` is `card`: missing cardNumber", "If `method` is `bank`: missing iban"), errors[0].relatedTexts())
    }

    /** An `else` that is itself an `if` on the same property gives its own cases in place of a line of its own */
    @Test
    fun aChainOfIfsOnOnePropertyGivesEachCase() {
        val byCardBankOrCash = payment(
            otherwise = """{ "if": { "properties": { "method": { "const": "bank" } } }, "then": { "required": ["iban"] }, "else": { "required": ["receipt"] } }""",
            method = """{ "enum": ["card", "bank", "cash"] }"""
        )
        val errors = assertKsonSchemaErrors("amount: 10", byCardBankOrCash, listOf(SCHEMA_IF_UNDECIDED))
        assertEquals(
            listOf("If `method` is `card`: missing cardNumber", "If `method` is `bank`: missing iban", "Otherwise: missing receipt"),
            errors.single().relatedTexts()
        )
    }

    /** A listing that explains what a case finds follows the case lines, named after its case */
    @Test
    fun aListingThatExplainsACaseIsNamedAfterIt() {
        val cardOrToken = payment(then = """{ "oneOf": [{ "title": "Card", "required": ["cardNumber"] }, { "title": "Token", "required": ["token"] }] }""")
        val errors = assertKsonSchemaErrors("amount: 10", cardOrToken, listOf(SCHEMA_IF_UNDECIDED))
        assertEquals(
            listOf(
                "If `method` is `card`: Value must match exactly one of the specified schemas",
                "If `method` is `bank`: missing iban",
                "If `method` is `card`: Card: missing cardNumber",
                "If `method` is `card`: Token: missing token"
            ),
            errors.single().relatedTexts()
        )
    }

    /** An `if` that tests the property through `anyOf` waits for it in no way this reading names, so is reported as before */
    @Test
    fun anIfThatTestsThroughAnyOfIsReportedAsBefore() {
        val throughAnyOf = payment(condition = """{ "anyOf": [{ "properties": { "method": { "const": "card" } } }] }""")
        val errors = assertKsonSchemaErrors("amount: 10", throughAnyOf, listOf(SCHEMA_REQUIRED_PROPERTY_MISSING))
        assertEquals(listOf("Missing required properties: cardNumber"), messagesOf(errors))
    }

    @Test
    fun anElseIsOtherwiseWhereNothingNamesTheOtherValues() {
        val errors = assertKsonSchemaErrors("amount: 10", payment(method = """{ "type": "string" }"""), listOf(SCHEMA_IF_UNDECIDED))
        assertEquals(listOf("If `method` is `card`: missing cardNumber", "Otherwise: missing iban"), errors.single().relatedTexts())
    }

    /** The `if`, its values and what each case requires are read through `$ref` and `allOf` */
    @Test
    fun theIfAndItsCasesAreReadThroughRefsAndAllOf() {
        val byReference = """
            {
              "type": "object",
              "properties": { "method": { "enum": ["card", "bank"] } },
              "if": { "${'$'}ref": "#/definitions/byCard" },
              "then": { "allOf": [{ "required": ["cardNumber"] }] },
              "else": { "${'$'}ref": "#/definitions/byTransfer" },
              "definitions": {
                "byCard": { "properties": { "method": { "const": "card" } } },
                "byTransfer": { "required": ["iban"] }
              }
            }
        """.trimIndent()
        val errors = assertKsonSchemaErrors("amount: 10", byReference, listOf(SCHEMA_IF_UNDECIDED))
        assertEquals(
            listOf(
                Triple("If `method` is `card`: missing cardNumber", Coordinates(0, 0), valueOf("then", byReference)),
                Triple("If `method` is `bank`: missing iban", Coordinates(0, 0), valueOf("byTransfer", byReference))
            ),
            errors.single().relatedAt()
        )
    }

    @Test
    fun aPropertyWhoseNameCannotBeWrittenInTheErrorLeavesThenReportedAsBefore() {
        val quotedName = payment(condition = """{ "properties": { "pay`method": { "const": "card" } } }""")
        val errors = assertKsonSchemaErrors("amount: 10", quotedName, listOf(SCHEMA_REQUIRED_PROPERTY_MISSING))
        assertEquals(listOf("Missing required properties: cardNumber"), messagesOf(errors))
    }

    /** No property the object lacks explains why the `if` waits, so `then` is reported as validation found it */
    @Test
    fun anIfOnAPropertyOfAPropertyIsReportedAsBefore() {
        val nestedMethod = """
            {
              "if": { "properties": { "payment": { "properties": { "method": { "const": "card" } } } } },
              "then": { "required": ["cardNumber"] }
            }
        """.trimIndent()
        val errors =
            assertKsonSchemaErrors("payment:\n  amount: 10", nestedMethod, listOf(SCHEMA_REQUIRED_PROPERTY_MISSING))
        assertEquals(listOf("Missing required properties: cardNumber"), messagesOf(errors))
    }
}
