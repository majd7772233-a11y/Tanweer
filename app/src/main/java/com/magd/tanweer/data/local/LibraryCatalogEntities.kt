package com.magd.tanweer.data.local

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

const val LEGACY_UNASSIGNED_USER_ID = "__legacy_unassigned__"

@Entity(
    tableName = "book_catalog_snapshots",
    indices = [Index(value = ["isActive"]), Index(value = ["isPreviousValid"])]
)
data class BookCatalogSnapshotEntity(
    @PrimaryKey val snapshotId: String,
    val schemaVersion: Int,
    val catalogVersion: String,
    val generatedAt: String,
    val contentHash: String,
    val etag: String? = null,
    val lastModified: String? = null,
    val releaseTag: String? = null,
    val totalFamilies: Int = 0,
    val totalEditions: Int = 0,
    val needsReviewCount: Int = 0,
    val isActive: Boolean = false,
    val isPreviousValid: Boolean = false,
    val downloadedAt: Long = System.currentTimeMillis(),
    val validationSummary: String = ""
)

@Entity(
    tableName = "book_families",
    primaryKeys = ["bookFamilyId", "snapshotId"],
    indices = [
        Index(value = ["snapshotId"]),
        Index(value = ["gradeId", "subjectId"]),
        Index(value = ["track"])
    ]
)
data class BookFamilyEntity(
    val bookFamilyId: String,
    val curriculum: String = "YE",
    val gradeId: Int,
    val track: String = "GENERAL",
    val subjectId: String,
    val subjectNameAr: String,
    val subjectNameEn: String = "",
    val subjectIcon: String = "📕",
    val titleAr: String,
    val titleEn: String = "",
    val partNumber: Int? = null,
    val bookType: String = "STUDENT",
    val language: String = "ar",
    val status: String = "ACTIVE",
    val snapshotId: String
)

@Entity(
    tableName = "book_editions",
    primaryKeys = ["editionId", "snapshotId"],
    indices = [
        Index(value = ["bookFamilyId"]),
        Index(value = ["snapshotId"]),
        Index(value = ["gradeId", "subjectId"]),
        Index(value = ["publicationYear"]),
        Index(value = ["sha256"])
    ]
)
data class BookEditionEntity(
    val editionId: String,
    val bookFamilyId: String,
    val legacyBookId: String? = null,
    val editionLabel: String,
    val title: String,
    val originalTitle: String = "",
    val titleEn: String? = null,
    val publicationYear: Int? = null,
    val curriculumYear: String? = null,
    val track: String = "GENERAL",
    val gradeId: Int,
    val subjectId: String,
    val subjectName: String,
    val subjectIcon: String = "📕",
    val partNumber: Int? = null,
    val bookType: String = "STUDENT",
    val originalFileName: String? = null,
    val sourceName: String? = null,
    val downloadUrl: String,
    val sizeBytes: Long = 0L,
    val sha256: String? = null,
    val pageCount: Int = 0,
    val language: String = "ar",
    val coverUrl: String? = null,
    val reviewStatus: String = "CONFIRMED",
    val reviewReason: String? = null,
    val needsReview: Boolean = false,
    val releaseTag: String? = null,
    val isDefault: Boolean = false,
    val previousEditionId: String? = null,
    val supersededByEditionId: String? = null,
    val updatedAt: String? = null,
    val snapshotId: String
)

@Entity(
    tableName = "legacy_book_id_mappings",
    indices = [Index(value = ["confirmedEditionId"]), Index(value = ["mappingStatus"])]
)
data class LegacyBookMappingEntity(
    @PrimaryKey val legacyBookId: String,
    val confirmedEditionId: String? = null,
    val mappingStatus: String, // "CONFIRMED", "AMBIGUOUS"
    val reason: String = "",
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "snapshot_legacy_book_mappings",
    primaryKeys = ["snapshotId", "legacyBookId"],
    indices = [
        Index(value = ["snapshotId"]),
        Index(value = ["confirmedEditionId"]),
        Index(value = ["mappingStatus"])
    ]
)
data class SnapshotLegacyBookMappingEntity(
    val snapshotId: String,
    val legacyBookId: String,
    val confirmedEditionId: String? = null,
    val mappingStatus: String, // "CONFIRMED", "AMBIGUOUS"
    val reason: String = "",
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "user_book_edition_preferences",
    primaryKeys = ["userId", "bookFamilyId"]
)
data class UserBookEditionPreferenceEntity(
    val userId: String,
    val bookFamilyId: String,
    val selectedEditionId: String,
    val updatedAt: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "user_book_flags",
    primaryKeys = ["userId", "editionId"],
    indices = [Index(value = ["userId", "isFavorite"]), Index(value = ["userId", "lastOpenedAt"])]
)
data class UserBookFlagEntity(
    val userId: String,
    val editionId: String,
    val isFavorite: Boolean = false,
    val isPinnedOffline: Boolean = false,
    val lastOpenedAt: Long = 0L,
    val updatedAt: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "downloaded_edition_files",
    indices = [Index(value = ["sha256"]), Index(value = ["verificationStatus"])]
)
data class DownloadedEditionFileEntity(
    @PrimaryKey val editionId: String,
    val localPath: String,
    val sha256: String? = null,
    val sizeBytes: Long = 0L,
    val pageCount: Int = 0,
    val isPinnedOffline: Boolean = false,
    val lastAccessedAt: Long = System.currentTimeMillis(),
    val verificationStatus: String = "VERIFIED", // "VERIFIED", "CORRUPT", "MISSING"
    val verifiedAt: Long = System.currentTimeMillis(),
    val failureReason: String? = null
)

