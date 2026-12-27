package com.magd.tanweer.util

import com.magd.tanweer.R
import com.magd.tanweer.data.local.BookEditionEntity
import com.magd.tanweer.data.local.BookEntity
import com.magd.tanweer.data.local.BookFamilyEntity
import com.magd.tanweer.data.local.DownloadedEditionFileEntity
import com.magd.tanweer.data.local.UserBookFlagEntity
import com.magd.tanweer.data.model.BookItem
import com.magd.tanweer.data.model.CatalogBookItem
import com.magd.tanweer.data.model.BooksCatalogResponse
import com.magd.tanweer.data.model.GitHubRelease
import com.magd.tanweer.data.model.GitHubReleaseAsset
import com.magd.tanweer.data.model.SchoolHierarchy

data class CanonicalBook(
    val canonicalId: String,
    val gradeId: Int,
    val subjectId: String,
    val title: String,
    val edition: String?,
    val fileSizeMb: Double,
    val fileUrl: String,
    val releaseTag: String? = null,
    val assetName: String? = null,
    val sha256: String? = null,
    val localFileName: String = "${canonicalId}.pdf",
    val catalogRecord: CatalogBookItem? = null,
    val releaseAsset: GitHubReleaseAsset? = null
) {
    fun toEntity(): BookEntity = BookEntity(
        id = canonicalId,
        gradeId = gradeId,
        subjectId = subjectId,
        title = title,
        edition = edition ?: AppLocaleManager.str(R.string.book_edition_official_curriculum, "إصدار رسمي - المناهج المعتمدة"),
        fileSizeMb = fileSizeMb,
        fileUrl = fileUrl,
        thumbnailUrl = null,
        subjectName = BookCatalogResolver.mapSubjectMeta(subjectId).second,
        subjectIcon = BookCatalogResolver.mapSubjectMeta(subjectId).third
    )
}

data class ResolvedBookCatalog(
    val books: List<BookEntity>,
    val canonicalBooks: List<CanonicalBook> = emptyList(),
    val releaseTag: String?,
    val catalogVersion: String?,
    val totalCount: Int
)

enum class EditionDownloadState {
    NONE_DOWNLOADED,
    SELECTED_DOWNLOADED,
    ALTERNATE_DOWNLOADED_ONLY,
    BOTH_DOWNLOADED,
    SELECTED_MISSING_WITH_ALTERNATE_LOCAL
}

object BookCatalogResolver {

    fun resolveEditionDownloadState(
        selectedDownloaded: Boolean,
        alternateDownloaded: Boolean,
        selectedFileMissing: Boolean = false
    ): EditionDownloadState = when {
        selectedDownloaded && alternateDownloaded -> EditionDownloadState.BOTH_DOWNLOADED
        selectedDownloaded -> EditionDownloadState.SELECTED_DOWNLOADED
        selectedFileMissing && alternateDownloaded -> EditionDownloadState.SELECTED_MISSING_WITH_ALTERNATE_LOCAL
        alternateDownloaded -> EditionDownloadState.ALTERNATE_DOWNLOADED_ONLY
        else -> EditionDownloadState.NONE_DOWNLOADED
    }

    /**
     * Generates a deterministic, canonical ID for any school book.
     * Format: book_<grade>_<normalizedSubject>[_<part>]
     */
    fun getCanonicalBookId(gradeId: Int, subjectId: String, partNumber: Int?): String {
        val normalizedSubj = normalizeSubjectKey(subjectId)
        val partSuffix = if (partNumber != null && partNumber > 0) "_$partNumber" else ""
        return "book_${gradeId}_${normalizedSubj}${partSuffix}"
    }

    fun normalizeSubjectKey(raw: String): String =
        SubjectNormalizer.normalizeKey(raw)

    fun mapSubjectMeta(subjectKey: String): Triple<String, String, String> =
        SubjectNormalizer.subjectMeta(subjectKey)

    fun projectEditionToBookEntity(edition: BookEditionEntity): BookEntity {
        val sizeMb = if (edition.sizeBytes > 0L) {
            Math.round((edition.sizeBytes.toDouble() / (1024.0 * 1024.0)) * 10.0) / 10.0
        } else 0.0
        return BookEntity(
            id = edition.editionId,
            gradeId = edition.gradeId,
            subjectId = edition.subjectId,
            title = edition.title,
            edition = edition.editionLabel,
            fileSizeMb = sizeMb,
            fileUrl = edition.downloadUrl,
            thumbnailUrl = edition.coverUrl,
            subjectName = edition.subjectName,
            subjectIcon = edition.subjectIcon
        )
    }

