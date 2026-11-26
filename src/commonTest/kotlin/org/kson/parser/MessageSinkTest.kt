package org.kson.parser

import org.kson.parser.messages.MessageType
import kotlin.test.Test
import kotlin.test.assertEquals

class MessageSinkTest {
    private val here = Location(Coordinates(0, 0), Coordinates(0, 1), 0, 1)
    private val there = Location(Coordinates(1, 0), Coordinates(1, 1), 2, 3)

    private val listing = RelatedMessages(
        there,
        MessageType.SCHEMA_SUB_SCHEMA_ERRORS.create("- A:\n    - Value must be exactly equal to \"a\" (2:1)"),
        listOf(RelatedMessage(there, "A: Value must be exactly equal to \"a\""))
    )

    @Test
    fun testLoggingAnEqualMessageAddsWhatExplainsIt() {
        val sink = MessageSink()
        sink.error(here, MessageType.SCHEMA_FALSE_SCHEMA_ERROR.create())
        sink.error(there, MessageType.SCHEMA_NOT_VALIDATION_FAILED.create())
        sink.log(LoggedMessage(here, MessageType.SCHEMA_FALSE_SCHEMA_ERROR.create(), listOf(listing)))
        sink.log(LoggedMessage(here, MessageType.SCHEMA_FALSE_SCHEMA_ERROR.create(), listOf(listing)))

        val logged = sink.loggedMessages()
        assertEquals(
            listOf(MessageType.SCHEMA_FALSE_SCHEMA_ERROR, MessageType.SCHEMA_NOT_VALIDATION_FAILED),
            logged.map { it.message.type },
            "the explained message keeps its place"
        )
        assertEquals(listOf(listing), logged[0].related, "each explanation is kept once")
        assertEquals(emptyList(), logged[1].related)
    }

    @Test
    fun testTextReadersSeeEachListingWithItsPathAndWhereItsValueStarts() {
        val explained = LoggedMessage(
            here,
            MessageType.SCHEMA_FALSE_SCHEMA_ERROR.create(),
            listOf(listing, listing.foundIn("Inner").foundIn("Outer"))
        )

        assertEquals(
            "Schema always fails\n" +
                "Value matches none of these sub-schemas: (2:1)\n" +
                "- A:\n" +
                "    - Value must be exactly equal to \"a\" (2:1)\n" +
                "Outer: Inner: Value matches none of these sub-schemas: (2:1)\n" +
                "- A:\n" +
                "    - Value must be exactly equal to \"a\" (2:1)",
            explained.fullText()
        )
        assertEquals("Error:1.1 - 1.2, ${explained.fullText()}", LoggedMessage.print(listOf(explained)))
    }

    /** A reader that shows related messages beside the message sees what each listing lists, without its heading */
    @Test
    fun testRelatedMessagesGiveEachListingsEntriesWithItsPathAndRepeatNothing() {
        val explained = LoggedMessage(
            here,
            MessageType.SCHEMA_FALSE_SCHEMA_ERROR.create(),
            listOf(listing, listing.foundIn("Outer"), listing)
        )

        assertEquals(
            listOf(
                RelatedMessage(there, "A: Value must be exactly equal to \"a\""),
                RelatedMessage(there, "Outer: A: Value must be exactly equal to \"a\"")
            ),
            explained.relatedMessages()
        )
    }

    @Test
    fun testAnEntryKeepsWhereItsSchemaIsWhenNamedAfterItsPath() {
        val inSchema = Location(Coordinates(5, 2), Coordinates(7, 3), 40, 60)
        val branchListing = RelatedMessages(
            there,
            MessageType.SCHEMA_SUB_SCHEMA_ERRORS.create("- A:\n    - Value must be exactly equal to \"a\" (2:1)"),
            listOf(RelatedMessage(there, "A: Value must be exactly equal to \"a\"", inSchema))
        )

        assertEquals(
            listOf(RelatedMessage(there, "Outer: A: Value must be exactly equal to \"a\"", inSchema)),
            LoggedMessage(here, MessageType.SCHEMA_FALSE_SCHEMA_ERROR.create(), listOf(branchListing.foundIn("Outer")))
                .relatedMessages()
        )
    }
}
