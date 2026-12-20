package com.magd.tanweer.data.local

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

/**
 * Offline-first local TanBoard storage. Never wiped by resource cache cleanup!
 */
@Entity(tableName = "tanboard_boards")
data class TanBoardEntity(
    @PrimaryKey val id: String,
    val ownerId: String,
    val groupId: String? = null,
    val subjectId: String? = null,
    val title: String,
    val snapshotJson: String = "{}",
    val pageCount: Int = 1,
    val version: Int = 1,
    val isSynced: Boolean = false,
    val isLocalOnly: Boolean = true,
    val hasConflict: Boolean = false,
    val activeSessionId: String? = null,
    val shareMode: String? = null,
    val updatedAt: Long = System.currentTimeMillis()
)

/**
 * Pending collaborative operations queued while offline for idempotent replay on reconnect.
 */
@Entity(tableName = "tanboard_pending_ops")
data class TanBoardPendingOpEntity(
    @PrimaryKey val clientOpId: String,
    val sessionId: String,
    val boardId: String,
    val opType: String,
    val payloadJson: String,
    val baseVersion: Int,
    val createdAt: Long = System.currentTimeMillis()
)

@Dao
interface TanBoardDao {
    @Query("SELECT * FROM tanboard_boards WHERE ownerId = :ownerId OR ownerId = '' ORDER BY updatedAt DESC")
    fun observeMyBoards(ownerId: String): Flow<List<TanBoardEntity>>

    @Query("SELECT COUNT(*) FROM tanboard_boards")
    suspend fun countBoards(): Int

    @Query("SELECT * FROM tanboard_boards WHERE id = :boardId LIMIT 1")
    suspend fun getBoardById(boardId: String): TanBoardEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertBoard(board: TanBoardEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertBoards(boards: List<TanBoardEntity>)

    @Query("DELETE FROM tanboard_boards WHERE id = :boardId")
    suspend fun deleteBoard(boardId: String)

    @Query("SELECT * FROM tanboard_boards WHERE isSynced = 0 ORDER BY updatedAt ASC")
    suspend fun getUnsyncedBoards(): List<TanBoardEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun enqueuePendingOp(op: TanBoardPendingOpEntity)

    @Query("SELECT * FROM tanboard_pending_ops WHERE sessionId = :sessionId ORDER BY createdAt ASC")
    suspend fun getPendingOps(sessionId: String): List<TanBoardPendingOpEntity>

    @Query("DELETE FROM tanboard_pending_ops WHERE clientOpId IN (:clientOpIds)")
    suspend fun deletePendingOps(clientOpIds: List<String>)
}