    fun projectEditionToBookItem(
        edition: BookEditionEntity,
        family: BookFamilyEntity? = null,
        availableEditionsCount: Int = 1,
        hasNewerEdition: Boolean = false,
        readingProgressPercent: Int = 0,
        userFlag: UserBookFlagEntity? = null,
        downloadedFile: DownloadedEditionFileEntity? = null,
        alternateDownloadedEditionId: String? = null,
        alternateDownloadedEditionLabel: String? = null,
        availableEditionYears: List<Int> = listOfNotNull(edition.publicationYear),
        curriculumName: String = "المنهج اليمني",
        ageRangeYears: String? = null,
        sourceNote: String? = null,
        partDetectionNote: String? = null,
        volumeKind: String? = null,
        containsParts: List<Int> = emptyList(),
        anomalyTreatment: String? = null,
        isSelectedFilePresent: Boolean? = null,
        anyFamilyEditionDownloaded: Boolean = false
    ): BookItem {
        val sizeMb = if (edition.sizeBytes > 0L) {
            Math.round((edition.sizeBytes.toDouble() / (1024.0 * 1024.0)) * 10.0) / 10.0
        } else 0.0
        val resolvedVolumeKind = volumeKind ?: when (edition.bookType.uppercase()) {
            "COMBINED_FULL_COPY" -> "combined_full_copy"
            "UNSEGMENTED_COMPLETE" -> "unsegmented_complete"
            else -> null
        }
        val resolvedCurriculumId = family?.curriculum?.takeIf { it.isNotBlank() && it != "YE" }
            ?: "yemen-national-curriculum"
        val isDownloaded = isSelectedFilePresent ?: (downloadedFile?.verificationStatus == "VERIFIED")
        return BookItem(
            id = edition.editionId,
            gradeId = edition.gradeId,
            subjectId = edition.subjectId,
            title = edition.title,
            edition = edition.editionLabel,
            fileSizeMb = sizeMb,
            fileUrl = edition.downloadUrl,
            thumbnailUrl = edition.coverUrl,
            subjectName = edition.subjectName.ifBlank { family?.subjectNameAr.orEmpty() },
            subjectIcon = edition.subjectIcon.ifBlank { family?.subjectIcon ?: "📕" },
            bookFamilyId = edition.bookFamilyId,
            editionId = edition.editionId,
            editionLabel = edition.editionLabel,
            publicationYear = edition.publicationYear,
            curriculumYear = edition.curriculumYear,
            track = edition.track,
            partNumber = edition.partNumber,
            bookType = edition.bookType,
            language = edition.language,
            sizeBytes = edition.sizeBytes,
            sha256 = edition.sha256,
            pageCount = if (edition.pageCount > 0) edition.pageCount else (downloadedFile?.pageCount ?: 0),
            originalFileName = edition.originalFileName,
            originalTitle = edition.originalTitle,
            sourceName = edition.sourceName,
            releaseTag = edition.releaseTag,
            reviewStatus = edition.reviewStatus,
            reviewReason = edition.reviewReason,
            needsReview = edition.needsReview,
            isDefaultEdition = edition.isDefault,
            supersededByEditionId = edition.supersededByEditionId,
            availableEditionsCount = availableEditionsCount,
            hasNewerEdition = hasNewerEdition,
            readingProgressPercent = readingProgressPercent.coerceIn(0, 100),
            isFavorite = userFlag?.isFavorite == true,
            // Strictly per-user preference; NEVER conflate with global DownloadedEditionFileEntity.isPinnedOffline
            isPinnedOffline = userFlag?.isPinnedOffline == true,
            isDownloadedOffline = isDownloaded,
            lastOpenedAt = userFlag?.lastOpenedAt ?: 0L,
            curriculumId = resolvedCurriculumId,
            curriculumName = curriculumName,
            volumeKind = resolvedVolumeKind,
            containsParts = containsParts,
            ageRangeYears = ageRangeYears,
            sourceNote = sourceNote,
            partDetectionNote = partDetectionNote,
            anomalyTreatment = anomalyTreatment,
            alternateEditionDownloaded = !alternateDownloadedEditionId.isNullOrBlank(),
            anyFamilyEditionDownloaded = anyFamilyEditionDownloaded || isDownloaded || !alternateDownloadedEditionId.isNullOrBlank(),
            alternateDownloadedEditionId = alternateDownloadedEditionId,
            alternateDownloadedEditionLabel = alternateDownloadedEditionLabel,
            availableEditionYears = availableEditionYears.distinct().sortedDescending()
        )
    }

