package org.kson

import org.kson.tooling.DiagnosticMessage
import org.kson.tooling.DiagnosticRelatedInformation
import org.kson.tooling.DiagnosticSeverity
import org.kson.tooling.KsonTooling
import org.kson.tooling.Range
import kotlin.test.*

class DiagnosticTest {

    /** An unparseable schema: it has an unclosed object */
    private val schemaWithError = """
        {
          type: object
          properties: { age: { type: number } }
    """.trimIndent()

    /** A schema that parses as Kson, but describes no schema: `type` must name a type */
    private val schemaWithBadType = "{ type: 5 }"

    private fun validateDocument(content: String, schemaContent: String? = null): List<DiagnosticMessage> {
        val document = KsonTooling.parse(content)
        val schema = schemaContent?.let { KsonTooling.parse(it) }
        return KsonTooling.validateDocument(document, schema)
    }

    /**
     * The diagnostics that [schemaContent] adds to those of [content].  The document's own diagnostics must come
     * first, each once, exactly as without a schema.
     */
    private fun schemaDiagnostics(content: String, schemaContent: String): List<DiagnosticMessage> {
        val documentDiagnostics = validateDocument(content)
        val diagnostics = validateDocument(content, schemaContent)
        assertEquals(documentDiagnostics, diagnostics.take(documentDiagnostics.size), "got: $diagnostics")
        return diagnostics.drop(documentDiagnostics.size)
    }

    @Test
    fun testEmptyDocumentReportsError() {
        val diagnostics = validateDocument("")
        assertEquals(1, diagnostics.size)
        assertEquals(DiagnosticSeverity.ERROR, diagnostics[0].severity)
    }

    @Test
    fun testValidDocumentNoDiagnostics() {
        val diagnostics = validateDocument("key: \"value\"")
        assertEquals(0, diagnostics.size)
    }

    @Test
    fun testValidObjectNoDiagnostics() {
        val diagnostics = validateDocument("{ \"name\": \"test\", \"age\": 30 }")
        assertEquals(0, diagnostics.size)
    }

    @Test
    fun testValidArrayNoDiagnostics() {
        val diagnostics = validateDocument("[1, 2, 3]")
        assertEquals(0, diagnostics.size)
    }

    @Test
    fun testExtraTokensAfterValue() {
        val diagnostics = validateDocument("key: \"value\" extraValue")
        assertEquals(1, diagnostics.size)
        assertEquals(DiagnosticSeverity.ERROR, diagnostics[0].severity)
    }

    @Test
    fun testUnclosedBrace() {
        val diagnostics = validateDocument("{ \"name\": \"test\"")
        assertEquals(1, diagnostics.size)
        assertEquals(DiagnosticSeverity.ERROR, diagnostics[0].severity)
    }

    @Test
    fun testErrorsAndWarnings() {
        val content = """
            - {list_item: false false}
            - [deceptive_indent
                 another_item]
        """.trimIndent()
        val diagnostics = validateDocument(content)
        assertEquals(2, diagnostics.size)
        assertEquals(DiagnosticSeverity.ERROR, diagnostics[0].severity)
        assertEquals(DiagnosticSeverity.WARNING, diagnostics[1].severity)
    }

    @Test
    fun testDiagnosticsHaveRangeInformation() {
        val diagnostics = validateDocument("")
        assertEquals(1, diagnostics.size)
        val range = diagnostics[0].range
        assertEquals(0, range.startLine)
        assertEquals(0, range.startColumn)
        assertEquals(0, range.endLine)
        assertEquals(0, range.endColumn)
    }

    @Test
    fun testDiagnosticsHaveMessageText() {
        val diagnostics = validateDocument("")
        assertEquals(1, diagnostics.size)
        assertTrue(diagnostics[0].message.isNotEmpty(), "Diagnostic message should not be empty")
    }