@Dao
interface LibraryCatalogDao {
    @Query("SELECT * FROM book_catalog_snapshots WHERE isActive = 1 LIMIT 1")
    suspend fun getActiveSnapshot(): BookCatalogSnapshotEntity?

    @Query("SELECT * FROM book_catalog_snapshots WHERE isPreviousValid = 1 LIMIT 1")
    suspend fun getPreviousValidSnapshot(): BookCatalogSnapshotEntity?

    @Query("SELECT * FROM book_families WHERE snapshotId = (SELECT snapshotId FROM book_catalog_snapshots WHERE isActive = 1 LIMIT 1)")
    fun observeActiveFamilies(): Flow<List<BookFamilyEntity>>

    @Query("SELECT * FROM book_editions WHERE snapshotId = (SELECT snapshotId FROM book_catalog_snapshots WHERE isActive = 1 LIMIT 1)")
    fun observeActiveEditions(): Flow<List<BookEditionEntity>>

    @Query("SELECT * FROM book_editions WHERE snapshotId = (SELECT snapshotId FROM book_catalog_snapshots WHERE isActive = 1 LIMIT 1)")
    suspend fun getActiveEditionsSync(): List<BookEditionEntity>

    @Query("SELECT * FROM book_editions WHERE bookFamilyId = :familyId AND snapshotId = (SELECT snapshotId FROM book_catalog_snapshots WHERE isActive = 1 LIMIT 1) ORDER BY isDefault DESC, publicationYear DESC, editionId ASC")
    fun observeEditionsForFamily(familyId: String): Flow<List<BookEditionEntity>>

    @Query("SELECT * FROM book_families WHERE snapshotId = :snapshotId")
    suspend fun getFamiliesForSnapshot(snapshotId: String): List<BookFamilyEntity>

    @Query("SELECT * FROM book_editions WHERE snapshotId = :snapshotId")
    suspend fun getEditionsForSnapshot(snapshotId: String): List<BookEditionEntity>

    @Query("SELECT * FROM book_editions WHERE bookFamilyId = :familyId AND snapshotId = :snapshotId ORDER BY isDefault DESC, publicationYear DESC, editionId ASC")
    suspend fun getEditionsForFamilyInSnapshot(familyId: String, snapshotId: String): List<BookEditionEntity>

    @Query("SELECT * FROM book_editions WHERE editionId = :editionId AND snapshotId = :snapshotId LIMIT 1")
    suspend fun getEditionInSnapshot(editionId: String, snapshotId: String): BookEditionEntity?

    @Query(
        """
        SELECT e.* FROM book_editions e
        INNER JOIN book_families f
          ON f.bookFamilyId = e.bookFamilyId AND f.snapshotId = e.snapshotId
        WHERE e.editionId = :editionId
          AND e.bookFamilyId = :familyId
          AND e.snapshotId = (SELECT snapshotId FROM book_catalog_snapshots WHERE isActive = 1 LIMIT 1)
        LIMIT 1
        """
    )
    suspend fun getActiveEditionForFamily(familyId: String, editionId: String): BookEditionEntity?

    @Query(
        """
        SELECT * FROM book_editions
        WHERE editionId = :editionId
        ORDER BY CASE WHEN snapshotId = (SELECT snapshotId FROM book_catalog_snapshots WHERE isActive = 1 LIMIT 1) THEN 0 ELSE 1 END,
                 updatedAt DESC
        LIMIT 1
        """
    )
    suspend fun getEditionById(editionId: String): BookEditionEntity?

