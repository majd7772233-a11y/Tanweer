package com.magd.tanweer.data.model

import com.magd.tanweer.data.local.BookCatalogSnapshotEntity
import com.magd.tanweer.data.local.BookEditionEntity
import com.magd.tanweer.data.local.BookFamilyEntity
import com.magd.tanweer.data.local.LegacyBookMappingEntity
import com.magd.tanweer.util.BookTitleQualityAuditor
import com.magd.tanweer.util.PdfUrlSecurityPolicy
import com.magd.tanweer.util.SubjectNormalizer
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

data class CatalogV2SourceAnomaly(
    val sourcePath: String,
    val grade: Int,
    val subject: String,
    val treatment: String,
    val reason: String
)

data class CatalogV2EditionMetadata(
    val curriculumId: String = "yemen-national-curriculum",
    val curriculumName: String = "المنهج اليمني",
    val volumeKind: String? = null,
    val containsParts: List<Int> = emptyList(),
    val ageRangeYears: String? = null,
    val sourceNote: String? = null,
    val partDetectionNote: String? = null,
    val anomalyTreatment: String? = null,
    val printYear: Int? = null
)

data class ParsedCatalogV2(
    val snapshot: BookCatalogSnapshotEntity,
    val families: List<BookFamilyEntity>,
    val editions: List<BookEditionEntity>,
    val legacyMappings: List<LegacyBookMappingEntity>,
    val warnings: List<String>,
    val editionMetadataById: Map<String, CatalogV2EditionMetadata> = emptyMap(),
    val sourceAnomalies: List<CatalogV2SourceAnomaly> = emptyList(),
    val curriculumId: String = "yemen-national-curriculum",
    val curriculumName: String = "المنهج اليمني",
    val editionLabelsByYear: Map<Int, String> = emptyMap()
)

sealed class CatalogV2ValidationResult {
    data class Valid(val catalog: ParsedCatalogV2) : CatalogV2ValidationResult()
    data class Invalid(val reasons: List<String>) : CatalogV2ValidationResult()
}

/**
 * Parses and strictly validates `catalog.v2.json` from the official `tanweer-books` repo.
 * - Never merges legacy `catalog.json` into v2.
 * - Never treats `books-v1` as a visible 3rd edition.
 * - Rejects untrusted hosts, invalid SHA-256 digests, duplicate edition IDs, or broken family links.
 * - Audits suspicious titles independently while preserving original source metadata.
 */
object CatalogV2ParserAndValidator {

    const val CATALOG_V2_URL = "https://raw.githubusercontent.com/majd7772233-a11y/tanweer-books/main/catalog.v2.json"
    const val BUNDLED_CATALOG_ASSET_PATH = "books/catalog.v2.json"
    private const val SUPPORTED_SCHEMA_MAJOR = 2
    private val scraperAsciiSubjectPattern = Regex("^كتاب\\s+[a-zA-Z0-9\\s._-]+$")

