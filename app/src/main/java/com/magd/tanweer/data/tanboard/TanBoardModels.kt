package com.magd.tanweer.data.tanboard

import com.squareup.moshi.JsonClass

/**
 * Categorized downloadable resource packs derived from the official TanBoard manifest.
 */
enum class TanBoardPackId(val id: String, val isRequired: Boolean = false) {
    CORE("core", isRequired = true),
    BACKGROUNDS("backgrounds"),
    STICKERS("stickers"),
    GAMES("games"),
    ROOMS("rooms"),
    TUTORIAL_MEDIA("tutorial-media"),
    TEMPLATES("templates"),
    OTHER("other");

    companion object {
        fun fromId(raw: String): TanBoardPackId =
            entries.firstOrNull { it.id.equals(raw, ignoreCase = true) } ?: OTHER

        fun classify(relativePath: String, explicitlyRequired: Boolean): TanBoardPackId {
            if (explicitlyRequired) return CORE
            val lower = relativePath.lowercase()
            return when {
                lower.startsWith("assets/quran") -> CORE
                lower.startsWith("assets/stickers/") || lower.startsWith("stickers/") -> STICKERS
                lower.startsWith("assets/backgrounds/") || lower.startsWith("assets/bg/") || lower.startsWith("backgrounds/") -> BACKGROUNDS
                lower.startsWith("assets/tutorial") || lower.startsWith("tutorial") || lower.endsWith(".mp4") || lower.endsWith(".webm") -> TUTORIAL_MEDIA
                lower.startsWith("assets/templates/") || lower.startsWith("templates/") -> TEMPLATES
                lower.startsWith("games/") -> GAMES
                lower.startsWith("room/") || lower.startsWith("rooms/") -> ROOMS
                lower.endsWith(".png") || lower.endsWith(".jpg") || lower.endsWith(".jpeg") || lower.endsWith(".webp") || lower.endsWith(".gif") -> BACKGROUNDS
                else -> OTHER
            }
        }
    }
}

data class TanBoardManifestFile(
    val path: String,
    val sizeBytes: Long,
    val sha256: String,
    val contentType: String?,
    val required: Boolean,
    val packId: TanBoardPackId
)

data class TanBoardManifest(
    val schemaVersion: Int,
    val packId: String,
    val version: String,
    val minCoreVersion: String,
    val integrityAlgorithm: String,
    val totalSizeBytes: Long,
    val fileCount: Int,
    val files: List<TanBoardManifestFile>,
    val rawJson: String
)

data class TanBoardPackInfo(
    val packId: TanBoardPackId,
    val totalSizeBytes: Long,
    val fileCount: Int,
    val installedSizeBytes: Long,
    val installedFileCount: Int,
    val isInstalled: Boolean,
    val isRequired: Boolean
)

enum class TanBoardDownloadStatus {
    IDLE,
    QUEUED,
    CHECKING,
    WAITING_FOR_WIFI,
    CELLULAR_CONSENT_REQUIRED,
    DOWNLOADING,
    RETRYING,
    VERIFYING,
    PAUSED,
    COMPLETED,
    CANCELLED,
    FAILED
}

enum class TanBoardSyncStatus {
    IDLE,
    LOCAL_SAVED,
    CLOUD_SYNCED,
    CLOUD_PENDING,
    CONFLICT
}

enum class TanBoardShareStage {
    IDLE,
    GENERATING_ROOM,
    ROOM_CAPTURED,
    REGISTERING,
    REGISTERED,
    LOADING_EXTERNAL,
    EXTERNAL_LOADED,
    ERROR
}

