package com.magd.tanweer.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface PrivateChatDao {
    @Query(
        "SELECT * FROM cached_private_conversations " +
            "WHERE accountId = :accountId " +
            "AND ((:archived = 0 AND archivedAt IS NULL) OR (:archived = 1 AND archivedAt IS NOT NULL)) " +
            "ORDER BY COALESCE(lastMessageAt, updatedAt) DESC, id DESC"
    )
    fun observeConversations(accountId: String, archived: Int = 0): Flow<List<CachedPrivateConversationEntity>>

    @Query(
        "SELECT * FROM cached_private_messages " +
            "WHERE accountId = :accountId AND conversationId = :conversationId " +
            "ORDER BY createdAt ASC, id ASC"
    )
    fun observeMessages(accountId: String, conversationId: String): Flow<List<CachedPrivateMessageEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertConversation(conversation: CachedPrivateConversationEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertConversations(conversations: List<CachedPrivateConversationEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertMessage(message: CachedPrivateMessageEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertMessages(messages: List<CachedPrivateMessageEntity>)

    @Query(
        "SELECT * FROM cached_private_messages WHERE accountId = :accountId " +
            "AND conversationId = :conversationId AND status IN ('SENDING', 'FAILED') " +
            "ORDER BY createdAt ASC"
    )
    suspend fun getPendingMessages(accountId: String, conversationId: String): List<CachedPrivateMessageEntity>

    @Query("DELETE FROM cached_private_messages WHERE accountId = :accountId AND clientNonce = :clientNonce")
    suspend fun deleteMessageByNonce(accountId: String, clientNonce: String)

    @Query(
        "UPDATE cached_private_messages SET status = :status " +
            "WHERE accountId = :accountId AND clientNonce = :clientNonce"
    )
    suspend fun updateMessageStatus(accountId: String, clientNonce: String, status: String)

    @Query(
        "UPDATE cached_private_messages SET deletedAt = :deletedAt, body = 'Message deleted', " +
            "editedAt = NULL, attachmentId = NULL, attachmentFileName = NULL, " +
            "attachmentMimeType = NULL, attachmentFileSize = NULL " +
            "WHERE accountId = :accountId AND conversationId = :conversationId AND id = :messageId"
    )
    suspend fun markAttachmentDeleted(
        accountId: String,
        conversationId: String,
        messageId: String,
        deletedAt: Long
    ): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertPendingAttachment(attachment: CachedPrivateAttachmentOutboxEntity)

    @Query(
        "SELECT * FROM cached_private_attachment_outbox WHERE accountId = :accountId " +
            "AND conversationId = :conversationId ORDER BY createdAt ASC"
    )
    fun observePendingAttachments(
        accountId: String,
        conversationId: String
    ): Flow<List<CachedPrivateAttachmentOutboxEntity>>

    @Query(
        "SELECT * FROM cached_private_attachment_outbox WHERE accountId = :accountId " +
            "AND conversationId = :conversationId AND status IN ('PENDING', 'FAILED', 'UPLOADING') " +
            "ORDER BY createdAt ASC"
    )
    suspend fun getPendingAttachments(
        accountId: String,
        conversationId: String
    ): List<CachedPrivateAttachmentOutboxEntity>

    @Query("SELECT COUNT(*) FROM cached_private_attachment_outbox WHERE accountId = :accountId")
    suspend fun countPendingAttachments(accountId: String): Int

    @Query(
        "UPDATE cached_private_attachment_outbox SET status = :status " +
            "WHERE accountId = :accountId AND clientNonce = :clientNonce"
    )
    suspend fun updatePendingAttachmentStatus(accountId: String, clientNonce: String, status: String)

    @Query("DELETE FROM cached_private_attachment_outbox WHERE accountId = :accountId AND clientNonce = :clientNonce")
    suspend fun deletePendingAttachment(accountId: String, clientNonce: String)

    @Query(
        "UPDATE cached_private_messages SET deliveredAt = COALESCE(deliveredAt, :at) " +
            "WHERE accountId = :accountId AND conversationId = :conversationId " +
            "AND senderId <> :accountId AND deliveredAt IS NULL"
    )
    suspend fun markIncomingDelivered(accountId: String, conversationId: String, at: Long)

    @Query(
        "UPDATE cached_private_messages SET deliveredAt = COALESCE(deliveredAt, :at), readAt = :at " +
            "WHERE accountId = :accountId AND conversationId = :conversationId " +
            "AND senderId <> :accountId AND readAt IS NULL"
    )
    suspend fun markIncomingRead(accountId: String, conversationId: String, at: Long)

    @Query(
        "UPDATE cached_private_conversations SET unreadCount = 0, updatedAt = :at " +
            "WHERE accountId = :accountId AND id = :conversationId"
    )
    suspend fun clearUnread(accountId: String, conversationId: String, at: Long)

    @Query(
        "UPDATE cached_private_conversations SET mutedUntil = :mutedUntil, archivedAt = :archivedAt, " +
            "notificationsEnabled = :notificationsEnabled, updatedAt = :at " +
            "WHERE accountId = :accountId AND id = :conversationId"
    )
    suspend fun updateSettings(
        accountId: String,
        conversationId: String,
        mutedUntil: Long?,
        archivedAt: Long?,
        notificationsEnabled: Int,
        at: Long
    )
}
