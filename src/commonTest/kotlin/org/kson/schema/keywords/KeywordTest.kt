package org.kson.schema.keywords

import kotlin.test.Test
import kotlin.test.assertNull
import kotlin.test.assertSame

class KeywordTest {
    private val firstTitle = Title("first")
    private val keywords = listOf(MinLength(1), firstTitle, Title("second"))

    @Test
    fun aKeywordListGivesItsFirstKeywordOfTheKindAskedFor() {
        assertSame(firstTitle, keywords.keyword<Title>())
    }

    @Test
    fun aKeywordListGivesNullForAKindItHasNone() {
        assertNull(keywords.keyword<Description>())
    }
}