    fun parseAndValidate(
        rawJson: String,
        etag: String? = null,
        lastModified: String? = null,
        fallbackReleaseTag: String? = null
    ): CatalogV2ValidationResult {
        val trimmed = rawJson.removePrefix("\uFEFF").trim()
        if (trimmed.isEmpty()) {
            return CatalogV2ValidationResult.Invalid(listOf("EMPTY_CATALOG_PAYLOAD"))
        }

        val root = try {
            JSONObject(trimmed)
        } catch (e: Exception) {
            return CatalogV2ValidationResult.Invalid(listOf("INVALID_JSON: ${e.message}"))
        }

        val schemaVersion = parseSchemaVersion(root)
        if (schemaVersion != SUPPORTED_SCHEMA_MAJOR) {
            return CatalogV2ValidationResult.Invalid(listOf("UNSUPPORTED_SCHEMA_VERSION:$schemaVersion"))
        }

        val errors = mutableListOf<String>()
        val warnings = mutableListOf<String>()
        val releaseTag = root.optNonBlank("release_tag", "releaseTag", "tag_name", "tag")
            ?: fallbackReleaseTag?.takeIf { it.isNotBlank() }
        if (releaseTag != null && !PdfUrlSecurityPolicy.isValidReleaseRef(releaseTag)) {
            errors.add("INVALID_RELEASE_REF:$releaseTag")
        }

        val generatedAt = root.optNonBlank("generated_at", "generatedAt", "updated_at") ?: ""
        val catalogVersion = root.optNonBlank("catalog_version", "catalogVersion", "version") ?: "2"
        val contentHash = sha256Hex(trimmed)
        val snapshotId = "snap_${catalogVersion}_${contentHash.take(12)}"

        // Extract records from any of the standard v2 array keys (`books`, `records`, `editions`, `items`)
        val rawRecords = root.optJSONArray("books")
            ?: root.optJSONArray("records")
            ?: root.optJSONArray("editions")
            ?: root.optJSONArray("items")

        if (rawRecords == null || rawRecords.length() == 0) {
            return CatalogV2ValidationResult.Invalid(listOf("MISSING_OR_EMPTY_RECORDS_ARRAY"))
        }

        val rootCurriculum = root.optJSONObject("curriculum")
        val rootCurriculumId = rootCurriculum?.optNonBlank("id") ?: "yemen-national-curriculum"
        val rootCurriculumName = rootCurriculum?.optNonBlank("name") ?: "المنهج اليمني"

        val rootEditionsMeta = parseRootEditionLabels(root.optJSONArray("editions"))
        val editionLabelsById = rootEditionsMeta.first
        val editionLabelsByYear = rootEditionsMeta.second
        val sourceAnomalies = parseSourceAnomalies(root.optJSONArray("source_anomalies"))
        val anomalyBySourcePath = sourceAnomalies.associateBy { it.sourcePath.trim().lowercase() }

        val seenEditionIds = mutableSetOf<String>()
        val familyMap = LinkedHashMap<String, BookFamilyEntity>()
        val editions = mutableListOf<BookEditionEntity>()
        val editionMetadataById = LinkedHashMap<String, CatalogV2EditionMetadata>()
        val assetTokensByEditionId = LinkedHashMap<String, String>()
        val explicitFamiliesById = parseOptionalFamiliesArray(root.optJSONArray("families"), snapshotId)

        for (i in 0 until rawRecords.length()) {
            val obj = rawRecords.optJSONObject(i)
            if (obj == null) {
                warnings.add("SKIPPED_NON_OBJECT_RECORD_$i")
                continue
            }

            // Skip hidden technical recovery tag (`books-v1`) if ever present as a record
            val recordReleaseTag = obj.optNonBlank("release_tag", "releaseTag", "tag") ?: releaseTag
            if (recordReleaseTag.equals("books-v1", ignoreCase = true)) {
                warnings.add("SKIPPED_HIDDEN_FALLBACK_BOOKS_V1_RECORD_$i")
                continue
            }

            // In catalog.v2.json, `id` is the unique book record ID ("book-..."), while
            // `edition_id` is the shared curriculum edition identifier ("yemen-curriculum-2014/2017").
            val editionId = obj.optNonBlank("id", "record_id", "book_id", "edition_record_id", "edition_id", "editionId")
            if (editionId.isNullOrBlank()) {
                errors.add("MISSING_EDITION_ID_AT_$i")
                continue
            }
            if (!seenEditionIds.add(editionId)) {
                errors.add("DUPLICATE_EDITION_ID:$editionId")
                continue
            }

            val downloadUrl = obj.optNonBlank("download_url", "downloadUrl", "url", "file_url")
            if (!PdfUrlSecurityPolicy.isTrustedPdfUrl(downloadUrl)) {
                errors.add("UNTRUSTED_OR_INVALID_URL:$editionId")
                continue
            }

            val rawSha = obj.optNonBlank("sha256", "sha_256", "checksum_sha256")
            if (rawSha.isNullOrBlank()) {
                errors.add("MISSING_SHA256:$editionId")
                continue
            }
            val normalizedSha = PdfUrlSecurityPolicy.normalizeSha256(rawSha)
            if (normalizedSha == null) {
                errors.add("INVALID_SHA256:$editionId")
                continue
            }

            val sizeBytes = obj.optLong("size_bytes", obj.optLong("sizeBytes", obj.optLong("size", 0L)))
            if (sizeBytes <= 0L) {
                errors.add("INVALID_SIZE_BYTES:$editionId:$sizeBytes")
                continue
            }

            val gradeId = parseGradeId(obj)
            if (gradeId !in 0..12) {
                errors.add("INVALID_GRADE_ID:$editionId:$gradeId")
                continue
            }

            val rawSubject = obj.optNonBlank("subject_id", "subjectId", "subject", "subject_name", "subjectName") ?: "general"
            val normSubjectId = SubjectNormalizer.normalizeKey(rawSubject)
            val (_, defaultSubjectAr, defaultIcon) = SubjectNormalizer.subjectMeta(normSubjectId)
            val resolvedSubjectName = resolveCleanSubjectName(
                rawSubjectName = obj.optNonBlank("subject_name_ar", "subject_name", "subjectName"),
                defaultSubjectAr = defaultSubjectAr
            )
            val track = SubjectNormalizer.normalizeTrack(obj.optNonBlank("track", "stream", "branch"))
            val volumeKind = obj.optNonBlank("volume_kind", "volumeKind")?.lowercase()
            val containsParts = parseIntList(obj.optJSONArray("contains_parts"))
            // Preserve explicit part_number verbatim; never invent a part number for combined_full_copy or unsegmented volumes.
            val partNumber = if (volumeKind == "combined_full_copy" || volumeKind == "unsegmented_complete") {
                null
            } else {
                parseNullablePositiveInt(obj, "part_number", "partNumber", "part")
            }
            val rawBookType = obj.optNonBlank("book_type", "bookType", "type")?.uppercase() ?: "STUDENT"
            val bookType = when (volumeKind) {
                "combined_full_copy" -> "COMBINED_FULL_COPY"
                "unsegmented_complete" -> "UNSEGMENTED_COMPLETE"
                else -> rawBookType
            }
            val sourcePath = obj.optNonBlank("source_path", "sourcePath")
            val matchedAnomaly = sourcePath?.let { anomalyBySourcePath[it.trim().lowercase()] }
                ?: sourceAnomalies.firstOrNull { anomaly ->
                    anomaly.grade == gradeId &&
                        SubjectNormalizer.normalizeKey(anomaly.subject) == normSubjectId &&
                        when (anomaly.treatment) {
                            "combined_full_copy" -> volumeKind == "combined_full_copy"
                            "unsegmented_complete_with_part_1_only" -> volumeKind == "unsegmented_complete"
                            "inferred_part_1" -> partNumber == 1 && !obj.optNonBlank("part_detection_note", "partDetectionNote").isNullOrBlank()
                            else -> false
                        }
                }
            val language = obj.optNonBlank("language", "lang")?.lowercase() ?: "ar"
            val publicationYear = parsePublicationYear(obj)
            val printYear = parseNullablePositiveInt(obj, "print_year", "printYear") ?: publicationYear
            val curriculumId = obj.optNonBlank("curriculum_id", "curriculumId") ?: rootCurriculumId
            val curriculumName = obj.optNonBlank("curriculum_name", "curriculumName") ?: rootCurriculumName
            // Never copy printYear into curriculumYear: 2014 and 2017 are cover/print variants of the same curriculum.
            val curriculumYear = obj.optNonBlank("curriculum_year", "curriculumYear", "academic_year")
            val ageRangeYears = obj.optNonBlank("age_range_years", "ageRangeYears")
            val sourceNote = obj.optNonBlank("source_note", "sourceNote") ?: matchedAnomaly?.reason
            val partDetectionNote = obj.optNonBlank("part_detection_note", "partDetectionNote")
            val assetSubjectToken = obj.optNonBlank("asset_subject_token", "assetSubjectToken")
            if (!assetSubjectToken.isNullOrBlank()) {
                assetTokensByEditionId[editionId] = assetSubjectToken
            }
            val sourceUrlHint = obj.optNonBlank("source_url", "sourceUrl")
            val originalFileName = obj.optNonBlank(
                "original_filename",
                "originalFileName",
                "source_filename",
                "archive_member",
                "asset_name",
                "filename"
            )
            val sourceName = obj.optNonBlank("source_name", "sourceName", "source", "archive_source")
                ?: inferSourceFromYearOrPath(publicationYear, sourceUrlHint ?: downloadUrl, originalFileName)
            val pageCount = obj.optInt("page_count", obj.optInt("pageCount", obj.optInt("pages", 0))).coerceAtLeast(0)
            val coverUrl = obj.optNonBlank("cover_url", "coverUrl", "thumbnail_url", "preview_url")
                ?.takeIf { PdfUrlSecurityPolicy.isTrustedDownloadUrl(it) }
            val supersededBy = obj.optNonBlank("superseded_by_edition_id", "supersededByEditionId", "replaced_by")
            val previousEditionId = obj.optNonBlank("previous_edition_id", "previousEditionId")
            val legacyBookId = obj.optNonBlank("legacy_id", "legacy_book_id", "legacyBookId")
            val upstreamNeedsReview = obj.optBoolean("needs_review", obj.optBoolean("needsReview", false)) ||
                obj.optNonBlank("review_status", "reviewStatus").equals("NEEDS_REVIEW", ignoreCase = true)

            val rawTitle = obj.optNonBlank("title", "title_ar", "titleAr", "name")
            val titleEn = obj.optNonBlank("title_en", "titleEn")
            val auditedTitle = BookTitleQualityAuditor.audit(
                rawTitle = rawTitle,
                originalFileName = originalFileName,
                subjectId = normSubjectId,
                gradeId = gradeId,
                publicationYear = publicationYear,
                track = track,
                partNumber = partNumber,
                upstreamNeedsReview = upstreamNeedsReview
            )
            if (auditedTitle.needsReview) {
                warnings.add("TITLE_NEEDS_REVIEW:$editionId:${auditedTitle.reviewReason}")
            }

            val familyId = obj.optNonBlank("book_family_id", "bookFamilyId", "family_id", "familyId")
                ?: deriveStableFamilyId(gradeId, normSubjectId, track, partNumber, bookType)

            val isDefault = when {
                obj.has("is_default") -> obj.optBoolean("is_default", false)
                obj.has("isDefault") -> obj.optBoolean("isDefault", false)
                publicationYear == 2017 -> true
                publicationYear == 2014 -> false
                else -> false
            }

            val explicitEditionKey = obj.optNonBlank("edition_id", "editionId")
            val editionLabel = obj.optNonBlank("edition_label", "editionLabel", "edition")
                ?: explicitEditionKey?.let { editionLabelsById[it] }
                ?: publicationYear?.let { editionLabelsByYear[it] }
                ?: when (publicationYear) {
                    2017 -> "نسخة الغلاف 2017"
                    2014 -> "نسخة الغلاف 2014"
                    null -> "نسخة رسمية"
                    else -> "نسخة الغلاف $publicationYear"
                }

            val familyEntity = explicitFamiliesById[familyId] ?: familyMap[familyId] ?: BookFamilyEntity(
                bookFamilyId = familyId,
                curriculum = curriculumId,
                gradeId = gradeId,
                track = track,
                subjectId = normSubjectId,
                subjectNameAr = resolvedSubjectName,
                subjectNameEn = obj.optNonBlank("subject_name_en", "subjectNameEn") ?: normSubjectId.replace("_", " ").replaceFirstChar { it.uppercase() },
                subjectIcon = obj.optNonBlank("subject_icon", "subjectIcon") ?: defaultIcon,
                titleAr = auditedTitle.displayTitle,
                titleEn = titleEn ?: auditedTitle.displayTitle,
                partNumber = partNumber,
                bookType = bookType,
                language = language,
                status = obj.optNonBlank("status") ?: "ACTIVE",
                snapshotId = snapshotId
            )
            if (!familyMap.containsKey(familyId)) {
                familyMap[familyId] = familyEntity
            } else if (isDefault && !auditedTitle.needsReview) {
                familyMap[familyId] = familyEntity.copy(titleAr = auditedTitle.displayTitle)
            }

            editionMetadataById[editionId] = CatalogV2EditionMetadata(
                curriculumId = curriculumId,
                curriculumName = curriculumName,
                volumeKind = volumeKind,
                containsParts = containsParts,
                ageRangeYears = ageRangeYears,
                sourceNote = sourceNote,
                partDetectionNote = partDetectionNote,
                anomalyTreatment = matchedAnomaly?.treatment,
                printYear = printYear
            )

            editions.add(
                BookEditionEntity(
                    editionId = editionId,
                    bookFamilyId = familyId,
                    legacyBookId = legacyBookId,
                    editionLabel = editionLabel,
                    title = auditedTitle.displayTitle,
                    originalTitle = auditedTitle.originalTitle,
                    titleEn = titleEn,
                    publicationYear = publicationYear,
                    curriculumYear = curriculumYear,
                    track = track,
                    gradeId = gradeId,
                    subjectId = normSubjectId,
                    subjectName = resolvedSubjectName,
                    subjectIcon = obj.optNonBlank("subject_icon", "subjectIcon") ?: defaultIcon,
                    partNumber = partNumber,
                    bookType = bookType,
                    originalFileName = originalFileName,
                    sourceName = sourceName,
                    downloadUrl = downloadUrl!!,
                    sizeBytes = sizeBytes,
                    sha256 = normalizedSha,
                    pageCount = pageCount,
                    language = language,
                    coverUrl = coverUrl,
                    reviewStatus = if (auditedTitle.needsReview) "NEEDS_REVIEW" else "CONFIRMED",
                    reviewReason = auditedTitle.reviewReason,
                    needsReview = auditedTitle.needsReview,
                    releaseTag = recordReleaseTag,
                    isDefault = isDefault,
                    previousEditionId = previousEditionId,
                    supersededByEditionId = supersededBy,
                    updatedAt = obj.optNonBlank("updated_at", "updatedAt"),
                    snapshotId = snapshotId
                )
            )
        }

        // Integrity check: every edition points to an existing family and no duplicate IDs slipped in.
        val validEditions = editions.filter { familyMap.containsKey(it.bookFamilyId) }
        if (validEditions.isEmpty()) {
            errors.add("NO_VALID_EDITIONS_AFTER_VALIDATION")
        }

        if (errors.isNotEmpty() && validEditions.isEmpty()) {
            return CatalogV2ValidationResult.Invalid(errors)
        }
        // Fail whole snapshot on structural/security/integrity errors (duplicate IDs, untrusted URLs, missing/invalid hashes, invalid size)
        val blockingErrors = errors.filter {
            it.startsWith("DUPLICATE_EDITION_ID") ||
                it.startsWith("UNTRUSTED_OR_INVALID_URL") ||
                it.startsWith("MISSING_SHA256") ||
                it.startsWith("INVALID_SHA256") ||
                it.startsWith("INVALID_SIZE_BYTES") ||
                it.startsWith("INVALID_RELEASE_REF") ||
                it.startsWith("NO_VALID_EDITIONS")
        }
        if (blockingErrors.isNotEmpty()) {
            return CatalogV2ValidationResult.Invalid(blockingErrors)
        }

        // Ensure every family has at most one clear default (prefer 2017, then explicit isDefault, then newest year).
        val normalizedEditions = normalizeDefaultEditionPerFamily(validEditions)

        // Build legacy `(grade, subject, part)` mapping table including real v1 subject aliases,
        // flagging colliding/ambiguous groups cleanly without guessing.
        val legacyMappings = buildLegacyMappings(normalizedEditions, assetTokensByEditionId)

        val snapshot = BookCatalogSnapshotEntity(
            snapshotId = snapshotId,
            schemaVersion = schemaVersion,
            catalogVersion = catalogVersion,
            generatedAt = generatedAt,
            contentHash = contentHash,
            etag = etag,
            lastModified = lastModified,
            releaseTag = releaseTag,
            totalFamilies = familyMap.size,
            totalEditions = normalizedEditions.size,
            needsReviewCount = normalizedEditions.count { it.needsReview },
            isActive = false,
            isPreviousValid = false,
            downloadedAt = System.currentTimeMillis(),
            validationSummary = "families=${familyMap.size},editions=${normalizedEditions.size},warnings=${warnings.size}"
        )

        return CatalogV2ValidationResult.Valid(
            ParsedCatalogV2(
                snapshot = snapshot,
                families = familyMap.values.toList(),
                editions = normalizedEditions,
                legacyMappings = legacyMappings,
                warnings = warnings,
                editionMetadataById = editionMetadataById,
                sourceAnomalies = sourceAnomalies,
                curriculumId = rootCurriculumId,
                curriculumName = rootCurriculumName,
                editionLabelsByYear = editionLabelsByYear
            )
        )
    }

