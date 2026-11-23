package org.kson.schema

import org.kson.parser.Location
import org.kson.parser.LoggedMessage
import org.kson.parser.MessageSink
import org.kson.parser.RelatedMessages
import org.kson.parser.messages.MessageType
import org.kson.schema.DecisionTestSupport.partialValue
import org.kson.schema.DecisionTestSupport.schema
import org.kson.schema.DecisionTestSupport.syntaxErrorsIn
import org.kson.schema.DecisionTestSupport.value
import org.kson.value.KsonList
import org.kson.value.KsonObject
import org.kson.value.KsonObjectProperty
import org.kson.value.KsonValue
import kotlin.test.Test
import kotlin.test.assertEquals

/** What [JsonSchema.validateUnfinished] reports on the part of a document that parsed, around the part that didn't */
class UnfinishedValidationTest {
    private val shapes = """
        {
          properties: {
            shape: {
              oneOf: [
                {
                  title: Circle, additionalProperties: false, required: [kind, radius]
                  properties: { kind: { const: circle }, radius: { type: number } }
                }
                {
                  title: Square, additionalProperties: false, required: [kind, side]
                  properties: { kind: { const: square }, side: { type: number } }
                }
              ]
            }
          }
        }
    """.trimIndent()

    /** What [schemaSource] reports on the part of [source] that parsed, while more input may go at its syntax errors */
    private fun unfinishedErrors(schemaSource: String, source: String): List<LoggedMessage> =
        unfinishedErrors(schemaSource, partialValue(source), syntaxErrorsIn(source).map { AuthoringRegion(it) })

    private fun unfinishedErrors(
        schemaSource: String,
        value: KsonValue,
        authoring: List<AuthoringRegion>
    ): List<LoggedMessage> = MessageSink().also { schema(schemaSource).validateUnfinished(value, it, authoring) }
        .loggedMessages()

    /** What [schemaSource] reports on [source], a document that parses */
    private fun validationErrors(schemaSource: String, source: String): List<LoggedMessage> =
        MessageSink().also { schema(schemaSource).validate(value(source), it) }.loggedMessages()

    private fun valueOf(property: String, document: KsonValue): KsonValue =
        (document as KsonObject).propertyLookup.getValue(property)

    /** A region over the whole of [property], whose place in the document is in doubt */
    private fun regionOver(property: KsonObjectProperty) =
        AuthoringRegion(Location.merge(property.propName.location, property.propValue.location))

    /** The messages and the listings that explain them, which [LoggedMessage]'s equality leaves out */
    private fun List<LoggedMessage>.withRelated() = map { it to it.related }

    @Test
    fun aValueThatHoldsNoRegionIsReportedAsValidationReportsIt() {
        val shape = """"shape": {"kind": "circle", "radius": "notnumber"}"""
        val whole = validationErrors(shapes, "{$shape}")
        assertEquals(1, whole.single().related.size, "the radius, explained by the other branch tried: $whole")
        assertEquals(whole.withRelated(), unfinishedErrors(shapes, """{$shape, "other": }""").withRelated())
    }

    @Test
    fun whatMoreInputCanAddIsNotReportedMissing() {
        val schema = "{ properties: { shape: { required: [kind], minProperties: 2 }, sizes: { minItems: 3 } } }"
        assertEquals(emptyList(), unfinishedErrors(schema, "shape:\n  radius: 3\n  kind:"))
        assertEquals(emptyList(), unfinishedErrors(schema, "sizes:\n  - 1\n  - }"))

        val closedShape = "shape: { radius: 3 }"
        assertEquals(2, validationErrors(schema, closedShape).size, "the missing kind, and too few properties")
        assertEquals(validationErrors(schema, closedShape), unfinishedErrors(schema, "$closedShape\nsizes: [1,"))
    }

    @Test
    fun everyRegionWaitsForTheValueThatHoldsIt() {
        val schema = "{ properties: { x: { required: [b] }, y: { required: [d] } } }"
        assertEquals(emptyList(), unfinishedErrors(schema, "x: { a: 1, b: }\ny: { c: 1, d: }"))
    }