    @Query("SELECT DISTINCT gradeId FROM book_families WHERE snapshotId = (SELECT snapshotId FROM book_catalog_snapshots WHERE isActive = 1 LIMIT 1) ORDER BY gradeId ASC")
    fun observeAvailableGradeIds(): Flow<List<Int>>

    @Query("SELECT * FROM legacy_book_id_mappings")
    suspend fun getAllLegacyMappings(): List<LegacyBookMappingEntity>

    @Query("SELECT * FROM legacy_book_id_mappings WHERE mappingStatus = 'AMBIGUOUS'")
    suspend fun getAmbiguousLegacyMappings(): List<LegacyBookMappingEntity>

    @Query("SELECT * FROM user_book_edition_preferences")
    suspend fun getAllUserEditionPreferences(): List<UserBookEditionPreferenceEntity>

    @Query("SELECT * FROM user_book_edition_preferences WHERE userId = :userId")
    fun observeUserEditionPreferences(userId: String): Flow<List<UserBookEditionPreferenceEntity>>

    @Query("SELECT * FROM user_book_edition_preferences WHERE userId = :userId AND bookFamilyId = :familyId LIMIT 1")
    suspend fun getUserEditionPreference(userId: String, familyId: String): UserBookEditionPreferenceEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveUserEditionPreference(pref: UserBookEditionPreferenceEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveUserEditionPreferences(prefs: List<UserBookEditionPreferenceEntity>)

    @Query("DELETE FROM user_book_edition_preferences WHERE userId = :userId AND bookFamilyId = :familyId")
    suspend fun deleteUserEditionPreference(userId: String, familyId: String)

    @Query("SELECT * FROM user_book_flags WHERE userId = :userId")
    fun observeUserBookFlags(userId: String): Flow<List<UserBookFlagEntity>>

    @Query("SELECT * FROM user_book_flags WHERE userId = :userId AND editionId = :editionId LIMIT 1")
    suspend fun getUserBookFlag(userId: String, editionId: String): UserBookFlagEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveUserBookFlag(flag: UserBookFlagEntity)

    @Query("SELECT * FROM downloaded_edition_files")
    fun observeDownloadedEditionFiles(): Flow<List<DownloadedEditionFileEntity>>

    @Query("SELECT * FROM downloaded_edition_files WHERE editionId = :editionId LIMIT 1")
    suspend fun getDownloadedEditionFile(editionId: String): DownloadedEditionFileEntity?

    @Query("SELECT * FROM downloaded_edition_files WHERE sha256 = :sha256 AND verificationStatus = 'VERIFIED' LIMIT 1")
    suspend fun findVerifiedFileBySha256(sha256: String): DownloadedEditionFileEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertDownloadedEditionFile(file: DownloadedEditionFileEntity)

    @Query("DELETE FROM downloaded_edition_files WHERE editionId = :editionId")
    suspend fun deleteDownloadedEditionFile(editionId: String)

    @Query("UPDATE downloaded_edition_files SET isPinnedOffline = :pinned WHERE editionId = :editionId")
    suspend fun setEditionPinnedOffline(editionId: String, pinned: Boolean)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSnapshot(snapshot: BookCatalogSnapshotEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertFamilies(families: List<BookFamilyEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertEditions(editions: List<BookEditionEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertLegacyMappings(mappings: List<LegacyBookMappingEntity>)

    @Query("DELETE FROM legacy_book_id_mappings")
    suspend fun clearLegacyMappingsInternal()

    @Query("SELECT * FROM snapshot_legacy_book_mappings WHERE snapshotId = :snapshotId")
    suspend fun getSnapshotLegacyMappings(snapshotId: String): List<SnapshotLegacyBookMappingEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSnapshotLegacyMappings(mappings: List<SnapshotLegacyBookMappingEntity>)

    @Query("DELETE FROM snapshot_legacy_book_mappings WHERE snapshotId = :snapshotId")
    suspend fun deleteSnapshotLegacyMappings(snapshotId: String)

    @Query("DELETE FROM snapshot_legacy_book_mappings WHERE snapshotId NOT IN (:keepIds)")
    suspend fun pruneSnapshotLegacyMappingsNotIn(keepIds: List<String>)

    @Query("UPDATE book_catalog_snapshots SET isPreviousValid = 0 WHERE snapshotId NOT IN (:keepIds)")
    suspend fun clearOldPreviousFlags(keepIds: List<String>)

    @Query("UPDATE book_catalog_snapshots SET isActive = 0, isPreviousValid = CASE WHEN snapshotId = :prevId THEN 1 ELSE 0 END WHERE snapshotId != :newId")
    suspend fun demoteActiveSnapshot(newId: String, prevId: String)

    @Query("DELETE FROM book_catalog_snapshots WHERE snapshotId NOT IN (:keepIds)")
    suspend fun pruneSnapshotsNotIn(keepIds: List<String>)

    @Query("DELETE FROM book_families WHERE snapshotId NOT IN (:keepIds)")
    suspend fun pruneFamiliesNotIn(keepIds: List<String>)

    @Query("DELETE FROM book_editions WHERE snapshotId NOT IN (:keepIds)")
    suspend fun pruneEditionsNotIn(keepIds: List<String>)

    @Query("DELETE FROM cached_books")
    suspend fun clearLegacyBooksCacheInternal()

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertLegacyBooksCacheInternal(books: List<BookEntity>)

    suspend fun migrateUserEditionPreferencesToEditions(targetEditions: List<BookEditionEntity>) {
        val existingPrefs = getAllUserEditionPreferences()
        if (existingPrefs.isEmpty()) return

        val targetFamilyByEditionId = targetEditions.associate { it.editionId to it.bookFamilyId }
        val candidatesByTarget = LinkedHashMap<Pair<String, String>, MutableList<Pair<UserBookEditionPreferenceEntity, String>>>()
        val obsoleteKeys = LinkedHashSet<Pair<String, String>>()

        for (pref in existingPrefs) {
            val mappedFamilyId = targetFamilyByEditionId[pref.selectedEditionId]
            val targetFamilyId = mappedFamilyId ?: pref.bookFamilyId
            val targetKey = pref.userId to targetFamilyId
            val migrated = if (targetFamilyId != pref.bookFamilyId) {
                obsoleteKeys.add(pref.userId to pref.bookFamilyId)
                pref.copy(bookFamilyId = targetFamilyId)
            } else {
                pref
            }
            candidatesByTarget.getOrPut(targetKey) { mutableListOf() }.add(migrated to pref.bookFamilyId)
        }

        val winnersToSave = mutableListOf<UserBookEditionPreferenceEntity>()
        for ((_, candidates) in candidatesByTarget) {
            val winner = candidates.maxWith(
                compareBy<Pair<UserBookEditionPreferenceEntity, String>> { it.first.updatedAt }
                    .thenBy { it.first.selectedEditionId }
                    .thenBy { it.second }
            ).first
            winnersToSave.add(winner)
        }

        if (winnersToSave.isNotEmpty()) {
            saveUserEditionPreferences(winnersToSave)
        }
        for ((userId, oldFamilyId) in obsoleteKeys) {
            if ((userId to oldFamilyId) !in candidatesByTarget.keys) {
                deleteUserEditionPreference(userId, oldFamilyId)
            }
        }
    }

    /**
     * Atomically swaps the active catalog snapshot while retaining the immediately
     * preceding valid snapshot (families, editions, and legacy mappings) for rollback.
     * Because `book_families` and `book_editions` use composite primary keys `(id, snapshotId)`,
     * inserting a new snapshot never overwrites rows belonging to the previous snapshot.
     */
    @Transaction
    suspend fun swapCatalogSnapshotAtomically(
        snapshot: BookCatalogSnapshotEntity,
        families: List<BookFamilyEntity>,
        editions: List<BookEditionEntity>,
        legacyMappings: List<LegacyBookMappingEntity>,
        projectedLegacyBooks: List<BookEntity>
    ) {
        require(families.isNotEmpty() && editions.isNotEmpty()) {
            "Refusing to activate an empty catalog snapshot"
        }
        val currentActive = getActiveSnapshot()
        val prevId = currentActive?.snapshotId?.takeIf { it != snapshot.snapshotId }.orEmpty()

        // 0. Preserve existing legacy mappings under prevId if not already snapshotted.
        if (prevId.isNotBlank() && getSnapshotLegacyMappings(prevId).isEmpty()) {
            val existingMappings = getAllLegacyMappings()
            if (existingMappings.isNotEmpty()) {
                insertSnapshotLegacyMappings(
                    existingMappings.map {
                        SnapshotLegacyBookMappingEntity(
                            snapshotId = prevId,
                            legacyBookId = it.legacyBookId,
                            confirmedEditionId = it.confirmedEditionId,
                            mappingStatus = it.mappingStatus,
                            reason = it.reason,
                            createdAt = it.createdAt
                        )
                    }
                )
            }
        }

        // 1. Insert staging snapshot, families, editions, and per-snapshot legacy mappings.
        insertSnapshot(snapshot.copy(isActive = true, isPreviousValid = false))
        insertFamilies(families.map { it.copy(snapshotId = snapshot.snapshotId) })
        insertEditions(editions.map { it.copy(snapshotId = snapshot.snapshotId) })

        deleteSnapshotLegacyMappings(snapshot.snapshotId)
        if (legacyMappings.isNotEmpty()) {
            insertSnapshotLegacyMappings(
                legacyMappings.map {
                    SnapshotLegacyBookMappingEntity(
                        snapshotId = snapshot.snapshotId,
                        legacyBookId = it.legacyBookId,
                        confirmedEditionId = it.confirmedEditionId,
                        mappingStatus = it.mappingStatus,
                        reason = it.reason,
                        createdAt = it.createdAt
                    )
                }
            )
        }
        clearLegacyMappingsInternal()
        if (legacyMappings.isNotEmpty()) {
            insertLegacyMappings(legacyMappings)
        }

        // 2. Demote previous active snapshot to fallback pointer.
        demoteActiveSnapshot(newId = snapshot.snapshotId, prevId = prevId)

        // 3. Keep only active + immediately previous snapshot.
        val keepIds = listOfNotNull(snapshot.snapshotId, prevId.takeIf { it.isNotBlank() })
        clearOldPreviousFlags(keepIds)
        pruneFamiliesNotIn(keepIds)
        pruneEditionsNotIn(keepIds)
        pruneSnapshotLegacyMappingsNotIn(keepIds)
        pruneSnapshotsNotIn(keepIds)

        // 4. Migrate existing user edition preferences to the new bookFamilyId via stable selectedEditionId.
        migrateUserEditionPreferencesToEditions(editions)

        // 5. Refresh the compatibility `cached_books` table inside the same atomic transaction.
        if (projectedLegacyBooks.isNotEmpty()) {
            clearLegacyBooksCacheInternal()
            insertLegacyBooksCacheInternal(projectedLegacyBooks)
        }
    }

    /**
     * Atomically rolls back to the immediately previous valid snapshot, rebuilding
     * `cached_books`, `legacy_book_id_mappings`, and migrating `user_book_edition_preferences`
     * to match the restored snapshot's families and editions. Refuses rollback if the previous
     * snapshot's families or editions are missing/empty.
     */
    @Transaction
    suspend fun rollbackToPreviousSnapshot(): Boolean {
        val prev = getPreviousValidSnapshot() ?: return false
        val current = getActiveSnapshot()
        val prevFamilies = getFamiliesForSnapshot(prev.snapshotId)
        val prevEditions = getEditionsForSnapshot(prev.snapshotId)
        if (prevFamilies.isEmpty() || prevEditions.isEmpty()) {
            return false
        }

        // 1. Rebuild compatibility `cached_books` from the previous snapshot's default editions.
        val defaultEditions = prevEditions.filter { it.isDefault }
            .ifEmpty { prevEditions.groupBy { it.bookFamilyId }.values.map { it.first() } }
        val restoredBooks = defaultEditions.map {
            com.magd.tanweer.util.BookCatalogResolver.projectEditionToBookEntity(it)
        }
        clearLegacyBooksCacheInternal()
        insertLegacyBooksCacheInternal(restoredBooks)

        // 2. Restore compatibility `legacy_book_id_mappings` from the previous snapshot history.
        val prevMappings = getSnapshotLegacyMappings(prev.snapshotId)
        clearLegacyMappingsInternal()
        if (prevMappings.isNotEmpty()) {
            insertLegacyMappings(
                prevMappings.map {
                    LegacyBookMappingEntity(
                        legacyBookId = it.legacyBookId,
                        confirmedEditionId = it.confirmedEditionId,
                        mappingStatus = it.mappingStatus,
                        reason = it.reason,
                        createdAt = it.createdAt
                    )
                }
            )
        }

        // 3. Migrate user edition preferences back to the previous snapshot's family IDs.
        migrateUserEditionPreferencesToEditions(prevEditions)

        // 4. Flip snapshot flags only after all compatibility data has been restored.
        insertSnapshot(prev.copy(isActive = true, isPreviousValid = false))
        if (current != null && current.snapshotId != prev.snapshotId) {
            insertSnapshot(current.copy(isActive = false, isPreviousValid = false))
        }
        return true
    }
}
