package com.magd.tanweer.data.local

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class GroupChatPinnedMessagesDaoTest {
    private lateinit var database: TanweerDatabase
    private lateinit var dao: ChatDao

    @Before
    fun setUp() {
        database = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext<Context>(),
            TanweerDatabase::class.java
        ).allowMainThreadQueries().build()
        dao = database.chatDao()
    }

    @After
    fun tearDown() {
        if (::database.isInitialized) database.close()
    }

    private fun message(
        id: String,
        groupId: String,
        timestamp: Long,
        pinnedAt: Long?,
        isPinned: Boolean
    ) = ChatMessageEntity(
        id = id,
        groupId = groupId,
        senderId = "teacher",
        senderName = "Teacher",
        senderGradeSection = "10/A",
        text = "Pinned message $id",
        timestamp = timestamp,
        isPinned = isPinned,
        pinnedAt = pinnedAt
    )

    @Test
    fun pinnedSnapshotUsesPinTimeAndShowsAtMostFiveMessages() = runBlocking {
        val messages = (1L..7L).map { number ->
            message(
                id = "pin-$number",
                groupId = "group-a",
                timestamp = number * 10,
                pinnedAt = number * 100,
                isPinned = true
            )
        }
        dao.insertMessages(messages)

        val pins = dao.observePinnedMessages("group-a").first()

        assertEquals(5, pins.size)
        assertEquals(
            listOf("pin-7", "pin-6", "pin-5", "pin-4", "pin-3"),
            pins.map { it.id }
        )
        assertTrue(pins.all { it.isPinned && it.pinnedAt != null })
    }

    @Test
    fun replacingPinSnapshotClearsRemovedPinsOnlyWithinSelectedGroup() = runBlocking {
        dao.insertMessages(
            listOf(
                message("a-old", "group-a", 100, 1000, true),
                message("a-keep", "group-a", 200, 2000, true),
                message("b-keep", "group-b", 300, 3000, true)
            )
        )

        dao.replaceGroupMessagePins(
            groupId = "group-a",
            pinnedMessages = listOf(
                message("a-new", "group-a", 400, 4000, true)
            )
        )

        val groupA = dao.observePinnedMessages("group-a").first()
        val groupB = dao.observePinnedMessages("group-b").first()

        assertEquals(listOf("a-new"), groupA.map { it.id })
        assertEquals(listOf("b-keep"), groupB.map { it.id })

        val oldMessage = dao.getMessage("a-old")
        assertFalse(oldMessage?.isPinned ?: true)
        assertEquals(null, oldMessage?.pinnedAt)
    }

    @Test
    fun emptyAuthoritativeSnapshotClearsAllPinsForThatGroup() = runBlocking {
        dao.insertMessages(
            listOf(
                message("a-1", "group-a", 100, 1000, true),
                message("a-2", "group-a", 200, 2000, true)
            )
        )

        dao.replaceGroupMessagePins("group-a", emptyList())

        assertTrue(dao.observePinnedMessages("group-a").first().isEmpty())
        assertFalse(dao.getMessage("a-1")?.isPinned ?: true)
        assertFalse(dao.getMessage("a-2")?.isPinned ?: true)
    }
    @Test
    fun refreshingPinSnapshotPreservesLocalReceiptsReactionsAndAttachmentMetadata() = runBlocking {
        val cached = message("existing-message", "group-a", 500, null, false).copy(
            status = "READ_BY_ALL",
            recipientCount = 6,
            deliveredCount = 6,
            readCount = 5,
            readReceiptEligibleCount = 6,
            reactionsJson = "[{\"emoji\":\"👍\",\"count\":2}]",
            attachmentId = "attachment-1",
            attachmentFileName = "notes.pdf",
            attachmentMimeType = "application/pdf",
            attachmentFileSize = 4096L
        )
        dao.insertMessage(cached)

        val serverPin = message("existing-message", "group-a", 500, 9000, true).copy(
            text = "Server snapshot text"
        )
        dao.replaceGroupMessagePins("group-a", listOf(serverPin))

        val actual = dao.getGroupMessage("group-a", "existing-message")!!
        assertTrue(actual.isPinned)
        assertEquals(9000L, actual.pinnedAt)
        assertEquals("READ_BY_ALL", actual.status)
        assertEquals(6, actual.recipientCount)
        assertEquals(6, actual.deliveredCount)
        assertEquals(5, actual.readCount)
        assertEquals(6, actual.readReceiptEligibleCount)
        assertEquals("[{\"emoji\":\"👍\",\"count\":2}]", actual.reactionsJson)
        assertEquals("attachment-1", actual.attachmentId)
        assertEquals("notes.pdf", actual.attachmentFileName)
        assertEquals("application/pdf", actual.attachmentMimeType)
        assertEquals(4096L, actual.attachmentFileSize)
    }
}