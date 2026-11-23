package org.kson.schema.validators

import org.kson.KsonCore
import org.kson.parser.messages.MessageType
import org.kson.value.EmbedBlock
import org.kson.value.KsonList
import org.kson.value.KsonValue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame

class SchemaAssertionTest {
    private fun value(source: String): KsonValue = assertNotNull(KsonCore.parseToAst(source).ksonValue, source)

    private fun failureTypes(assertion: SchemaAssertion, source: String): List<MessageType> =
        assertion.failures(value(source)).map { it.message.type }

    private val embedBlock = """
        %sql
          SELECT 1
        %%
    """.trimIndent()

    @Test
    fun aNumberAssertionPassesEveryOtherValue() {
        val minimum = MinimumValidator(5.0)

        assertEquals(listOf(MessageType.SCHEMA_VALUE_TOO_SMALL), failureTypes(minimum, "1"))
        for (other in listOf("a", "[1]", "a: 1", "true", "null", embedBlock)) {
            assertEquals(emptyList(), failureTypes(minimum, other), other)
        }
    }

    @Test
    fun anArrayAssertionPassesEveryOtherValue() {
        val minItems = MinItemsValidator(2)

        assertEquals(listOf(MessageType.SCHEMA_ARRAY_TOO_SHORT), failureTypes(minItems, "[1]"))
        for (other in listOf("a", "1", "a: 1", "true", "null", embedBlock)) {
            assertEquals(emptyList(), failureTypes(minItems, other), other)
        }
    }

    @Test
    fun anObjectAssertionReadsAnEmbedBlockAsItsObjectViewAndPassesEveryOtherValue() {
        val minProperties = MinPropertiesValidator(3)

        assertEquals(listOf(MessageType.SCHEMA_OBJECT_TOO_FEW_PROPERTIES), failureTypes(minProperties, "a: 1"))
        assertEquals(
            MessageType.SCHEMA_OBJECT_TOO_FEW_PROPERTIES.create("3", "2"),
            minProperties.failures(value(embedBlock)).single().message
        )
        for (other in listOf("a", "1", "[1]", "true", "null")) {
            assertEquals(emptyList(), failureTypes(minProperties, other), other)
        }
    }

    @Test
    fun anAssertionChecksTheValueOfItsTypeAndNothingInAValueOfAnotherType() {
        val embed = value(embedBlock) as EmbedBlock
        val list = value("[1]") as KsonList

        assertSame(embed.embedContent, MaxLengthValidator(3).checkedValue(embed))
        assertSame(list, MinItemsValidator(2).checkedValue(list))
        assertEquals(embed.asKsonObject(), MinPropertiesValidator(3).checkedValue(embed))
        assertSame(embed, ConstValidator(list).checkedValue(embed))
        for (assertion in listOf(MinimumValidator(5.0), MinItemsValidator(2), MaxLengthValidator(3))) {
            assertNull(assertion.checkedValue(value("a: 1")), assertion::class.simpleName)
        }
    }

    @Test
    fun aStringAssertionReadsAnEmbedBlocksContentAndPassesEveryOtherValue() {
        val maxLength = MaxLengthValidator(3)

        assertEquals(listOf(MessageType.SCHEMA_STRING_LENGTH_TOO_LONG), failureTypes(maxLength, "abcd"))
        assertEquals(
            MessageType.SCHEMA_STRING_LENGTH_TOO_LONG.create("3", "10"),
            maxLength.failures(value(embedBlock)).single().message
        )
        for (other in listOf("1", "[1]", "a: 1", "true", "null")) {
            assertEquals(emptyList(), failureTypes(maxLength, other), other)
        }
    }
}