    @Test
    fun testSchemaTypeMismatch() {
        val schema = """
            {
                type: object
                properties: {
                    age: { type: number }
                }
            }
        """.trimIndent()
        val diagnostics = validateDocument("{ age: \"not a number\" }", schema)
        assertEquals(1, diagnostics.size)
        assertEquals(DiagnosticSeverity.ERROR, diagnostics[0].severity)
    }

    @Test
    fun testSchemaMissingRequiredProperty() {
        val schema = """
            {
                type: object
                properties: {
                    name: { type: string }
                }
                required: ["name"]
            }
        """.trimIndent()
        val diagnostics = validateDocument("{ age: 30 }", schema)
        assertEquals(1, diagnostics.size)
        assertEquals(DiagnosticSeverity.ERROR, diagnostics[0].severity)
    }

    @Test
    fun testValidDocumentMatchingSchema() {
        val schema = """
            {
                type: object
                properties: {
                    name: { type: string }
                    age: { type: number }
                }
            }
        """.trimIndent()
        val diagnostics = validateDocument("{ name: \"Alice\", age: 30 }", schema)
        assertEquals(0, diagnostics.size)
    }

    /**
     * Regression test for an issue where warnings were not included in diagnostics when schema validation was
     * requested
     */
    @Test
    fun testSchemaViolationsFollowTheDocumentsOwnMessages() {
        val schema = """
            {
                type: object
                properties: { name: { type: string } }
                required: ["age"]
            }
        """.trimIndent()
        val diagnostics = validateDocument("{ name: \"Alice\", name: \"Bob\" }", schema)
        assertEquals(2, diagnostics.size, "expected the duplicate key and the schema violation, got: $diagnostics")
        assertTrue(diagnostics[0].message.contains("Duplicate key"), diagnostics[0].message)
        assertTrue(diagnostics[1].message.contains("age"), diagnostics[1].message)
    }

    /**
     * Regression test for an issue seen in development where attempting to validate a document
     * with errors against a schema resulted in the document's parse error messages being duplicated
     */
    @Test
    fun testUnparseableDocumentMessagesNotAffectedBySchemaCheck() {
        val schema = "{ type: object }"
        val diagnostics = validateDocument("key: \"value\" extra", schema)
        assertEquals(1, diagnostics.size, "the parse error must be reported once, got: $diagnostics")
        assertEquals(DiagnosticSeverity.ERROR, diagnostics[0].severity)
    }

    /**
     * A broken line at the bottom must not switch off the schema above it.  KSON reads `other` as a property of
     * `shape`, which is what the deceptive indentation error warns about, so the broken list lies inside `shape`.
     * Only the `radius` error stands, as the document without the broken line reports it, but without the other
     * branches beside it: `shape` can only be a circle.
     */
    @Test
    fun testSchemaErrorAboveAnUnclosedListIsReported() {
        val document = """
            shape:
              kind: circle
              radius: notnumber
            other: [1,
        """.trimIndent()
        assertEquals(2, validateDocument(document).size, "the unclosed list and the deceptive indentation")

        val radiusError = validateDocument("shape:\n  kind: circle\n  radius: notnumber", shapes).single()
        assertEquals(Range(2, 10, 2, 19), radiusError.range)
        val withoutTheOtherBranches =
            radiusError.copy(relatedInformation = emptyList(), messageWithRelatedInformation = radiusError.message)
        assertEquals(listOf(withoutTheOtherBranches), schemaDiagnostics(document, shapes))
    }

