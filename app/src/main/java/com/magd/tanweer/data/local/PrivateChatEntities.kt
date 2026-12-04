package com.magd.tanweer.data.local

import androidx.room.Entity
import androidx.room.Index

@Entity(
    tableName = "cached_private_conversations",
    primaryKeys = ["accountId", "id"],
    indices = [Index(value = ["accountId", "updatedAt"])]
)
data class CachedPrivateConversationEntity(
    val accountId: String,
    val id: String,
    val peerUserId: String,
    val peerName: String,
    val lastMessage: String?,
    val lastMessageAt: Long?,
    val unreadCount: Int,
    val mutedUntil: Long?,
    val archivedAt: Long?,
    val notificationsEnabled: Int,
    val blockedByMe: Int,
    val blockedByPeer: Int,
    val createdAt: Long,
    val updatedAt: Long
)

@Entity(
    tableName = "cached_private_messages",
    primaryKeys = ["accountId", "id"],
    indices = [
        Index(value = ["accountId", "conversationId", "createdAt"]),
        Index(value = ["accountId", "clientNonce"], unique = true)
    ]
)
data class CachedPrivateMessageEntity(
    val accountId: String,
    val id: String,
    val conversationId: String,
    val senderId: String,
    val body: String,
    val clientNonce: String,
    val createdAt: Long,
    val editedAt: Long?,
    val deletedAt: Long?,
    val deliveredAt: Long?,
    val readAt: Long?,
    val status: String,
    val attachmentId: String? = null,
    val attachmentFileName: String? = null,
    val attachmentMimeType: String? = null,
    val attachmentFileSize: Long? = null
)


@Entity(
    tableName = "cached_private_attachment_outbox",
    primaryKeys = ["accountId", "clientNonce"],
    indices = [Index(value = ["accountId", "conversationId", "createdAt"])]
)
data class CachedPrivateAttachmentOutboxEntity(
    val accountId: String,
    val clientNonce: String,
    val conversationId: String,
    val fileName: String,
    val mimeType: String,
    val bytes: ByteArray,
    val createdAt: Long,
    val status: String
)