    private fun parseSourceAnomalies(arr: JSONArray?): List<CatalogV2SourceAnomaly> {
        if (arr == null) return emptyList()
        val out = mutableListOf<CatalogV2SourceAnomaly>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val treatment = obj.optNonBlank("treatment") ?: continue
            out.add(
                CatalogV2SourceAnomaly(
                    sourcePath = obj.optNonBlank("source_path", "sourcePath").orEmpty(),
                    grade = obj.optInt("grade", -1),
                    subject = obj.optNonBlank("subject").orEmpty(),
                    treatment = treatment,
                    reason = obj.optNonBlank("reason").orEmpty()
                )
            )
        }
        return out
    }

    private fun parseRootEditionLabels(arr: JSONArray?): Pair<Map<String, String>, Map<Int, String>> {
        if (arr == null) return emptyMap<String, String>() to emptyMap()
        val byId = LinkedHashMap<String, String>()
        val byYear = LinkedHashMap<Int, String>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val label = obj.optNonBlank("label", "edition_label", "name") ?: continue
            obj.optNonBlank("id", "edition_id")?.let { byId[it] = label }
            val yr = obj.optInt("year", 0)
            if (yr in 1990..2100) byYear[yr] = label
        }
        return byId to byYear
    }

    private fun parseIntList(arr: JSONArray?): List<Int> {
        if (arr == null) return emptyList()
        val out = mutableListOf<Int>()
        for (i in 0 until arr.length()) {
            val v = arr.optInt(i, -1)
            if (v > 0) out.add(v)
        }
        return out
    }

    private fun parseOptionalFamiliesArray(arr: JSONArray?, snapshotId: String): Map<String, BookFamilyEntity> {
        if (arr == null) return emptyMap()
        val result = LinkedHashMap<String, BookFamilyEntity>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val familyId = obj.optNonBlank("book_family_id", "bookFamilyId", "id") ?: continue
            val gradeId = parseGradeId(obj).coerceIn(0, 12)
            val normSubject = SubjectNormalizer.normalizeKey(
                obj.optNonBlank("subject_id", "subjectId", "subject") ?: "general"
            )
            val (_, defaultName, defaultIcon) = SubjectNormalizer.subjectMeta(normSubject)
            result[familyId] = BookFamilyEntity(
                bookFamilyId = familyId,
                curriculum = obj.optNonBlank("curriculum", "country") ?: "YE",
                gradeId = gradeId,
                track = SubjectNormalizer.normalizeTrack(obj.optNonBlank("track", "stream")),
                subjectId = normSubject,
                subjectNameAr = obj.optNonBlank("subject_name_ar", "subject_name") ?: defaultName,
                subjectNameEn = obj.optNonBlank("subject_name_en") ?: normSubject.replace("_", " ").replaceFirstChar { it.uppercase() },
                subjectIcon = obj.optNonBlank("subject_icon") ?: defaultIcon,
                titleAr = obj.optNonBlank("title_ar", "title") ?: defaultName,
                titleEn = obj.optNonBlank("title_en") ?: defaultName,
                partNumber = parseNullablePositiveInt(obj, "part_number", "partNumber", "part"),
                bookType = obj.optNonBlank("book_type", "bookType")?.uppercase() ?: "STUDENT",
                language = obj.optNonBlank("language", "lang")?.lowercase() ?: "ar",
                status = obj.optNonBlank("status") ?: "ACTIVE",
                snapshotId = snapshotId
            )
        }
        return result
    }

    private fun normalizeDefaultEditionPerFamily(editions: List<BookEditionEntity>): List<BookEditionEntity> {
        return editions.groupBy { it.bookFamilyId }.values.flatMap { familyEditions ->
            val chosen = familyEditions.firstOrNull { it.publicationYear == 2017 }
                ?: familyEditions.firstOrNull { it.isDefault }
                ?: familyEditions.maxByOrNull { it.publicationYear ?: 0 }
            val chosenId = chosen?.editionId
            familyEditions.map { it.copy(isDefault = it.editionId == chosenId) }
        }
    }

    private fun buildLegacyMappings(
        editions: List<BookEditionEntity>,
        assetTokensByEditionId: Map<String, String>
    ): List<LegacyBookMappingEntity> {
        val now = System.currentTimeMillis()
        val keyToEditions = LinkedHashMap<String, MutableList<BookEditionEntity>>()

        fun register(legacyKey: String, ed: BookEditionEntity) {
            if (legacyKey.isBlank()) return
            val list = keyToEditions.getOrPut(legacyKey) { mutableListOf() }
            if (list.none { it.editionId == ed.editionId }) {
                list.add(ed)
            }
        }

        editions.forEach { ed ->
            val partSuffix = if (ed.partNumber != null && ed.partNumber > 0) "_${ed.partNumber}" else ""
            val explicitLegacy = ed.legacyBookId?.takeIf { it.isNotBlank() }
            if (explicitLegacy != null) {
                register(explicitLegacy, ed)
            }
            // Canonical v1 normalized key: book_<grade>_<subjectId>[_<part>]
            register("book_${ed.gradeId}_${ed.subjectId}$partSuffix", ed)

            // Raw v1 asset_subject_token key when present in catalog.v2.json
            assetTokensByEditionId[ed.editionId]?.let { rawTok ->
                val cleanTok = rawTok.trim().lowercase().replace("-", "_")
                if (cleanTok.isNotEmpty() && cleanTok != ed.subjectId) {
                    register("book_${ed.gradeId}_${cleanTok}$partSuffix", ed)
                }
            }

            // Explicit known v1 subject renames (e.g. cartography <- principlescartography, biology <- neighborhoods)
            SubjectNormalizer.legacyTokenAliasesForSubject(ed.subjectId).forEach { alias ->
                if (alias != ed.subjectId) {
                    register("book_${ed.gradeId}_${alias}$partSuffix", ed)
                }
            }
        }

        return keyToEditions.map { (legacyKey, group) ->
            val distinctFamilies = group.groupBy { it.bookFamilyId }
            if (distinctFamilies.size == 1) {
                val chosen = group.firstOrNull { it.isDefault }
                    ?: group.firstOrNull { it.publicationYear == 2017 }
                    ?: group.maxWithOrNull(compareBy<BookEditionEntity> { it.publicationYear ?: 0 }.thenBy { it.editionId })
                    ?: group.first()
                val reason = if (group.size == 1) {
                    "UNIQUE_MATCH"
                } else {
                    "SINGLE_FAMILY_DEFAULT:${distinctFamilies.keys.single()}:${group.size}"
                }
                LegacyBookMappingEntity(
                    legacyBookId = legacyKey,
                    confirmedEditionId = chosen.editionId,
                    mappingStatus = "CONFIRMED",
                    reason = reason,
                    createdAt = now
                )
            } else {
                // True cross-family collision: NEVER silently assign to one book family.
                val familyIds = distinctFamilies.keys.sorted().joinToString(",")
                LegacyBookMappingEntity(
                    legacyBookId = legacyKey,
                    confirmedEditionId = null,
                    mappingStatus = "AMBIGUOUS",
                    reason = "COLLIDING_FAMILIES:${distinctFamilies.size}:$familyIds",
                    createdAt = now
                )
            }
        }
    }

    private fun deriveStableFamilyId(
        gradeId: Int,
        subjectId: String,
        track: String,
        partNumber: Int?,
        bookType: String
    ): String {
        val trackSuffix = if (track != "GENERAL") "_${track.lowercase()}" else ""
        val typeSuffix = if (bookType != "STUDENT") "_${bookType.lowercase()}" else ""
        val partSuffix = if (partNumber != null && partNumber > 0) "_p$partNumber" else ""
        return "fam_g${gradeId}_${subjectId}${trackSuffix}${typeSuffix}${partSuffix}"
    }

    private fun parseSchemaVersion(root: JSONObject): Int {
        val v = root.opt("schema_version") ?: root.opt("schemaVersion") ?: root.opt("version")
        return when (v) {
            is Number -> v.toInt()
            is String -> v.trim().substringBefore(".").toIntOrNull() ?: 0
            else -> 0
        }
    }

    private fun parseGradeId(obj: JSONObject): Int {
        val raw = obj.opt("grade_id") ?: obj.opt("gradeId") ?: obj.opt("grade")
        return when (raw) {
            is Number -> raw.toInt()
            is String -> {
                val s = raw.trim().lowercase()
                when {
                    s in setOf("kg", "kg1", "kg2", "kindergarten", "الروضة", "رياض الأطفال", "0") -> 0
                    else -> s.toIntOrNull() ?: -1
                }
            }
            else -> -1
        }
    }

    private fun parsePublicationYear(obj: JSONObject): Int? {
        val candidates = listOf("publication_year", "publicationYear", "edition_year", "editionYear", "year")
        for (key in candidates) {
            if (!obj.has(key) || obj.isNull(key)) continue
            val value = obj.opt(key)
            val yr = when (value) {
                is Number -> value.toInt()
                is String -> Regex("(19|20)\\d{2}").find(value)?.value?.toIntOrNull()
                else -> null
            }
            if (yr != null && yr in 1990..2100) return yr
        }
        val path = obj.optNonBlank("download_url", "downloadUrl", "source_name", "source") ?: ""
        return when {
            path.contains("YemenBooks2023", ignoreCase = true) -> 2017
            path.contains("/Student/", ignoreCase = true) -> 2014
            else -> null
        }
    }

    private fun inferSourceFromYearOrPath(year: Int?, url: String?, fileName: String?): String {
        val combined = "${url.orEmpty()} ${fileName.orEmpty()}"
        return when {
            combined.contains("YemenBooks2023", ignoreCase = true) || year == 2017 -> "YemenBooks2023"
            combined.contains("Student/", ignoreCase = true) || year == 2014 -> "Student"
            else -> "tanweer-books"
        }
    }

    private fun parseNullablePositiveInt(obj: JSONObject, vararg keys: String): Int? {
        for (key in keys) {
            if (!obj.has(key) || obj.isNull(key)) continue
            val value = obj.opt(key)
            val num = when (value) {
                is Number -> value.toInt()
                is String -> value.trim().toIntOrNull()
                else -> null
            }
            if (num != null && num > 0) return num
        }
        return null
    }

    private fun JSONObject.optNonBlank(vararg keys: String): String? {
        for (key in keys) {
            if (has(key) && !isNull(key)) {
                val str = optString(key, "").trim()
                if (str.isNotEmpty() && !str.equals("null", ignoreCase = true)) return str
            }
        }
        return null
    }

    private fun resolveCleanSubjectName(rawSubjectName: String?, defaultSubjectAr: String): String {
        val raw = rawSubjectName?.trim().orEmpty()
        if (raw.isEmpty()) return defaultSubjectAr
        // Upstream scraper emits placeholder labels like "كتاب neighborhoods" for unmapped tokens.
        // Prefer our localized SubjectNormalizer label when it has a clean Arabic mapping.
        if (scraperAsciiSubjectPattern.matches(raw) && defaultSubjectAr.any { it in '\u0600'..'\u06FF' }) {
            return defaultSubjectAr
        }
        return raw
    }

    fun sha256Hex(content: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(content.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }
}