    /**
     * In JSON the broken list leaves the root object unclosed, but `shape` closed before the break, so `shape` is
     * reported on as in a document that parses: its radius, with the other branches it tried beside it.  KSON with
     * braces reads the same.
     */
    @Test
    fun testValueThatParsedWholeIsValidatedInsideAnUnclosedObject() {
        val shape = """"shape": {"kind": "circle", "radius": "notnumber"}"""
        val document = """{$shape, "other": [1,"""
        assertEquals(listOf("Unclosed object", "Unclosed list"), validateDocument(document).map { it.message })
        val withoutTheBrokenPart = validateDocument("{$shape}", shapes)
        assertTrue(withoutTheBrokenPart.single().relatedInformation.isNotEmpty(), "got: $withoutTheBrokenPart")
        assertEquals(withoutTheBrokenPart, schemaDiagnostics(document, shapes))

        val ksonShape = "shape: {kind: circle, radius: notnumber}"
        val withoutTheBrokenKson = validateDocument("{$ksonShape}", shapes)
        assertTrue(withoutTheBrokenKson.single().relatedInformation.isNotEmpty(), "got: $withoutTheBrokenKson")
        assertEquals(withoutTheBrokenKson, schemaDiagnostics("{$ksonShape, other: [1,", shapes))
    }

    /**
     * An unclosed object or list may still gain entries where its closer is missing, so it is not reported for what
     * it lacks, while a mistake it read before the break still is.  This holds for the shape whose `radius` is still
     * to come, for one whose `rad` is being typed after its last property, and for a list that `minItems` wants longer.
     */
    @Test
    fun testUnclosedObjectOrListIsNotReportedForWhatItLacks() {
        assertEquals(emptyList(), schemaDiagnostics("""{"shape": {"kind": "circle", """, shapes))
        assertEquals(emptyList(), schemaDiagnostics("{\"shape\":\n  kind: circle\n  rad", shapes))

        val sideInACircle = "Additional property 'side' is not allowed in Circle. Allowed properties: kind, radius"
        assertEquals(
            listOf(sideInACircle),
            schemaDiagnostics("""{"shape": {"kind": "circle", "side": 1, """, shapes).map { it.message }
        )
        assertEquals(
            listOf(sideInACircle),
            schemaDiagnostics("{\"shape\":\n  kind: circle\n  side: 1\n  rad", shapes).map { it.message }
        )

        val schema = "{ properties: { size: { type: number }, other: { minItems: 3 } } }"
        val sizeOnly = validateDocument("""{"size": "big"}""", schema)
        assertEquals(1, sizeOnly.size, "big is no number, got: $sizeOnly")
        assertEquals(sizeOnly, schemaDiagnostics("""{"size": "big", "other": [1,""", schema))
    }

    /**
     * The value an unclosed object read last may still be being typed, as `1` may yet become `10`, so a check such as
     * `minimum` waits for it, while a value read before it does not wait.  An object read last waits too: it may have
     * taken the closer of the object that holds it.
     */
    @Test
    fun testValueAnUnclosedObjectReadLastMayStillBeTyped() {
        val schema = "{ properties: { radius: { minimum: 5 }, side: { minimum: 5 } } }"
        assertEquals(emptyList(), schemaDiagnostics("""{"radius": 1""", schema))

        val sideOnly = validateDocument("""{"side": 1}""", schema)
        assertEquals(1, sideOnly.size, "1 is below 5, got: $sideOnly")
        assertEquals(sideOnly, schemaDiagnostics("""{"side": 1, "radius": 1""", schema))

        val closedShape = validateDocument("""{"shape": {"kind": "circle"}}""", shapes)
        assertEquals(listOf("Missing required properties in Circle: radius"), closedShape.map { it.message })
        assertEquals(emptyList(), schemaDiagnostics("""{"shape": {"kind": "circle"}""", shapes))
    }

    /**
     * An object or list typed above entries without its closer reads them in, and may take the closer of what holds
     * it.  An entry it reads from a line no deeper than the entry holding it looks meant for what holds it, so it is
     * not reported where KSON read it, while an entry before it still is.
     */
    @Test
    fun testEntryAnUnclosedObjectOrListReadsFromBelowItIsNotReported() {
        val shapeTypedAboveName = "{\n  \"shape\": {\"kind\": \"circle\", \n  \"name\": \"x\"\n}"
        assertEquals(emptyList(), schemaDiagnostics(shapeTypedAboveName, shapes))
        assertEquals(emptyList(), schemaDiagnostics("shape: {kind: circle, \nname: x", shapes))
        val tagsAreStrings = "{ properties: { tags: { items: { type: string } } } }"
        assertEquals(emptyList(), schemaDiagnostics("{\n  \"tags\": [\"a\", \n  \"name\": \"x\"\n}", tagsAreStrings))

        val sideInACircle = "Additional property 'side' is not allowed in Circle. Allowed properties: kind, radius"
        assertEquals(
            listOf(sideInACircle),
            schemaDiagnostics("{\n  \"shape\": {\"kind\": \"circle\", \"side\": 1, \n  \"name\": \"x\"\n}", shapes)
                .map { it.message }
        )
    }

