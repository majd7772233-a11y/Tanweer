package com.magd.tanweer.data.local

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class GroupChatSearchDaoTest {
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
        senderId: String,
        text: String,
        timestamp: Long,
        fileName: String? = null,
        deletedAt: Long? = null,
        messageType: String = "USER"
    ) = ChatMessageEntity(
        id = id,
        groupId = groupId,
        senderId = senderId,
        senderName = senderId,
        senderGradeSection = "10/A",
        text = text,
        timestamp = timestamp,
        messageType = messageType,
        deletedAt = deletedAt,
        attachmentFileName = fileName
    )

    @Test
    fun searchIncludesTextAndAttachmentNamesButNeverLeaksOtherGroupsDeletedOrSystemMessages() = runBlocking {
        dao.insertMessages(
            listOf(
                message("a-text", "group-a", "sender-a", "Math homework chapter three", 300),
                message("a-file", "group-a", "sender-b", "", 250, fileName = "math-worksheet.pdf"),
                message("b-text", "group-b", "sender-a", "Math answer outside this group", 400),
                message("a-deleted", "group-a", "sender-a", "Math deleted answer", 350, deletedAt = 360),
                message("a-system", "group-a", "sender-a", "Math system event", 325, messageType = "SYSTEM"),
                message("a-other", "group-a", "sender-c", "Science homework", 200)
            )
        )

        val results = dao.searchCachedMessages(
            groupId = "group-a",
            query = "math",
            senderId = null,
            fromTimestamp = null,
            toTimestamp = null,
            limit = 25
        )

        assertEquals(listOf("a-text", "a-file"), results.map { it.id })
        assertTrue(results.all { it.groupId == "group-a" })
        assertTrue(results.none { it.deletedAt != null || it.messageType == "SYSTEM" })
    }

    @Test
    fun offlineSearchAppliesSenderAndDateFiltersAndHonoursLimit() = runBlocking {
        dao.insertMessages(
            listOf(
                message("m-4", "group-a", "sender-a", "Math revision", 400),
                message("m-3", "group-a", "sender-b", "Math exercise", 300),
                message("m-2", "group-a", "sender-a", "Math worksheet", 200),
                message("m-1", "group-a", "sender-a", "Math old homework", 100)
            )
        )

        val results = dao.searchCachedMessages(
            groupId = "group-a",
            query = "math",
            senderId = "sender-a",
            fromTimestamp = 150,
            toTimestamp = 450,
            limit = 1
        )

        assertEquals(1, results.size)
        assertEquals("m-4", results.single().id)
    }

    @Test
    fun cachedSearchIsScopedToExactGroupAndAttachmentSearchIsCaseInsensitive() = runBlocking {
        dao.insertMessages(
            listOf(
                message("a-pdf", "group-a", "sender-a", "", 100, fileName = "Chemistry-Notes.PDF"),
                message("b-pdf", "group-b", "sender-a", "", 200, fileName = "chemistry-notes.pdf")
            )
        )

        val results = dao.searchCachedMessages(
            groupId = "group-a",
            query = "CHEMISTRY",
            senderId = null,
            fromTimestamp = null,
            toTimestamp = null,
            limit = 25
        )

        assertEquals(listOf("a-pdf"), results.map { it.id })
    }
}