package com.magd.tanweer.data.local

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.first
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
class GroupChatAttachmentDaoTest {
    private lateinit var database: TanweerDatabase
    private lateinit var dao: GroupChatAttachmentDao

    @Before
    fun setUp() {
        database = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext<Context>(),
            TanweerDatabase::class.java
        ).allowMainThreadQueries().build()
        dao = database.groupChatAttachmentDao()
    }

    @After
    fun tearDown() {
        if (::database.isInitialized) database.close()
    }

    @Test
    fun pendingGroupAttachmentsPersistBytesAndNeverCrossAccountOrGroup() = runBlocking {
        val bytesA = byteArrayOf(1, 2, 3, 4)
        val bytesB = byteArrayOf(9, 8, 7)
        val bytesOtherGroup = byteArrayOf(5, 5, 5)
        dao.upsertPendingAttachment(
            CachedGroupAttachmentOutboxEntity(
                accountId = "account-a", clientNonce = "shared-nonce",
                groupId = "group-a", fileName = "first.pdf", mimeType = "application/pdf",
                bytes = bytesA, createdAt = 100L, status = "FAILED"
            )
        )
        dao.upsertPendingAttachment(
            CachedGroupAttachmentOutboxEntity(
                accountId = "account-b", clientNonce = "shared-nonce",
                groupId = "group-a", fileName = "second.pdf", mimeType = "application/pdf",
                bytes = bytesB, createdAt = 101L, status = "PENDING"
            )
        )
        dao.upsertPendingAttachment(
            CachedGroupAttachmentOutboxEntity(
                accountId = "account-a", clientNonce = "other-group-nonce",
                groupId = "group-b", fileName = "third.pdf", mimeType = "application/pdf",
                bytes = bytesOtherGroup, createdAt = 102L, status = "PENDING"
            )
        )

        val accountAGroupA = dao.observePendingAttachments("account-a", "group-a").first()
        val accountBGroupA = dao.observePendingAttachments("account-b", "group-a").first()
        assertEquals(1, accountAGroupA.size)
        assertEquals(1, accountBGroupA.size)
        assertTrue(accountAGroupA.single().bytes.contentEquals(bytesA))
        assertTrue(accountBGroupA.single().bytes.contentEquals(bytesB))
        assertTrue(dao.getPendingAttachments("account-a", "group-b").single().bytes.contentEquals(bytesOtherGroup))
        assertTrue(dao.observePendingAttachments("account-c", "group-a").first().isEmpty())
        assertEquals(3, dao.countPendingAttachments("account-a") + dao.countPendingAttachments("account-b"))

        dao.updatePendingAttachmentStatus("account-a", "shared-nonce", "UPLOADING")
        assertEquals("UPLOADING", dao.getPendingAttachments("account-a", "group-a").single().status)
        dao.deletePendingAttachment("account-a", "shared-nonce")
        assertTrue(dao.observePendingAttachments("account-a", "group-a").first().isEmpty())
        assertEquals("PENDING", dao.getPendingAttachments("account-b", "group-a").single().status)
        assertTrue(dao.getPendingAttachments("account-a", "group-b").single().bytes.contentEquals(bytesOtherGroup))
    }
}