    /**
     * A value that an unclosed object or list read and closed before the break is reported as in a document that
     * parses: an item of an unclosed list, an object three unclosed objects deep, and an item of an unclosed `<` list
     */
    @Test
    fun testValueClosedInsideAnUnclosedObjectOrListIsReported() {
        val integers = "{ items: { type: integer } }"
        val xIsNoInteger = validateDocument("""[1, "x"]""", integers)
        assertEquals(1, xIsNoInteger.size, "got: $xIsNoInteger")
        assertEquals(xIsNoInteger, schemaDiagnostics("""[1, "x",""", integers))

        val deep = """
            { properties: { a: { properties: { b: { properties: { c: { properties: { n: { type: number } } } } } } } } }
        """.trimIndent()
        val closedDeep = """{"a": {"b": {"c": {"n": "x"}, "d": 1}}}"""
        val unclosedDeep = """{"a": {"b": {"c": {"n": "x"}, "d": 1,"""
        assertEquals(1, validateDocument(closedDeep, deep).size, "x is no number")
        assertEquals(validateDocument(closedDeep, deep), schemaDiagnostics(unclosedDeep, deep))

        val sizes = "{ properties: { sizes: { minItems: 3, items: { type: integer } } } }"
        val xOnly = validateDocument("sizes:\n  - x\n  - 2\n  - 3", sizes)
        assertEquals(1, xOnly.size, "x is no integer, got: $xOnly")
        assertEquals(xOnly, schemaDiagnostics("sizes: <\n  - x\n  - 2\n", sizes))
    }

    /**
     * Here the root closes despite the missing value, so `shape`, which closed before it, is reported on as in a
     * document that parses: its radius, with the other branches it tried beside it
     */
    @Test
    fun testValueThatParsedWholeIsValidatedAsInADocumentThatParses() {
        val shape = """"shape": {"kind": "circle", "radius": "notnumber"}"""
        val withoutTheBrokenPart = validateDocument("{$shape}", shapes)
        assertTrue(withoutTheBrokenPart.single().relatedInformation.isNotEmpty(), "got: $withoutTheBrokenPart")
        assertEquals(withoutTheBrokenPart, schemaDiagnostics("""{$shape, "other": }""", shapes))
    }

    /**
     * What the parser could not read may be exactly what an object lacks, so an object around a syntax error is not
     * reported as lacking anything: not the `radius` whose key is being typed, nor the `kind` whose value is.  A
     * `radius` whose list is still open is no number however the list ends, so that much is reported.
     */
    @Test
    fun testTruncatedObjectIsNotReportedForWhatItLacks() {
        val missingRadius = "Missing required properties in Circle: radius"
        assertTrue(validateDocument("shape:\n  kind: circle", shapes).any { it.message == missingRadius })
        assertEquals(
            listOf("Property 'radius': Expected one of: number, but got: array"),
            schemaDiagnostics("shape:\n  kind: circle\n  radius: [1,", shapes).map { it.message }
        )
        assertEquals(emptyList(), schemaDiagnostics("shape:\n  kind: circle\n  ra", shapes))

        val missingKind = "Missing required properties in Circle: kind"
        assertTrue(validateDocument("shape:\n  radius: 3", shapes).any { it.message == missingKind })
        assertEquals(emptyList(), schemaDiagnostics("shape:\n  radius: 3\n  kind: [circle,", shapes))
    }

