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
    val status: String
)