    /**
     * Projects a selected edition using metadata strictly belonging to `edition.editionId`
     * from the matching snapshot (never copying metadata from a previously selected edition).
     */
    fun projectEditionWithMetadata(
        edition: BookEditionEntity,
        familyEditions: List<BookEditionEntity>,
        snapshotMeta: com.magd.tanweer.data.model.CatalogV2MetadataStore.SnapshotMetadata?,
        isDownloadedOffline: Boolean,
        alternateDownloadedEditionId: String? = null,
        alternateDownloadedEditionLabel: String? = null,
        userFlag: UserBookFlagEntity? = null,
        downloadedFile: DownloadedEditionFileEntity? = null
    ): BookItem {
        val edMeta = snapshotMeta?.editionMetadataById?.get(edition.editionId)
        val maxYear = familyEditions.mapNotNull { it.publicationYear }.maxOrNull() ?: 0
        val hasNewer = edition.publicationYear != null && maxYear > edition.publicationYear
        val resolvedCurriculumId = edMeta?.curriculumId?.takeIf { it.isNotBlank() }
            ?: snapshotMeta?.curriculumId?.takeIf { it.isNotBlank() }
            ?: "yemen-national-curriculum"
        val resolvedCurriculumName = edMeta?.curriculumName?.takeIf { it.isNotBlank() }
            ?: snapshotMeta?.curriculumName?.takeIf { it.isNotBlank() }
            ?: "المنهج اليمني"
        return projectEditionToBookItem(
            edition = edition,
            family = null,
            availableEditionsCount = familyEditions.size.coerceAtLeast(1),
            hasNewerEdition = hasNewer,
            userFlag = userFlag,
            downloadedFile = downloadedFile,
            alternateDownloadedEditionId = alternateDownloadedEditionId,
            alternateDownloadedEditionLabel = alternateDownloadedEditionLabel,
            availableEditionYears = familyEditions.mapNotNull { it.publicationYear }.distinct().sortedDescending(),
            curriculumName = resolvedCurriculumName,
            ageRangeYears = edMeta?.ageRangeYears,
            sourceNote = edMeta?.sourceNote,
            partDetectionNote = edMeta?.partDetectionNote,
            volumeKind = edMeta?.volumeKind,
            containsParts = edMeta?.containsParts.orEmpty(),
            anomalyTreatment = edMeta?.anomalyTreatment,
            isSelectedFilePresent = isDownloadedOffline,
            anyFamilyEditionDownloaded = isDownloadedOffline || !alternateDownloadedEditionId.isNullOrBlank()
        ).copy(
            curriculumId = resolvedCurriculumId,
            curriculumName = resolvedCurriculumName
        )
    }

    /**
     * Parses a GitHub Release asset filename into canonical metadata.
     */
    fun parseAssetToCanonical(asset: GitHubReleaseAsset): BookEntity? {
        val rawName = asset.name.trim()
        if (!rawName.endsWith(".pdf", ignoreCase = true)) return null

        val baseName = rawName.substringBeforeLast(".pdf")
        val parts = baseName.split("-", "_")
        if (parts.isEmpty()) return null

        val subjectPart = parts[0].trim().lowercase()
        val gradePart = parts.getOrNull(1)?.trim()?.toIntOrNull() ?: return null
        val partNumber = parts.getOrNull(2)?.trim()?.toIntOrNull()

        val (normSubjId, subjectName, subjectIcon) = mapSubjectMeta(subjectPart)
        val canonicalId = getCanonicalBookId(gradePart, normSubjId, partNumber)

        val partAr = when {
            subjectPart.contains("activities") -> AppLocaleManager.str(R.string.book_part_activities, "كتاب الأنشطة والتجارب العملية")
            subjectPart.contains("pupil") || subjectPart.contains("pubil") -> AppLocaleManager.str(R.string.book_part_pupil, "كتاب الطالب (Pupils Book)")
            subjectPart.contains("work") -> AppLocaleManager.str(R.string.book_part_workbook, "كتاب التدريبات (Workbook)")
            partNumber == null || partNumber == 0 -> AppLocaleManager.str(R.string.book_part_full, "كتاب المنهج الكامل")
            partNumber == 1 -> AppLocaleManager.str(R.string.book_part_1, "الجزء الأول")
            partNumber == 2 -> AppLocaleManager.str(R.string.book_part_2, "الجزء الثاني")
            partNumber == 3 -> AppLocaleManager.str(R.string.book_part_3, "الجزء الثالث")
            else -> AppLocaleManager.str(R.string.book_part_numbered, "الجزء %1\$d", partNumber)
        }

        val title = AppLocaleManager.str(R.string.book_title_pattern, "كتاب %1\$s (%2\$s)", subjectName, partAr)
        val sizeMb = Math.round((asset.size.toDouble() / (1024.0 * 1024.0)) * 10.0) / 10.0

        return BookEntity(
            id = canonicalId,
            gradeId = gradePart,
            subjectId = normSubjId,
            title = title,
            edition = AppLocaleManager.str(R.string.book_edition_official_curriculum, "إصدار رسمي - المناهج المعتمدة"),
            fileSizeMb = sizeMb,
            fileUrl = asset.browser_download_url,
            thumbnailUrl = null,
            subjectName = subjectName,
            subjectIcon = subjectIcon
        )
    }