    /**
     * `ag` is not a key until its `:` is typed, so the parser ends the object before it, and `ag` lies outside the
     * object it is being typed into.  That object still does not report a missing `age`, at the root, nested, as a
     * list item, or inside braces.
     */
    @Test
    fun testObjectIsNotReportedWhileAKeyIsTypedAfterIt() {
        val personNeedsAnAge = "{ properties: { person: { required: [age] } } }"
        assertEquals(emptyList(), schemaDiagnostics("name: x\nag", "{ required: [age] }"))
        assertEquals(emptyList(), schemaDiagnostics("person:\n  name: x\n  ag", personNeedsAnAge))
        assertEquals(emptyList(), schemaDiagnostics("- name: x\n  ag", "{ items: { required: [age] } }"))
        assertEquals(emptyList(), schemaDiagnostics("{\n  person:\n    name: x\n    ag\n}", personNeedsAnAge))
    }

    /** Braces end an object where they close it, as an end-dot does, so a key typed after them cannot complete it */
    @Test
    fun testClosedObjectIsReportedForAKeyTypedAfterIt() {
        val schema = "{ properties: { person: { required: [age] } } }"
        val withoutTheKey = validateDocument("person: { name: x }", schema)
        assertEquals(1, withoutTheKey.size, "the missing age, got: $withoutTheKey")
        assertEquals(withoutTheKey, schemaDiagnostics("person: { name: x }\nag", schema))

        val endedByADot = "person:\n  name: x\n  ."
        val withoutTheKeyAfterTheDot = validateDocument(endedByADot, schema)
        assertEquals(1, withoutTheKeyAfterTheDot.size, "the missing age, got: $withoutTheKeyAfterTheDot")
        assertEquals(withoutTheKeyAfterTheDot, schemaDiagnostics("$endedByADot\nag", schema))
    }

    /**
     * A `kind:` whose value is not typed yet does not make its object miss `kind`, while a wrong value elsewhere in
     * the document is still reported, as it is without the shape.
     */
    @Test
    fun testKeyWithoutAValueIsNotReportedAsMissing() {
        val schema = "{ properties: { size: { type: number }, shape: { required: [kind] } } }"
        val sizeOnly = validateDocument("size: big", schema)
        assertEquals(1, sizeOnly.size, "big is no number, got: $sizeOnly")
        assertEquals(sizeOnly, schemaDiagnostics("size: big\nshape:\n  kind:", schema))

        val sizeOnlyInJson = validateDocument("""{"size": "big"}""", schema)
        assertEquals(1, sizeOnlyInJson.size, "big is no number, got: $sizeOnlyInJson")
        assertEquals(sizeOnlyInJson, schemaDiagnostics("""{"size": "big", "shape": {"kind": }}""", schema))
    }

    /**
     * A decision that reads the broken part is not taken yet.  The `if` holds only while `kind` has no value, and
     * the circle branch leads only while `kind` has none, so neither reports on the values it would govern.
     */
    @Test
    fun testDecisionThatReadsTheBrokenPartIsNotReported() {
        val condition = """
            {
              if: { properties: { kind: { const: circle } } }
              then: { properties: { size: { type: number } } }
              else: { properties: { size: { type: string } } }
            }
        """.trimIndent()
        assertEquals(emptyList(), schemaDiagnostics("size: big\nkind:", condition))

        val union = """
            {
              properties: {
                shape: {
                  oneOf: [
                    { properties: { kind: { const: circle }, radius: { type: number } }, required: [kind] }
                    { properties: { kind: { const: label } }, required: [kind] }
                  ]
                }
              }
            }
        """.trimIndent()
        assertEquals(emptyList(), schemaDiagnostics("shape:\n  radius: big\n  kind:", union))
    }

