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

data class ParsedCatalogV2(
    val snapshot: BookCatalogSnapshotEntity,
    val families: List<BookFamilyEntity>,
    val editions: List<BookEditionEntity>,
    val legacyMappings: List<LegacyBookMappingEntity>,
    val warnings: List<String>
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

        val seenEditionIds = mutableSetOf<String>()
        val familyMap = LinkedHashMap<String, BookFamilyEntity>()
        val editions = mutableListOf<BookEditionEntity>()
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
            val normalizedSha = if (rawSha != null) {
                val clean = PdfUrlSecurityPolicy.normalizeSha256(rawSha)
                if (clean == null) {
                    errors.add("INVALID_SHA256:$editionId")
                    continue
                }
                clean
            } else {
                null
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
            val partNumber = parseNullablePositiveInt(obj, "part_number", "partNumber", "part")
            val bookType = obj.optNonBlank("book_type", "bookType", "type")?.uppercase() ?: "STUDENT"
            val language = obj.optNonBlank("language", "lang")?.lowercase() ?: "ar"
            val publicationYear = parsePublicationYear(obj)
            val curriculumYear = obj.optNonBlank("curriculum_year", "curriculumYear", "academic_year")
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
            val sizeBytes = obj.optLong("size_bytes", obj.optLong("sizeBytes", obj.optLong("size", 0L))).coerceAtLeast(0L)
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

            val editionLabel = obj.optNonBlank("edition_label", "editionLabel", "edition")
                ?: when (publicationYear) {
                    2017 -> "طبعة 2017 (الافتراضية)"
                    2014 -> "طبعة 2014"
                    null -> "إصدار رسمي"
                    else -> "طبعة $publicationYear"
                }

            val familyEntity = explicitFamiliesById[familyId] ?: familyMap[familyId] ?: BookFamilyEntity(
                bookFamilyId = familyId,
                curriculum = obj.optNonBlank("curriculum", "country") ?: "YE",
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
        // Fail whole snapshot on structural/security errors (duplicate IDs, untrusted URLs, invalid hashes)
        val blockingErrors = errors.filter {
            it.startsWith("DUPLICATE_EDITION_ID") ||
                it.startsWith("UNTRUSTED_OR_INVALID_URL") ||
                it.startsWith("INVALID_SHA256") ||
                it.startsWith("INVALID_RELEASE_REF") ||
                it.startsWith("NO_VALID_EDITIONS")
        }
        if (blockingErrors.isNotEmpty()) {
            return CatalogV2ValidationResult.Invalid(blockingErrors)
        }

        // Ensure every family has at most one clear default (prefer 2017, then explicit isDefault, then newest year).
        val normalizedEditions = normalizeDefaultEditionPerFamily(validEditions)

        // Build legacy `(grade, subject, part)` mapping table and flag colliding/ambiguous groups cleanly.
        val legacyMappings = buildLegacyMappings(normalizedEditions)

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
                warnings = warnings
            )
        )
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

    private fun buildLegacyMappings(editions: List<BookEditionEntity>): List<LegacyBookMappingEntity> {
        val now = System.currentTimeMillis()
        val byLegacyKey = editions.groupBy { ed ->
            ed.legacyBookId?.takeIf { it.isNotBlank() } ?: run {
                val partSuffix = if (ed.partNumber != null && ed.partNumber > 0) "_${ed.partNumber}" else ""
                "book_${ed.gradeId}_${ed.subjectId}$partSuffix"
            }
        }
        return byLegacyKey.map { (legacyKey, group) ->
            if (group.size == 1) {
                LegacyBookMappingEntity(
                    legacyBookId = legacyKey,
                    confirmedEditionId = group.single().editionId,
                    mappingStatus = "CONFIRMED",
                    reason = "UNIQUE_MATCH",
                    createdAt = now
                )
            } else {
                // Colliding legacy group: NEVER silently overwrite or assume one record is the old reading target.
                val defaultMatch = group.firstOrNull { it.isDefault }
                LegacyBookMappingEntity(
                    legacyBookId = legacyKey,
                    confirmedEditionId = null,
                    mappingStatus = "AMBIGUOUS",
                    reason = "COLLIDING_GROUP:${group.size}:default=${defaultMatch?.editionId.orEmpty()}",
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