    /**
     * Parses a catalog.json entry into canonical BookEntity.
     */
    fun parseCatalogItemToCanonical(item: CatalogBookItem): BookEntity {
        val (normSubjId, defaultSubjName, defaultSubjIcon) = mapSubjectMeta(item.subject_id)
        val canonicalId = getCanonicalBookId(item.grade_id, normSubjId, item.part_number)

        val subjectName = if (item.subject_name.isNotBlank()) item.subject_name else defaultSubjName
        val subjectIcon = if (item.subject_icon.isNotBlank()) item.subject_icon else defaultSubjIcon
        val title = if (item.title.isNotBlank()) item.title else AppLocaleManager.str(R.string.book_title_simple, "كتاب %1\$s", subjectName)

        return BookEntity(
            id = canonicalId,
            gradeId = item.grade_id,
            subjectId = normSubjId,
            title = title,
            edition = item.edition ?: AppLocaleManager.str(R.string.book_edition_approved_curriculum, "إصدار معتمد - المناهج الدراسية"),
            fileSizeMb = if (item.size_mb > 0) item.size_mb else (item.size_bytes.toDouble() / (1024 * 1024)),
            fileUrl = item.download_url,
            thumbnailUrl = null,
            subjectName = subjectName,
            subjectIcon = subjectIcon
        )
    }

    /**
     * Legacy compatibility fallback only. Do NOT merge legacy `catalog.json`
     * with `catalog.v2.json`. Used solely when v2 is unreachable and no valid
     * v2 snapshot is cached locally.
     */
    fun resolveAndMerge(
        catalogResponse: BooksCatalogResponse?,
        releases: List<GitHubRelease>?
    ): ResolvedBookCatalog {
        val mergedMap = LinkedHashMap<String, BookEntity>()

        // 1. Legacy compatibility catalog fallback when v2 is unavailable
        if (catalogResponse != null && catalogResponse.books.isNotEmpty()) {
            catalogResponse.books.forEach { item ->
                val catalogBook = parseCatalogItemToCanonical(item)
                mergedMap[catalogBook.id] = catalogBook
            }
        }

        // 2. Determine active release tag and latest release assets
        val latestRelease = releases?.firstOrNull { !it.assets.isNullOrEmpty() }
        val releaseTag = latestRelease?.tag_name ?: releases?.firstOrNull()?.tag_name
        val catalogVersion = catalogResponse?.version?.toString()

        // 3. Enrich existing catalog items with live release download URLs and file sizes
        latestRelease?.assets?.forEach { asset ->
            parseAssetToCanonical(asset)?.let { assetBook ->
                val existing = mergedMap[assetBook.id]
                if (existing != null) {
                    mergedMap[assetBook.id] = existing.copy(
                        fileUrl = if (assetBook.fileUrl.isNotBlank()) assetBook.fileUrl else existing.fileUrl,
                        fileSizeMb = if (assetBook.fileSizeMb > 0) assetBook.fileSizeMb else existing.fileSizeMb
                    )
                } else if (catalogResponse == null || catalogResponse.books.isEmpty()) {
                    // Only insert asset as standalone book if catalog.json is completely absent
                    mergedMap[assetBook.id] = assetBook
                }
            }
        }

        val allBooks = mergedMap.values.toList().distinctBy { it.id }
        val canonicalBooks = allBooks.map { book ->
            CanonicalBook(
                canonicalId = book.id,
                gradeId = book.gradeId,
                subjectId = book.subjectId,
                title = book.title,
                edition = book.edition,
                fileSizeMb = book.fileSizeMb,
                fileUrl = book.fileUrl,
                releaseTag = releaseTag,
                localFileName = "${book.id}.pdf"
            )
        }
        return ResolvedBookCatalog(
            books = allBooks,
            canonicalBooks = canonicalBooks,
            releaseTag = releaseTag,
            catalogVersion = catalogVersion,
            totalCount = allBooks.size
        )
    }
}
