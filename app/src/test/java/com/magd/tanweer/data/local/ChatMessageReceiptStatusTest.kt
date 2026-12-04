package com.magd.tanweer.data.local

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ChatMessageReceiptStatusTest {
    private lateinit var database: TanweerDatabase

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = Room.inMemoryDatabaseBuilder(context, TanweerDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() {
        database.close()
    }

    private fun message(id: String) = ChatMessageEntity(
        id = id,
        groupId = "group-1",
        senderId = "sender-1",
        senderName = "Sender",
        senderGradeSection = "A",
        text = "Hello",
        timestamp = 1L,
        status = "SENT_TO_SERVER"
    )

    @Test
    fun `delayed server ACK cannot downgrade a delivered message`() = runBlocking {
        database.chatDao().insertMessage(message("delivered-1"))
        database.chatDao().updateMessageReceipts("delivered-1", "DELIVERED_TO_ALL", 2, 2, 0, 2)

        database.chatDao().updateMessageStatusUnlessReceiptConfirmed("delivered-1", "SENT_TO_SERVER")

        val saved = database.chatDao().getMessages("group-1").first().single()
        assertEquals("DELIVERED_TO_ALL", saved.status)
        assertEquals(2, saved.deliveredCount)
    }

    @Test
    fun `stale delivery broadcast cannot downgrade a read message`() = runBlocking {
        database.chatDao().insertMessage(message("read-1"))
        database.chatDao().updateMessageReceipts("read-1", "READ_BY_ALL", 2, 2, 2, 2)

        database.chatDao().updateMessageReceipts("read-1", "DELIVERED_TO_ALL", 2, 2, 1, 2)

        val saved = database.chatDao().getMessages("group-1").first().single()
        assertEquals("READ_BY_ALL", saved.status)
    }
}
