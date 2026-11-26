package org.kson

import org.kson.tooling.KsonTooling
import kotlin.test.Test
import kotlin.test.assertEquals

private const val CARET = "<caret>"

class InstancePointerTest {
    /** Returns the pointer [KsonTooling.getInstancePointerAtLocation] gives at the `<caret>` in [documentWithCaret] */
    private fun pointerAtCaret(documentWithCaret: String): String {
        val caret = documentWithCaret.indexOf(CARET)
        require(caret >= 0) { "Document must contain $CARET" }
        val beforeCaret = documentWithCaret.take(caret)
        val line = beforeCaret.count { it == '\n' }
        val column = caret - (beforeCaret.lastIndexOf('\n') + 1)
        val document = KsonTooling.parse(documentWithCaret.replace(CARET, ""))
        return KsonTooling.getInstancePointerAtLocation(document, line, column)
    }

    @Test
    fun positionsResolveToTheInnermostValueAndKeysOrIndentationToTheirObject() {
        assertEquals("/cluster/node", pointerAtCaret("""
            {
              "cluster": {
                "node": {
             <caret>     "enabled": false
                }
              }
            }
        """.trimIndent()))
        assertEquals("/cluster/node", pointerAtCaret("""{"cluster": {"node": {"en<caret>abled": false}}}"""))
        assertEquals("/cluster/node/enabled", pointerAtCaret("""{"cluster": {"node": {"enabled": <caret>false}}}"""))
        assertEquals("/cluster/node/enabled", pointerAtCaret("""{"cluster": {"node": {"enabled": false<caret>}}}"""))
        assertEquals("/cluster", pointerAtCaret("""{"cluster": {<caret>"node": {"enabled": false}}}"""))
        assertEquals("", pointerAtCaret("{\n<caret>  \"cluster\": {}\n}"))
        assertEquals("", pointerAtCaret("{\n  \"cluster\": {}\n<caret>}"))
        assertEquals("", pointerAtCaret("{\"cluster\": {}}\n<caret>"))
    }

    @Test
    fun listItemsAreNamedByIndexAndKeysAreEscaped() {
        assertEquals("/list/0", pointerAtCaret("""{"list": [<caret>1, {"a/b": {"m~n": true}}]}"""))
        assertEquals("/list", pointerAtCaret("""{"list": [1,<caret> {"a/b": {"m~n": true}}]}"""))
        assertEquals("/list/1", pointerAtCaret("""{"list": [1, {"a/<caret>b": {"m~n": true}}]}"""))
        assertEquals("/list/1/a~1b/m~0n", pointerAtCaret("""{"list": [1, {"a/b": {"m~n": t<caret>rue}}]}"""))
    }

    @Test
    fun aQuotedStringIncludesItsQuotes() {
        assertEquals("/name", pointerAtCaret("""{"name": <caret>"Alice"}"""))
        assertEquals("/name", pointerAtCaret("""{"name": "Alice"<caret>}"""))
        assertEquals("/name", pointerAtCaret("""{"name": ""<caret>}"""))
        assertEquals("/name", pointerAtCaret("name: 'Alice'<caret>"))
        assertEquals("", pointerAtCaret("""{"name":<caret> "Alice"}"""))
        assertEquals("", pointerAtCaret("""{<caret>"name": "Alice"}"""))
    }

    @Test
    fun anObjectOrDashListWithoutBracesOrBracketsStartsAtItsFirstKeyOrDash() {
        assertEquals("", pointerAtCaret("cluster:\n<caret>  a: 1\n  b: 2"))
        assertEquals("/cluster", pointerAtCaret("cluster:\n  a: 1\n<caret>  b: 2"))
        assertEquals("", pointerAtCaret("servers:\n<caret>  - port: 80\n  - port: 81"))
        assertEquals("/servers", pointerAtCaret("servers:\n  - port: 80\n<caret>  - port: 81"))
    }

    @Test
    fun anEmptyDocumentIsTheWholeDocument() {
        assertEquals("", pointerAtCaret(CARET))
    }
}
