package com.magd.tanweer.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

@Dao
interface GroupChatTopicDao {
    @Query("SELECT * FROM cached_group_chat_topics WHERE groupId = :groupId ORDER BY lastActivityAt DESC, id DESC")
    fun observeTopics(groupId: String): Flow<List<GroupChatTopicEntity>>

    @Query("SELECT * FROM cached_group_chat_topics WHERE id = :topicId AND groupId = :groupId LIMIT 1")
    suspend fun getTopic(groupId: String, topicId: String): GroupChatTopicEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertTopics(topics: List<GroupChatTopicEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertTopic(topic: GroupChatTopicEntity)

    @Query("UPDATE cached_group_chat_topics SET lastActivityAt = MAX(lastActivityAt, :activityAt), messageCount = messageCount + 1 WHERE groupId = :groupId AND id = :topicId")
    suspend fun recordTopicMessage(groupId: String, topicId: String, activityAt: Long)

    @Query("UPDATE cached_group_chat_topics SET closedAt = :closedAt WHERE groupId = :groupId AND id = :topicId")
    suspend fun markTopicClosed(groupId: String, topicId: String, closedAt: Long)

    @Query("DELETE FROM cached_group_chat_topics WHERE groupId = :groupId")
    suspend fun clearTopics(groupId: String)

    @Transaction
    suspend fun replaceTopics(groupId: String, topics: List<GroupChatTopicEntity>) {
        clearTopics(groupId)
        upsertTopics(topics.filter { it.groupId == groupId && it.id.isNotBlank() }.distinctBy { it.id })
    }
}