    /**
     * KSON reads `radius: 3` as the value of `kind`, `other` as a property of `shape`, and `- apple` as the value of
     * the dash before it, as the deceptive indentation errors warn.  Where each of them belongs is in doubt, so none
     * is reported where KSON read it, while the wrong value beside it still is.
     */
    @Test
    fun testDeceptivelyIndentedPartIsNotReported() {
        val shape = """
            {
              properties: {
                shape: { properties: { size: { type: number }, kind: { type: string }, other: { type: string } } }
              }
            }
        """.trimIndent()
        val sizeOnly = validateDocument("shape:\n  size: big", shape)
        assertEquals(1, sizeOnly.size, "big is no number, got: $sizeOnly")
        assertEquals(sizeOnly, schemaDiagnostics("shape:\n  size: big\n  kind:\n  radius: 3", shape))
        assertEquals(sizeOnly, schemaDiagnostics("shape:\n  size: big\nother: 1", shape))

        val strings = "{ items: { type: string } }"
        val fiveOnly = validateDocument("- 5", strings)
        assertEquals(1, fiveOnly.size, "5 is no string, got: $fiveOnly")
        assertEquals(fiveOnly, schemaDiagnostics("- 5\n- \n- apple", strings))
    }

    /** A warning, such as the duplicate key `b`, does not hold back the value it is in */
    @Test
    fun testWarningDoesNotHoldBackTheValueItIsIn() {
        val schemaDiagnostics = schemaDiagnostics("a: { b: 1, b: 2 }\nd: [1,", "{ properties: { a: { required: [c] } } }")
        assertEquals(listOf(Range(0, 3, 0, 8)), schemaDiagnostics.map { it.range }, "got: $schemaDiagnostics")
    }

    @Test
    fun testSchemaErrorsBeforeAndAfterAMissingValueAreReported() {
        val schema = "{ properties: { a: { type: number }, c: { type: number } } }"
        val schemaDiagnostics = schemaDiagnostics("""{ a: "x", b: , c: "y" }""", schema)
        assertEquals(listOf(Range(0, 6, 0, 7), Range(0, 19, 0, 20)), schemaDiagnostics.map { it.range })
    }

    /**
     * An unclosed list runs to the end of the document, so it reads `c` as one of its items, and `c` is not
     * validated as a property.
     */
    @Test
    fun testUnclosedListReadsTheRestOfTheDocument() {
        val schema = "{ properties: { a: { type: number }, c: { type: number } } }"
        val document = """
            a: x
            b: [1,
            c: y
        """.trimIndent()
        assertEquals(listOf(Range(0, 3, 0, 4)), schemaDiagnostics(document, schema).map { it.range })
    }

    /**
     * The parser drops the `}`, which moves `small` from index 2 to index 1, where a number goes.  The report on
     * `small`, and on the list being too short, waits until the list parses; `big` keeps its index and is reported.
     */
    @Test
    fun testListItemsAfterADroppedItemAreNotReported() {
        val schema = """
            { properties: { sizes: { minItems: 3, items: [{ type: number }, { type: number }, { type: string }] } } }
        """.trimIndent()
        val document = """
            sizes:
              - big
              - }
              - small
        """.trimIndent()
        assertEquals(listOf(Range(1, 4, 1, 7)), schemaDiagnostics(document, schema).map { it.range })
    }

    /**
     * A document that parses gets exactly what [Kson.analyze] reports for it, schema violations and warnings alike,
     * each with the listings that explain it
     */
    @Test
    fun testDocumentsThatParseAreValidatedAsByAnalyze() {
        val person = "{ type: object, properties: { name: { type: string } }, required: [age] }"
        for ((schema, content) in listOf(
            person to "{ name: \"Alice\", age: 30 }",
            person to "{ name: 5 }",
            person to "{ name: \"Alice\", name: \"Bob\" }",
            shapes to "shape:\n  kind: circel\n  radius: 3",
            shapes to "shape:\n  kind: circle\n  radiuss: 3"
        )) {
            val schemaValidator = (Kson.parseSchema(schema) as SchemaResult.Success).schemaValidator
            val analyzed = Kson.analyze(content, null, schemaValidator).errors.map { message ->
                DiagnosticMessage(
                    message.headline,
                    DiagnosticSeverity.valueOf(message.severity.name),
                    rangeOf(message.start, message.end),
                    message.relatedInformation.map { DiagnosticRelatedInformation(it.message, rangeOf(it.start, it.end)) },
                    message.message
                )
            }
            assertEquals(analyzed, validateDocument(content, schema), content)
        }
    }

