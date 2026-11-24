package org.kson

import org.kson.parser.Location
import org.kson.parser.messages.MessageType.*
import kotlin.test.Test

class KsonCoreTestListError : KsonCoreTestError {
    @Test
    fun testUnclosedDelimitedDashList() {
        assertParserRejectsSource("<", listOf(LIST_NO_CLOSE))
    }

    @Test
    fun testDanglingListDash() {
        assertParserRejectsSource("-", listOf(DANGLING_LIST_DASH))
        assertParserRejectsSource("- ", listOf(DANGLING_LIST_DASH))
        assertParserRejectsSource("""
            - 2
            - 4
            - 
        """.trimIndent(), listOf(DANGLING_LIST_DASH))
    }

    @Test
    fun testDanglingListDashBeforeClosingDelimiter() {
        // the closer of the innermost delimited list or object closes it, rather than being the dash's value
        assertParserRejectsSource("< - >", listOf(DANGLING_LIST_DASH))
        assertParserRejectsSource("[ - ]", listOf(DANGLING_LIST_DASH))
        assertParserRejectsSource("{ x: - }", listOf(DANGLING_LIST_DASH))
        // a closer only an outer object is waiting for is still the dash's value, as a stray closer, so neither closes
        assertParserRejectsSource("{ x: < - }", listOf(OBJECT_NO_CLOSE, LIST_NO_CLOSE, OBJECT_NO_OPEN))
        // as is a closer nothing is waiting for
        assertParserRejectsSource("< - ] >", listOf(LIST_NO_OPEN))
    }

    @Test
    fun testUnclosedListError() {
        assertParserRejectsSourceWithLocation("[", listOf(LIST_NO_CLOSE), listOf(Location.create(0, 0, 0, 1, 0, 1)))
        assertParserRejectsSource("[1,2,", listOf(LIST_NO_CLOSE))
    }

    @Test
    fun testEachUnclosedListIsReportedFromItsOpenerToTheEnd() {
        assertParserRejectsSourceWithLocation(
            "[[[1,",
            listOf(LIST_NO_CLOSE, LIST_NO_CLOSE, LIST_NO_CLOSE),
            listOf(
                Location.create(0, 0, 0, 5, 0, 5),
                Location.create(0, 1, 0, 5, 1, 5),
                Location.create(0, 2, 0, 5, 2, 5)
            )
        )
        assertParserRejectsSourceWithLocation(
            "< - < - < - 1",
            listOf(LIST_NO_CLOSE, LIST_NO_CLOSE, LIST_NO_CLOSE),
            listOf(
                Location.create(0, 0, 0, 13, 0, 13),
                Location.create(0, 4, 0, 13, 4, 13),
                Location.create(0, 8, 0, 13, 8, 13)
            )
        )
        assertParserRejectsSourceWithLocation(
            "a: [{b: [1, 2",
            listOf(LIST_NO_CLOSE, OBJECT_NO_CLOSE, LIST_NO_CLOSE),
            listOf(
                Location.create(0, 3, 0, 13, 3, 13),
                Location.create(0, 4, 0, 13, 4, 13),
                Location.create(0, 8, 0, 13, 8, 13)
            )
        )
        assertParserRejectsSourceWithLocation(
            "[\\{a: 1",
            listOf(LIST_NO_CLOSE, ILLEGAL_CHARACTERS, OBJECT_NO_CLOSE),
            listOf(
                Location.create(0, 0, 0, 7, 0, 7),
                Location.create(0, 1, 0, 2, 1, 2),
                Location.create(0, 2, 0, 7, 2, 7)
            )
        )
    }

    @Test
    fun testDashListIsUnclosedWhereAnythingButItsOwnCloserFollowsIt() {
        assertParserRejectsSourceWithLocation(
            "{a: < - 1, b: 2}",
            listOf(LIST_NO_CLOSE),
            listOf(Location.create(0, 4, 0, 9, 4, 9))
        )
    }

    @Test
    fun testUnopenedListError() {
        assertParserRejectsSource("]", listOf(LIST_NO_OPEN))
        assertParserRejectsSource("key: ]", listOf(LIST_NO_OPEN))
    }

    @Test
    fun testInvalidColonInList() {
        assertParserRejectsSource("[key: 1, :]", listOf(LIST_INVALID_ELEM))
    }

    @Test
    fun testInvalidListElementError() {
        assertParserRejectsSource("[} 1]", listOf(OBJECT_NO_OPEN))
    }

    @Test
    fun testIllegalCharactersBeforeAnElementInError() {
        assertParserRejectsSourceWithLocation(
            "- \\{a: 1",
            listOf(ILLEGAL_CHARACTERS, OBJECT_NO_CLOSE),
            listOf(Location.create(0, 2, 0, 3, 2, 3), Location.create(0, 3, 0, 8, 3, 8))
        )
        assertParserRejectsSourceWithLocation(
            "- \\1.2.3",
            listOf(ILLEGAL_CHARACTERS, INVALID_DIGITS),
            listOf(Location.create(0, 2, 0, 3, 2, 3), Location.create(0, 3, 0, 8, 3, 8))
        )
        assertParserRejectsSourceWithLocation(
            "[\\1.2.3]",
            listOf(ILLEGAL_CHARACTERS, INVALID_DIGITS),
            listOf(Location.create(0, 1, 0, 2, 1, 2), Location.create(0, 2, 0, 7, 2, 7))
        )
        assertParserRejectsSourceWithLocation(
            "[\\:]",
            listOf(ILLEGAL_CHARACTERS, LIST_INVALID_ELEM),
            listOf(Location.create(0, 1, 0, 2, 1, 2), Location.create(0, 2, 0, 3, 2, 3))
        )
    }

    @Test
    fun testUnopenedDashListError() {
        assertParserRejectsSource(">", listOf(LIST_NO_OPEN))
    }

    @Test
    fun testIllegalListNesting() {
        // test six nested lists with a nesting limit of 5
        assertParserRejectsSource("[[[[[[]]]]]]", listOf(MAX_NESTING_LEVEL_EXCEEDED), 5)

        // test 157 nested lists with a nesting limit of 156
        assertParserRejectsSource("""
            [[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[
            [[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[
            [[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[
            [[[[[[[
        """.trimIndent(), listOf(MAX_NESTING_LEVEL_EXCEEDED), 156)

        // same test as above, but with dashed sub-lists sprinkled in
        assertParserRejectsSource("""
            [[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[ - [
            [[[[[[[[[ - 1 - 2 - [[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[
            [[[[[[[[[[[[[[[[[[ - 3 - [[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[
            [[[[[[[
        """.trimIndent(), listOf(MAX_NESTING_LEVEL_EXCEEDED), 156)
    }

    @Test
    fun testIgnoredEndDotError() {
        assertParserRejectsSource("""
            <
              - "sub-list elem 1"
              - "sub-list elem 2" =
              - "sub-list elem 3" =
              - "sub-list elem 4"
            >
            """.trimIndent(),
            listOf(IGNORED_DASH_LIST_END_DASH, IGNORED_DASH_LIST_END_DASH)
        )
    }
}