data class TanBoardDownloadProgress(
    val status: TanBoardDownloadStatus = TanBoardDownloadStatus.IDLE,
    val activePackId: String? = null,
    val targetVersion: String? = null,
    val totalBytes: Long = 0L,
    val downloadedBytes: Long = 0L,
    val completedFiles: Int = 0,
    val totalFiles: Int = 0,
    val currentFile: String? = null,
    val errorMessage: String? = null,
    val retryCount: Int = 0
) {
    val progressFraction: Float
        get() = if (totalBytes <= 0L) 0f else (downloadedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
}

data class TanBoardStorageUsage(
    val activeVersion: String?,
    val previousVersion: String?,
    val activeBytes: Long,
    val previousBytes: Long,
    val tempCacheBytes: Long,
    val userBoardsCount: Int
) {
    val totalResourceBytes: Long get() = activeBytes + previousBytes + tempCacheBytes
}

data class TanBoardResourcePrefs(
    val wifiOnly: Boolean = true,
    val cellularConsentGranted: Boolean = false
)

enum class TanBoardShareMode(val apiValue: String) {
    VIEW_ONLY("VIEW_ONLY"),
    INTERACTIVE("INTERACTIVE"),
    COLLABORATIVE("COLLABORATIVE");

    companion object {
        /**
         * Parses a legacy internal share mode, returning null when unknown or absent
         * (never defaults external Spahboard rooms to VIEW_ONLY).
         */
        fun fromApi(raw: String?): TanBoardShareMode? =
            if (raw.isNullOrBlank()) null
            else entries.firstOrNull { it.apiValue.equals(raw, ignoreCase = true) }
    }
}

/**
 * Local durable record of an external Spahboard room captured on-device whose
 * Tanweer gateway registration has not yet succeeded (or was interrupted).
 */
data class TanBoardPendingRegistration(
    val ownerId: String,
    val boardId: String,
    val roomCode: String,
    val shareUrl: String,
    val createdAt: Long,
    val lastError: String? = null
)

// ---------- API DTOs ----------

@JsonClass(generateAdapter = true)
data class TanBoardDto(
    val id: String,
    val ownerId: String,
    val groupId: String? = null,
    val subjectId: String? = null,
    val title: String,
    val snapshotJson: String? = null,
    val pageCount: Int = 1,
    val version: Int = 1,
    val isArchived: Boolean = false,
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L
)

@JsonClass(generateAdapter = true)
data class TanBoardShareSessionDto(
    val id: String,
    val boardId: String,
    val groupId: String,
    val subjectId: String,
    val hostUserId: String,
    val teacherName: String = "",
    val groupName: String = "",
    val mode: String? = null,
    val status: String,
    val joinCode: String,
    val externalProvider: String = "spahboard-meeting",
    val externalRoomCode: String? = null,
    val externalShareUrl: String? = null,
    val lastSeq: Int = 0,
    val expiresAt: Long? = null,
    val createdAt: Long = 0L,
    val closedAt: Long? = null,
    val updatedAt: Long = 0L,
    val boardTitle: String? = null,
    val boardPageCount: Int? = null,
    val boardVersion: Int? = null
)

@JsonClass(generateAdapter = true)
data class TanBoardSharedEntryDto(
    val board: TanBoardDto,
    val sessionId: String,
    val mode: String? = null,
    val status: String = "ACTIVE",
    val joinCode: String,
    val hostUserId: String,
    val teacherName: String = "",
    val groupName: String = "",
    val externalProvider: String = "spahboard-meeting",
    val joinWithoutCode: Boolean = true
)

@JsonClass(generateAdapter = true)
data class TanBoardActiveRoomDto(
    val sessionId: String,
    val boardId: String,
    val boardTitle: String,
    val groupId: String,
    val groupName: String = "",
    val subjectId: String,
    val hostUserId: String,
    val teacherName: String = "",
    val mode: String? = null,
    val status: String,
    val externalProvider: String = "spahboard-meeting",
    val hasExternalRoom: Boolean = false,
    val joinWithoutCode: Boolean = true,
    val expiresAt: Long? = null,
    val updatedAt: Long = 0L
)

@JsonClass(generateAdapter = true)
data class TanBoardActiveRoomsResponse(
    val rooms: List<TanBoardActiveRoomDto> = emptyList()
)

@JsonClass(generateAdapter = true)
data class TanBoardListResponse(
    val boards: List<TanBoardDto> = emptyList(),
    val sharedSessions: List<TanBoardSharedEntryDto> = emptyList()
)

@JsonClass(generateAdapter = true)
data class TanBoardDetailResponse(
    val board: TanBoardDto? = null,
    val activeSession: TanBoardShareSessionDto? = null
)

@JsonClass(generateAdapter = true)
data class TanBoardCreateRequest(
    val title: String,
    val groupId: String? = null,
    val subjectId: String? = null,
    val snapshotJson: String = "{}",
    val pageCount: Int = 1
)

@JsonClass(generateAdapter = true)
data class TanBoardUpdateRequest(
    val title: String? = null,
    val snapshotJson: String? = null,
    val pageCount: Int? = null,
    val expectedVersion: Int? = null
)

@JsonClass(generateAdapter = true)
data class TanBoardCreateShareRequest(
    val groupId: String,
    val subjectId: String,
    val mode: String? = null,
    val externalRoomCode: String? = null,
    val externalShareUrl: String? = null
)

@JsonClass(generateAdapter = true)
data class TanBoardRegisterGatewayRequest(
    val boardId: String,
    val groupId: String,
    val subjectId: String,
    val externalRoomCode: String,
    val externalShareUrl: String? = null
)

@JsonClass(generateAdapter = true)
data class TanBoardShareModeRequest(
    val mode: String
)

@JsonClass(generateAdapter = true)
data class TanBoardShareResponse(
    val session: TanBoardShareSessionDto? = null,
    val permission: String? = null,
    val externalManagedModes: Boolean? = null,
    val board: TanBoardDto? = null,
    val boardPreserved: Boolean? = null,
    val deduplicated: Boolean? = null
)

@JsonClass(generateAdapter = true)
data class TanBoardGroupSessionsResponse(
    val sessions: List<TanBoardShareSessionDto> = emptyList()
)

@JsonClass(generateAdapter = true)
data class TanBoardParticipantDto(
    val userId: String,
    val fullName: String,
    val role: String,
    val permission: String,
    val joinedAt: Long = 0L,
    val lastSeenAt: Long = 0L
)

@JsonClass(generateAdapter = true)
data class TanBoardSessionDetailResponse(
    val session: TanBoardShareSessionDto? = null,
    val board: TanBoardDto? = null,
    val participants: List<TanBoardParticipantDto> = emptyList(),
    val registrationCount: Int? = null
)

@JsonClass(generateAdapter = true)
data class TanBoardOpPayloadDto(
    val clientOpId: String,
    val opType: String,
    val payloadJson: String,
    val baseVersion: Int = 1
)

@JsonClass(generateAdapter = true)
data class TanBoardPostOpsRequest(
    val ops: List<TanBoardOpPayloadDto>
)

@JsonClass(generateAdapter = true)
data class TanBoardAcceptedOpDto(
    val clientOpId: String,
    val seq: Int,
    val deduplicated: Boolean = false
)

@JsonClass(generateAdapter = true)
data class TanBoardPostOpsResponse(
    val accepted: List<TanBoardAcceptedOpDto> = emptyList(),
    val boardVersion: Int = 1
)

@JsonClass(generateAdapter = true)
data class TanBoardOpDto(
    val id: String,
    val seq: Int,
    val clientOpId: String,
    val authorId: String,
    val opType: String,
    val payloadJson: String,
    val baseVersion: Int = 1,
    val createdAt: Long = 0L
)

@JsonClass(generateAdapter = true)
data class TanBoardOpsResponse(
    val sessionId: String,
    val status: String,
    val mode: String? = null,
    val lastSeq: Int = 0,
    val ops: List<TanBoardOpDto> = emptyList()
)
