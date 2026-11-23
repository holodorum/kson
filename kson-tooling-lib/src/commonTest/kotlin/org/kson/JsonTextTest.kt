package org.kson

import org.kson.tooling.instancecontext.JsonText
import org.kson.value.KsonString
import org.kson.value.KsonValue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class JsonTextTest {
    private fun value(kson: String): KsonValue = assertNotNull(KsonCore.parseToAst(kson).ksonValue, kson)

    @Test
    fun stringsEscapeWhatJsonRequiresAndUnpairedSurrogatesOnly() {
        // built at run time, as Kotlin/JS keeps the string constants of a file it doesn't recompile as UTF-8, which
        // turns an unpaired surrogate into `?`
        val unpaired = charArrayOf('\ud800', ' ', '\udc00', ' ', '\udc00', '\ud800').concatToString()
        assertEquals("\"plain 雪🚀\"", JsonText.string("plain 雪🚀"))
        assertEquals("\"a\\\"b\\\\c\"", JsonText.string("a\"b\\c"))
        assertEquals("\"\\n\\r\\t\\u0000\\u001f\"", JsonText.string("\n\r\t\u0000\u001f"))
        assertEquals("\"\\ud800 \\udc00 \\udc00\\ud800\"", JsonText.string(unpaired))
        for (text in listOf("plain 雪🚀", "a\"b\\c", "\n\r\t\u0000\u001f", unpaired)) {
            assertEquals(text, (value(JsonText.string(text)) as KsonString).value)
        }
    }

    @Test
    fun literalsAreCompactJsonInDocumentOrder() {
        assertEquals(
            """{"b":[1,2.5e3,true,null],"a":{"c":"x"}}""",
            JsonText.literal(value("""{ "b": [1, 2.5e3, true, null], "a": { "c": "x" } }"""))
        )
    }

    @Test
    fun anEmbedBlockIsTheStringOfItsContent() {
        assertEquals("\"select 1\\nfrom t\"", JsonText.literal(value("%sql\nselect 1\nfrom t\n%%")))
    }

    @Test
    fun anExcerptThatFitsIsTheWholeLiteral() {
        val schema = value("""{ "type": "object", "required": ["a"] }""")

        val excerpt = JsonText.excerpt(schema, 200)

        assertTrue(excerpt.whole)
        assertEquals(JsonText.literal(schema), excerpt.text)
    }

    @Test
    fun longStringsAreCutBeforeAnyContainerCollapses() {
        val excerpt = JsonText.excerpt(value("""{ "description": "${"d".repeat(200)}" }"""), 150)

        assertFalse(excerpt.whole)
        assertEquals("{\"description\":\"${"d".repeat(120)}\"…}", excerpt.text)
    }

    @Test
    fun deeperContainersCollapseBeforeShallowerOnes() {
        val nested = value("""{ "a": { "b": { "c": { "d": 1, "e": 2 } } }, "f": [1, 2, 3] }""")

        assertEquals("""{"a":{"b":{"c":{…2 keys}}},"f":[1,2,3]}""", JsonText.excerpt(nested, 40).text)
        assertEquals("""{"a":{"b":{…1 key}},"f":[1,2,3]}""", JsonText.excerpt(nested, 35).text)
    }

    @Test
    fun whenNoCollapseFitsTheFirstMembersAreKeptWithACountOfTheRest() {
        val wide = value("""{ "one": { "x": 1, "y": 2, "z": 3 }, "two": [1, 2] }""")

        assertEquals("""{"one":{…3 keys},…+1 key}""", JsonText.excerpt(wide, 30).text)
        assertEquals("""[{…3 keys},…+1 item]""", JsonText.excerpt(value("""[{ "x": 1, "y": 2, "z": 3 }, [1, 2]]"""), 21).text)
    }

    @Test
    fun aCutStringKeepsASurrogatePairWhole() {
        val text = "a".repeat(119) + "🚀" + "b".repeat(100)

        assertEquals("\"${"a".repeat(119)}\"…", JsonText.excerpt(value("\"$text\""), 150).text)
    }
}