    private fun rangeOf(start: Position, end: Position) = Range(start.line, start.column, end.line, end.column)

    @Test
    fun testUnusableSchemaIsReportedAlongsideDocumentParseErrors() {
        val ksonDocWithError = "key: \"value\" extra"
        val diagnostics = validateDocument(ksonDocWithError)
        assertEquals(1, diagnostics.size)
        assertEquals(DiagnosticSeverity.ERROR, diagnostics[0].severity, "should be the Kson doc's parse error")

        val diagnosticsWithBrokenSchema = validateDocument(ksonDocWithError, schemaWithError)
        assertEquals(2, diagnosticsWithBrokenSchema.size)
        assertEquals(DiagnosticSeverity.ERROR, diagnosticsWithBrokenSchema[0].severity, "the unusable schema")
        assertEquals(
            diagnostics,
            diagnosticsWithBrokenSchema.drop(1),
            "the Kson doc's own diagnostics should be untouched by the schema report"
        )
    }

    @Test
    fun testValidDocumentWithUnusableSchemaReportsTheSchemaProblem() {
        val validKsonDoc = "key: \"value\""
        assertEquals(0, validateDocument(validKsonDoc).size, "this doc has nothing to report on its own")

        val diagnostics = validateDocument(validKsonDoc, schemaWithError)
        assertEquals(1, diagnostics.size)
        assertEquals(DiagnosticSeverity.ERROR, diagnostics[0].severity)
        assertEquals(
            Range(0, 0, 0, 0),
            diagnostics[0].range,
            "The problem is in the schema, so this diagnostic is anchored at the start of the document"
        )
    }

    /**
     * A schema can parse perfectly well and still describe no schema, which leaves the document just
     * as unvalidated as an unparseable schema does.
     */
    @Test
    fun testSchemaThatParsesButDescribesNoSchemaIsReported() {
        val diagnostics = validateDocument("key: \"value\"", schemaWithBadType)
        assertEquals(1, diagnostics.size)
        assertEquals(DiagnosticSeverity.ERROR, diagnostics[0].severity)
    }

    /**
     * A schema with KSON warnings that describes a legal schema may be used
     *
     * The document breaks the schema twice on purpose: an unusable schema is reported once
     * ([testSchemaWithSeveralProblemsIsReportedOnce]), so a second violation can only come from a
     * schema that ran.
     */
    @Test
    fun testSchemaWithWarningsInItsSourceIsStillUsed() {
        val schemaWithDuplicateKey =
            "{ type: object, type: object, properties: { a: { type: number }, b: { type: number } } }"
        val diagnostics = validateDocument("""{ a: "x", b: "y" }""", schemaWithDuplicateKey)
        assertEquals(
            2, diagnostics.size,
            "expected the document's schema violations to be reported, got: $diagnostics"
        )
    }

    /**
     * An empty schema file is a routine state on the way to writing one, and every document it governs
     * is unvalidated until it says something.
     */
    @Test
    fun testEmptySchemaIsReported() {
        val diagnostics = validateDocument("key: \"value\"", "")
        assertEquals(1, diagnostics.size)
        assertEquals(DiagnosticSeverity.ERROR, diagnostics[0].severity)
    }

