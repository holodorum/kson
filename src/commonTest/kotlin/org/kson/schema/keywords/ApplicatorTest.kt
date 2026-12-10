package org.kson.schema.keywords

import org.kson.KsonCore
import org.kson.schema.IndexedSchemaDocuments
import org.kson.schema.JsonBooleanSchema
import org.kson.schema.JsonObjectSchema
import org.kson.schema.JsonSchema
import org.kson.schema.MalformedSchema
import org.kson.schema.SchemaDocument
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame

class ApplicatorTest {
    private fun indexed(schema: String) =
        IndexedSchemaDocuments(SchemaDocument(assertNotNull(KsonCore.parseToAst(schema).ksonValue)))

    private fun rootOf(schema: String): JsonSchema = indexed(schema).rootSchema

    private inline fun <reified K> JsonSchema.keyword(): K = keywords.filterIsInstance<K>().single()

    private fun JsonSchema.forProperty(name: String): List<JsonSchema> =
        keywords.filterIsInstance<ChildApplicator>().flatMap { it.forProperty(name) }

    private fun JsonSchema.forItem(index: Int): List<JsonSchema> =
        keywords.filterIsInstance<ChildApplicator>().flatMap { it.forItem(index) }

    private fun titlesOf(schemas: List<JsonSchema>) = schemas.map { assertIs<JsonObjectSchema>(it).title }

    private val objectSchema = rootOf(
        """
            properties: { name: { title: named } }
            patternProperties: { '^n': { title: 'starts with n' }, 'e$': { title: 'ends with e' } }
            additionalProperties: { title: additional }
        """.trimIndent()
    )

    @Test
    fun aNamedPropertyGetsItsSchemaAndThoseOfEveryPatternItMatches() {
        assertEquals(listOf("named", "starts with n", "ends with e"), titlesOf(objectSchema.forProperty("name")))
    }

    @Test
    fun aPropertyMatchingOnlyPatternsGetsTheirSchemas() {
        assertEquals(listOf("starts with n"), titlesOf(objectSchema.forProperty("nap")))
    }

    @Test
    fun anyOtherPropertyGetsTheAdditionalPropertiesSchema() {
        assertEquals(listOf("additional"), titlesOf(objectSchema.forProperty("other")))
    }

    @Test
    fun aBooleanAdditionalPropertiesIsASchemaToo() {
        assertIs<JsonBooleanSchema>(rootOf("additionalProperties: false").forProperty("any").single())
    }

    @Test
    fun noPropertyValueGetsThePropertyNamesSchema() {
        assertEquals(emptyList(), rootOf("propertyNames: { maxLength: 3 }").forProperty("abc"))
    }

    @Test
    fun aPropertyStillGetsItsSchemaWhenThatIsNoSchema() {
        val schema = rootOf("{ properties: { name: 42 }, additionalProperties: { title: additional } }")
        assertIs<MalformedSchema>(schema.forProperty("name").single())
    }

    @Test
    fun aLeadingItemGetsTheSchemaAtItsPositionAndLaterItemsTheOneAfterThem() {
        val tuple = rootOf("{ items: [{ title: first }, { title: second }], additionalItems: { title: rest } }")
        assertEquals(listOf("first"), titlesOf(tuple.forItem(0)))
        assertEquals(listOf("second"), titlesOf(tuple.forItem(1)))
        assertEquals(listOf("rest"), titlesOf(tuple.forItem(2)))
        assertEquals(listOf("rest"), titlesOf(tuple.forItem(7)))
    }

    @Test
    fun anItemPastTheLeadingOnesGetsNoSchemaWithoutAdditionalItems() {
        assertEquals(emptyList(), rootOf("{ items: [{ title: first }] }").forItem(1))
    }

    @Test
    fun everyItemGetsASingleItemsSchema() {
        val list = rootOf("{ items: { title: each }, additionalItems: { title: ignored }, contains: { title: some } }")
        assertEquals(listOf("each"), titlesOf(list.forItem(0)))
        assertEquals(listOf("each"), titlesOf(list.forItem(5)))
    }

    @Test
    fun aBranchKeepsItsPositionWhenAnEarlierOneIsNoSchema() {
        for (keyword in listOf("anyOf", "oneOf")) {
            val branches = rootOf($$"$$keyword: [{ '$ref': '#/missing' }, { title: second }]")
                .keyword<BranchingApplicator>().branches
            assertEquals(true, branches[0].isNoSchema)
            assertEquals("second", assertIs<JsonObjectSchema>(branches[1]).title)
        }
    }

    @Test
    fun anIfHoldsTheElseBesideItAndNoThenWhereTheSchemaHasNone() {
        val conditional = rootOf("{ if: { title: condition }, else: { title: otherwise } }").keyword<If>()
        assertNull(conditional.then)
        assertEquals("otherwise", assertIs<JsonObjectSchema>(conditional.`else`).title)
    }

    @Test
    fun aKeywordHoldsTheSchemasReadAtTheirPlaces() {
        val indexedDocuments = indexed(
            $$"""
                properties: { a: { title: a } }
                dependencies: { a: { title: dependent }, b: [a] }
                allOf: [{ '$ref': '#/properties/a' }]
            """.trimIndent()
        )
        val root = indexedDocuments.rootSchema
        fun at(vararg tokens: String) = indexedDocuments.schemaAt(indexedDocuments.rootPlace.below(tokens.toList()))

        assertSame(at("properties", "a"), root.keyword<Properties>().byName.values.single())
        assertSame(at("dependencies", "a"), root.keyword<DependentSchemas>().byProperty.values.single())
        val member = root.keyword<AllOf>().members.single()
        assertSame(at("allOf", "0"), member)
        val ref = member.keyword<Ref>()
        assertSame(at("properties", "a"), ref.target)
    }
}
