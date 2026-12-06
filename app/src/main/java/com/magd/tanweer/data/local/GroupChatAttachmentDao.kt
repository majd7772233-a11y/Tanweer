package com.magd.tanweer.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface GroupChatAttachmentDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertPendingAttachment(item: CachedGroupAttachmentOutboxEntity)

    @Query("SELECT * FROM cached_group_attachment_outbox WHERE accountId = :accountId AND groupId = :groupId AND status IN ('PENDING', 'FAILED', 'UPLOADING') ORDER BY createdAt ASC")
    suspend fun getPendingAttachments(accountId: String, groupId: String): List<CachedGroupAttachmentOutboxEntity>

    @Query("SELECT * FROM cached_group_attachment_outbox WHERE accountId = :accountId AND groupId = :groupId ORDER BY createdAt ASC")
    fun observePendingAttachments(accountId: String, groupId: String): Flow<List<CachedGroupAttachmentOutboxEntity>>

    @Query("SELECT COUNT(*) FROM cached_group_attachment_outbox WHERE accountId = :accountId")
    suspend fun countPendingAttachments(accountId: String): Int

    @Query("UPDATE cached_group_attachment_outbox SET status = :status WHERE accountId = :accountId AND clientNonce = :clientNonce")
    suspend fun updatePendingAttachmentStatus(accountId: String, clientNonce: String, status: String)

    @Query("DELETE FROM cached_group_attachment_outbox WHERE accountId = :accountId AND clientNonce = :clientNonce")
    suspend fun deletePendingAttachment(accountId: String, clientNonce: String)
}