    @Test
    fun aValueThatHoldsARegionIsReportedForWhatMoreInputCannotChange() {
        val schema = "{ properties: { shape: { maxProperties: 1 }, sizes: { type: object }, tags: { uniqueItems: true } } }"
        fun reported(source: String) = unfinishedErrors(schema, source).map { it.message.type }
        assertEquals(
            listOf(MessageType.SCHEMA_OBJECT_TOO_MANY_PROPERTIES),
            reported("shape:\n  kind: circle\n  radius: 3\n  side: [1,")
        )
        assertEquals(listOf(MessageType.SCHEMA_VALUE_TYPE_MISMATCH), reported("sizes:\n  - 1\n  - }"))
        assertEquals(listOf(MessageType.SCHEMA_ARRAY_ITEMS_NOT_UNIQUE), reported("tags:\n  - a\n  - a\n  - }"))
    }

    @Test
    fun aCheckOfAValueThatHoldsARegionIsNotReported() {
        val schema = "{ properties: { name: { type: string, pattern: '^y', maxLength: 2, minLength: 99, enum: [y] } } }"
        assertEquals(4, validationErrors(schema, """name: "bad \n escape"""").size)
        assertEquals(emptyList(), unfinishedErrors(schema, """name: "bad \q escape""""))
    }

    /** KSON reads the deceptively indented `outside` as a property of the shape, where it may not belong */
    @Test
    fun aPropertyNameInsideARegionIsNotRejected() {
        val schema = "{ properties: { shape: { additionalProperties: false, properties: { kind: {} } } } }"
        val document = partialValue("shape:\n  kind: circle\n  extra: 1\noutside: 1")
        val shape = (valueOf("shape", document) as KsonObject).propertyMap
        val misplaced = listOf(regionOver(shape.getValue("outside")))
        assertEquals(
            listOf(shape.getValue("extra").propName.location),
            unfinishedErrors(schema, document, misplaced).map { it.location }
        )
    }

    /**
     * KSON reads the deceptively indented `outside` as a property of the shape.  The closed branch rejects nothing
     * else, so it may still match, and the union is not reported for what the other branch finds wrong.
     */
    @Test
    fun aBranchThatRejectsOnlyAPropertyNameInsideARegionMayStillMatch() {
        val schema = """
            {
              properties: {
                shape: {
                  anyOf: [
                    { additionalProperties: false, properties: { kind: {}, size: {} } }
                    { properties: { size: { required: [unit] } } }
                  ]
                }
              }
            }
        """.trimIndent()
        val document = partialValue("shape:\n  kind: circle\n  size: {}\noutside: 1")
        val outside = (valueOf("shape", document) as KsonObject).propertyMap.getValue("outside")
        assertEquals(emptyList(), unfinishedErrors(schema, document, listOf(regionOver(outside))))
    }

    /**
     * KSON reads `other` as a property of the shape, so the shape holds the unclosed list.  The circle is the only
     * branch the shape could still mean, so the square is not listed beside the radius as it is in the whole shape.
     */
    @Test
    fun aUnionIsReportedAmongTheBranchesItCouldStillMean() {
        val circle = "shape:\n  kind: circle\n  radius: notnumber"
        val radius = validationErrors(shapes, circle).single()
        assertEquals(listOf(MessageType.SCHEMA_OTHER_SUB_SCHEMA_ERRORS), radius.related.map { it.summary.type })
        val unfinished = unfinishedErrors(shapes, "$circle\nother: [1,")
        assertEquals(listOf(radius to emptyList<RelatedMessages>()), unfinished.withRelated())
    }

    @Test
    fun aUnionThatABranchMayStillMatchIsNotReported() {
        assertEquals(emptyList(), unfinishedErrors(shapes, "shape:\n  kind: circle\n  radius: [1,"))
        assertEquals(emptyList(), unfinishedErrors(shapes, "shape:\n  radius: 3\n  kind: [circle,"))
    }

    /**
     * Every branch rejects `size`, so the union is reported, with each branch listed beside it.  `kind`, whose string
     * is still being typed, pins no branch, so the report is not about its value.
     */
    @Test
    fun aUnionIsNotReportedOnAValueInsideARegion() {
        val reported = unfinishedErrors(shapes, "shape:\n  size: 2\n  kind: \"circ")
        assertEquals(listOf(MessageType.SCHEMA_ONE_OF_VALIDATION_FAILED), reported.map { it.message.type })
        assertEquals(listOf(MessageType.SCHEMA_SUB_SCHEMA_ERRORS), reported.single().related.map { it.summary.type })
    }

    /** Both branches reject `extra`, which is reported once without their titles, as validation reports it. */
    @Test
    fun anErrorTheBranchesShareIsReportedOnceWithoutTheirTitles() {
        val schema = """
            {
              properties: {
                shape: {
                  oneOf: [
                    { title: Circle, additionalProperties: false, properties: { kind: { const: circle }, size: {} } }
                    { title: Square, additionalProperties: false, properties: { kind: { const: square }, size: {} } }
                  ]
                }
              }
            }
        """.trimIndent()
        val reported = unfinishedErrors(schema, "shape:\n  extra: 2\n  kind: \"circ")
        assertEquals(
            listOf("Additional property 'extra' is not allowed. Allowed properties: kind, size"),
            reported.map { it.message.toString() }
        )
        assertEquals(emptyList(), reported.single().related)
    }

    @Test
    fun anIfAppliesTheOutcomeOnceItsConditionIsDecided() {
        val schema = """
            {
              if: { properties: { kind: { const: circle } } }
              then: { properties: { size: { type: number } } }
              else: { properties: { size: { type: string } } }
            }
        """.trimIndent()
        assertEquals(emptyList(), unfinishedErrors(schema, "size: big\nkind:"))

        val decided = validationErrors(schema, "size: big\nkind: circle")
        assertEquals(1, decided.size, "big is no number: $decided")
        assertEquals(decided, unfinishedErrors(schema, "size: big\nkind: circle\nother: [1,"))
    }

    @Test
    fun notAndContainsWaitForTheValueThatHoldsARegion() {
        val schema = "{ properties: { sizes: { contains: { const: 3 }, not: { minItems: 1 } } } }"
        assertEquals(2, validationErrors(schema, "sizes: [1]").size)
        assertEquals(emptyList(), unfinishedErrors(schema, "sizes:\n  - 1\n  - }"))
    }

    /** The parser drops the `}`, which moves `small` from index 2 to index 1 */
    @Test
    fun anItemAfterADroppedItemIsReportedOnlyWhereItsIndexDoesNotMatter() {
        val document = "sizes:\n  - big\n  - }\n  - small"
        val (big, small) = (valueOf("sizes", partialValue(document)) as KsonList).elements.map { it.location }

        val byIndex = "{ properties: { sizes: { items: [{ type: number }, { type: number }, { type: string }] } } }"
        assertEquals(listOf(big), unfinishedErrors(byIndex, document).map { it.location })

        val anyIndex = "{ properties: { sizes: { items: { type: number } } } }"
        assertEquals(listOf(big, small), unfinishedErrors(anyIndex, document).map { it.location })

        val afterATupleOfOne = "{ properties: { sizes: { items: [{ type: number }], additionalItems: { type: number } } } }"
        assertEquals(listOf(big, small), unfinishedErrors(afterATupleOfOne, document).map { it.location })
    }

    @Test
    fun aDependentSchemaIsReportedWhileRequiredDependenciesWait() {
        val schema = "{ dependencies: { a: [b], c: { properties: { d: { type: number } } } } }"
        val dependentSchemaErrors = validationErrors(schema, "a: 1\nc: 1\nd: x")
            .filter { it.message.type == MessageType.SCHEMA_DEPENDENCIES_SCHEMA_ERROR }
        assertEquals(1, dependentSchemaErrors.size)
        assertEquals(dependentSchemaErrors, unfinishedErrors(schema, "a: 1\nc: 1\nd: x\ne: [1,"))
    }

    /** `ag` is not a key until its `:` is typed, so the parser ends `person` before it */
    @Test
    fun aRegionAfterAPlainObjectMayStillAddToIt() {
        val schema = "{ properties: { person: { required: [age] } } }"
        val plain = "person:\n  name: x\n  ag"
        val person = valueOf("person", partialValue(plain))
        val continuingPerson = AuthoringRegion(syntaxErrorsIn(plain).single(), continues = person.location)
        assertEquals(emptyList(), unfinishedErrors(schema, partialValue(plain), listOf(continuingPerson)))

        val delimited = "person: { name: x }\nag"
        val root = partialValue(delimited)
        val continuingRoot = AuthoringRegion(syntaxErrorsIn(delimited).single(), continues = root.location)
        assertEquals(
            validationErrors(schema, "person: { name: x }"),
            unfinishedErrors(schema, root, listOf(continuingRoot))
        )
    }

    /** KSON reads `- apple` as the value of the dash before it, which is what the deceptive indentation error says */
    @Test
    fun aValueInsideARegionIsNotReported() {
        val schema = "{ items: { type: string } }"
        val document = partialValue("- a\n- \n- apple") as KsonList
        val misplaced = listOf(AuthoringRegion(document.elements.last().location))
        assertEquals(1, unfinishedErrors(schema, document, emptyList()).size, "the list `- apple`")
        assertEquals(emptyList(), unfinishedErrors(schema, document, misplaced))
    }
}
