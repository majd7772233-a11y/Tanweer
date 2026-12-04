package com.magd.tanweer.data.local

import androidx.room.Entity
import androidx.room.Index

@Entity(
    tableName = "cached_group_attachment_outbox",
    primaryKeys = ["accountId", "clientNonce"],
    indices = [Index(value = ["accountId", "groupId", "createdAt"])]
)
data class CachedGroupAttachmentOutboxEntity(
    val accountId: String,
    val clientNonce: String,
    val groupId: String,
    val fileName: String,
    val mimeType: String,
    val bytes: ByteArray,
    val createdAt: Long,
    val status: String,
    val durationMs: Long? = null
)


@Entity(
    tableName = "cached_group_chat_topics",
    indices = [Index(value = ["groupId", "lastActivityAt"])]
)
data class GroupChatTopicEntity(
    @androidx.room.PrimaryKey val id: String,
    val groupId: String,
    val rootMessageId: String,
    val title: String,
    val createdBy: String,
    val createdAt: Long,
    val lastActivityAt: Long,
    val closedAt: Long? = null,
    val messageCount: Int = 0,
    val rootSenderName: String = "",
    val rootText: String = ""
)
