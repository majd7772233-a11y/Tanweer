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
class PrivateChatDaoTest {
    private lateinit var database: TanweerDatabase
    private lateinit var dao: PrivateChatDao

    @Before
    fun setUp() {
        database = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext<Context>(),
            TanweerDatabase::class.java
        ).allowMainThreadQueries().build()
        dao = database.privateChatDao()
    }

    @After
    fun tearDown() {
        if (::database.isInitialized) database.close()
    }

    @Test
    fun privateConversationAndMessageCachesAreAccountScoped() = runBlocking {
        dao.upsertConversations(
            listOf(
                conversation("account-a", "peer-a", "Peer A"),
                conversation("account-b", "peer-b", "Peer B")
            )
        )
        dao.upsertMessages(
            listOf(
                message("account-a", "message-a", "peer-a", "shared-nonce"),
                message("account-b", "message-b", "peer-b", "shared-nonce")
            )
        )

        assertEquals("Peer A", dao.observeConversations("account-a").first().single().peerName)
        assertEquals("Peer B", dao.observeConversations("account-b").first().single().peerName)
        assertTrue(dao.observeConversations("account-c").first().isEmpty())
        assertEquals("message-a", dao.observeMessages("account-a", "conversation").first().single().id)
        assertEquals("message-b", dao.observeMessages("account-b", "conversation").first().single().id)
        assertTrue(dao.observeMessages("account-c", "conversation").first().isEmpty())
    }

    @Test
    fun readMarkersAndPendingRetriesNeverCrossAccountBoundary() = runBlocking {
        dao.upsertMessages(
            listOf(
                message("account-a", "in-a", "peer-a", "nonce-in-a", "SENT_TO_SERVER"),
                message("account-b", "in-b", "peer-b", "nonce-in-b", "SENT_TO_SERVER"),
                message("account-a", "pending-a", "account-a", "nonce-pending-a", "FAILED")
            )
        )
        assertEquals(1, dao.getPendingMessages("account-a", "conversation").size)
        assertTrue(dao.getPendingMessages("account-b", "conversation").isEmpty())

        dao.markIncomingRead("account-a", "conversation", 500L)
        val accountAMessage = dao.observeMessages("account-a", "conversation").first()
            .first { it.id == "in-a" }
        val accountBMessage = dao.observeMessages("account-b", "conversation").first().single()
        assertEquals(500L, accountAMessage.readAt)
        assertEquals(500L, accountAMessage.deliveredAt)
        assertEquals(null, accountBMessage.readAt)
        assertEquals(null, accountBMessage.deliveredAt)
    }

    @Test
    fun pendingAttachmentOutboxPersistsBytesAndIsScopedByAccountAndNonce() = runBlocking {
        val firstBytes = byteArrayOf(1, 2, 3, 4)
        val otherBytes = byteArrayOf(9, 8, 7)
        dao.upsertPendingAttachment(
            CachedPrivateAttachmentOutboxEntity(
                accountId = "account-a",
                clientNonce = "same-nonce",
                conversationId = "conversation-a",
                fileName = "first.pdf",
                mimeType = "application/pdf",
                bytes = firstBytes,
                createdAt = 100L,
                status = "FAILED"
            )
        )
        dao.upsertPendingAttachment(
            CachedPrivateAttachmentOutboxEntity(
                accountId = "account-b",
                clientNonce = "same-nonce",
                conversationId = "conversation-b",
                fileName = "second.pdf",
                mimeType = "application/pdf",
                bytes = otherBytes,
                createdAt = 101L,
                status = "PENDING"
            )
        )

        val accountA = dao.observePendingAttachments("account-a", "conversation-a").first()
        val accountB = dao.observePendingAttachments("account-b", "conversation-b").first()
        assertEquals(1, accountA.size)
        assertEquals(1, accountB.size)
        assertTrue(accountA.single().bytes.contentEquals(firstBytes))
        assertTrue(accountB.single().bytes.contentEquals(otherBytes))
        assertEquals(2, dao.countPendingAttachments("account-a") + dao.countPendingAttachments("account-b"))

        dao.updatePendingAttachmentStatus("account-a", "same-nonce", "UPLOADING")
        assertEquals("UPLOADING", dao.getPendingAttachments("account-a", "conversation-a").single().status)
        dao.deletePendingAttachment("account-a", "same-nonce")

        assertTrue(dao.observePendingAttachments("account-a", "conversation-a").first().isEmpty())
        val remaining = dao.observePendingAttachments("account-b", "conversation-b").first().single()
        assertEquals("same-nonce", remaining.clientNonce)
        assertTrue(remaining.bytes.contentEquals(otherBytes))
        assertEquals("PENDING", remaining.status)
    }

    @Test
    fun deletingOwnAttachmentTombstonesOnlyTheMatchingAccountMessage() = runBlocking {
        val outgoing = message("account-a", "attachment-message", "account-a", "attachment-nonce")
            .copy(
                attachmentId = "attachment-1",
                attachmentFileName = "lesson.pdf",
                attachmentMimeType = "application/pdf",
                attachmentFileSize = 900L
            )
        val otherAccount = message("account-b", "attachment-message", "account-a", "other-attachment-nonce")
            .copy(attachmentId = "attachment-1", attachmentFileName = "lesson.pdf")
        dao.upsertMessages(listOf(outgoing, otherAccount))

        assertEquals(
            1,
            dao.markAttachmentDeleted("account-a", "conversation", "attachment-message", 900L)
        )
        val deleted = dao.observeMessages("account-a", "conversation").first().single()
        val untouched = dao.observeMessages("account-b", "conversation").first().single()
        assertEquals(900L, deleted.deletedAt)
        assertEquals("Message deleted", deleted.body)
        assertEquals(null, deleted.attachmentId)
        assertEquals(null, deleted.attachmentFileName)
        assertEquals(null, deleted.attachmentMimeType)
        assertEquals(null, deleted.attachmentFileSize)
        assertEquals("attachment-1", untouched.attachmentId)
        assertEquals(null, untouched.deletedAt)
    }

    @Test
    fun archivedFilterOnlySelectsTheRequestedAccountFolder() = runBlocking {
        dao.upsertConversations(
            listOf(
                conversation("account-a", "peer-a", "Active"),
                conversation("account-a", "peer-b", "Archived").copy(archivedAt = 300L),
                conversation("account-b", "peer-c", "Other account")
            )
        )
        assertEquals("Active", dao.observeConversations("account-a", 0).first().single().peerName)
        assertEquals("Archived", dao.observeConversations("account-a", 1).first().single().peerName)
        assertFalse(dao.observeConversations("account-b", 1).first().any { it.accountId == "account-a" })
    }

    private fun conversation(
        accountId: String,
        peerId: String,
        peerName: String
    ) = CachedPrivateConversationEntity(
        accountId = accountId,
        // Keep multiple conversations for one account distinct in the composite PK.
        id = "conversation-$peerId",
        peerUserId = peerId,
        peerName = peerName,
        lastMessage = null,
        lastMessageAt = null,
        unreadCount = 0,
        mutedUntil = null,
        archivedAt = null,
        notificationsEnabled = 1,
        blockedByMe = 0,
        blockedByPeer = 0,
        createdAt = 100L,
        updatedAt = 100L
    )

    private fun message(
        accountId: String,
        id: String,
        senderId: String,
        nonce: String,
        status: String = "SENT_TO_SERVER"
    ) = CachedPrivateMessageEntity(
        accountId = accountId,
        id = id,
        conversationId = "conversation",
        senderId = senderId,
        body = id,
        clientNonce = nonce,
        createdAt = 200L,
        editedAt = null,
        deletedAt = null,
        deliveredAt = null,
        readAt = null,
        status = status
    )
}