    /**
     * However many problems a schema has, the document it governs gets a single report of it: the rest
     * are the schema author's business, and belong to the schema document rather than this one.
     */
    @Test
    fun testSchemaWithSeveralProblemsIsReportedOnce() {
        val schemaWithThreeProblems = "{ type: 5, minLength: \"nope\", required: 7 }"
        val diagnostics = validateDocument("key: \"value\"", schemaWithThreeProblems)
        assertEquals(1, diagnostics.size)
        assertEquals(DiagnosticSeverity.ERROR, diagnostics[0].severity)
    }

    @Test
    fun testNoSchemaReturnsOnlyParseErrors() {
        val diagnostics = validateDocument("key: \"value\" extra")
        assertEquals(1, diagnostics.size)
        assertEquals(DiagnosticSeverity.ERROR, diagnostics[0].severity)
    }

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

    /** One typo in the pinned value is one diagnostic, explained by what each branch found */
    @Test
    fun testATypoInAUnionsPinIsOneDiagnosticWithEachBranchAsRelatedInformation() {
        val diagnostics = validateDocument(
            """
                shape:
                  kind: circel
                  radius: 3
            """.trimIndent(),
            shapes
        )

        val diagnostic = diagnostics.single()
        assertEquals("Value must be one of: \"circle\", \"square\", \"tri\"", diagnostic.message)
        assertEquals(Range(1, 8, 1, 14), diagnostic.range)
        assertEquals(
            listOf(
                DiagnosticRelatedInformation("Value matches none of these sub-schemas:", Range(1, 2, 1, 7)),
                DiagnosticRelatedInformation("Circle: Value must be exactly equal to \"circle\"", Range(1, 8, 1, 14)),
                DiagnosticRelatedInformation("Square: Value must be exactly equal to \"square\"", Range(1, 8, 1, 14)),
                DiagnosticRelatedInformation(
                    "Square: Additional property 'radius' is not allowed. Allowed properties: kind, side",
                    Range(2, 2, 2, 8)
                ),
                DiagnosticRelatedInformation("Square: Missing required properties: side", Range(1, 2, 1, 7)),
                DiagnosticRelatedInformation("Tri: Value must be exactly equal to \"tri\"", Range(1, 8, 1, 14)),
                DiagnosticRelatedInformation(
                    "Tri: Additional property 'radius' is not allowed. Allowed properties: kind, base",
                    Range(2, 2, 2, 8)
                ),
                DiagnosticRelatedInformation("Tri: Missing required properties: base", Range(1, 2, 1, 7))
            ),
            diagnostic.relatedInformation
        )
        assertEquals(
            "Value must be one of: \"circle\", \"square\", \"tri\"\n" +
                "Value matches none of these sub-schemas: (2:3)\n" +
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
            diagnostic.messageWithRelatedInformation
        )
    }

    /** `kind: circle` chooses the circle: one diagnostic per mistake, the first explained by the other branches */
    @Test
    fun testAMisspelledKeyInAChosenBranchIsOneDiagnosticPerMistake() {
        val diagnostics = validateDocument(
            """
                shape:
                  kind: circle
                  radiuss: 3
            """.trimIndent(),
            shapes
        )

        assertEquals(
            listOf(
                "Additional property 'radiuss' is not allowed in Circle. Allowed properties: kind, radius" to
                    Range(2, 2, 2, 9),
                "Missing required properties in Circle: radius" to Range(1, 2, 1, 7)
            ),
            diagnostics.map { it.message to it.range }
        )
        assertEquals(
            listOf(
                "Other sub-schemas tried:",
                "Square: Value must be exactly equal to \"square\"",
                "Square: Additional property 'radiuss' is not allowed. Allowed properties: kind, side",
                "Square: Missing required properties: side",
                "Tri: Value must be exactly equal to \"tri\"",
                "Tri: Additional property 'radiuss' is not allowed. Allowed properties: kind, base",
                "Tri: Missing required properties: base"
            ),
            diagnostics[0].relatedInformation.map { it.message }
        )
        assertEquals(emptyList(), diagnostics[1].relatedInformation)
        assertEquals(diagnostics[1].message, diagnostics[1].messageWithRelatedInformation)
    }
}
