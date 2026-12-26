package com.magd.tanweer.util

import com.magd.tanweer.R
import com.magd.tanweer.data.model.SchoolHierarchy

data class AuditedBookTitle(
    val displayTitle: String,
    val originalTitle: String,
    val needsReview: Boolean,
    val reviewReason: String?
)

/**
 * Independent title quality auditor for textbook catalog entries.
 * Detects broken, filename-like, or suspicious titles even when the upstream
 * catalog omits `needs_review`, preserves original metadata verbatim, and
 * generates a clear readable fallback title without blocking the library.
 */
object BookTitleQualityAuditor {

    private val fileExtensionPattern = Regex("\\.(pdf|rar|eps|zip|doc|docx|jpg|png)$", RegexOption.IGNORE_CASE)
    private val numericDashOnlyPattern = Regex("^[0-9\\s\\-_.]+$")
    private val repeatedPunctuationPattern = Regex("[._\\-]{3,}")
    private val pageRangePattern = Regex("^p[€\\s._-]*\\d+\\s*-\\s*\\d+$", RegexOption.IGNORE_CASE)
    private val standaloneUnitPattern = Regex("^unit[e]?[\\s._-]*\\d+$", RegexOption.IGNORE_CASE)
    private val suspiciousRawFragments = setOf(
        "cavr", "cover", "introduction", "intro", "eps", "scan", "untitled", "book", "file"
    )

    fun audit(
        rawTitle: String?,
        originalFileName: String?,
        subjectId: String,
        gradeId: Int,
        publicationYear: Int?,
        track: String,
        partNumber: Int?,
        upstreamNeedsReview: Boolean
    ): AuditedBookTitle {
        val original = rawTitle?.trim().orEmpty().ifEmpty { originalFileName?.trim().orEmpty() }
        val reason = detectQualityIssue(original, upstreamNeedsReview)

        if (reason == null && original.isNotBlank()) {
            return AuditedBookTitle(
                displayTitle = original,
                originalTitle = original,
                needsReview = false,
                reviewReason = null
            )
        }

        val fallbackTitle = buildFallbackTitle(
            subjectId = subjectId,
            gradeId = gradeId,
            publicationYear = publicationYear,
            track = track,
            partNumber = partNumber
        )
        return AuditedBookTitle(
            displayTitle = fallbackTitle,
            originalTitle = original,
            needsReview = true,
            reviewReason = reason ?: "MISSING_TITLE"
        )
    }

    private fun detectQualityIssue(raw: String, upstreamNeedsReview: Boolean): String? {
        if (upstreamNeedsReview) return "UPSTREAM_NEEDS_REVIEW"
        if (raw.isBlank()) return "EMPTY_TITLE"
        val trimmed = raw.trim()
        if (trimmed.length < 3) return "TOO_SHORT"
        if (trimmed.startsWith(".")) return "LEADING_DOT"
        if (fileExtensionPattern.containsMatchIn(trimmed)) return "FILE_EXTENSION_IN_TITLE"
        if (numericDashOnlyPattern.matches(trimmed)) return "NUMERIC_ONLY_TITLE"
        if (repeatedPunctuationPattern.containsMatchIn(trimmed)) return "REPEATED_PUNCTUATION"
        if (pageRangePattern.matches(trimmed)) return "PAGE_RANGE_TITLE"
        if (standaloneUnitPattern.matches(trimmed)) return "UNIT_FRAGMENT_TITLE"
        if (trimmed.contains("books viewer", ignoreCase = true) ||
            trimmed.contains("print page", ignoreCase = true)
        ) {
            return "VIEWER_PRINT_TITLE"
        }

        val normalizedWords = trimmed.lowercase()
            .replace(Regex("[^a-z\\u0600-\\u06FF0-9\\s]"), " ")
            .split(Regex("\\s+"))
            .filter { it.isNotBlank() }

        if (normalizedWords.isEmpty()) return "NO_READABLE_WORDS"
        if (normalizedWords.size <= 2 && normalizedWords.any { it in suspiciousRawFragments }) {
            return "SUSPICIOUS_FRAGMENT"
        }
        val letterCount = trimmed.count { it.isLetter() }
        if (letterCount < 2) return "INSUFFICIENT_LETTERS"

        return null
    }

    fun buildFallbackTitle(
        subjectId: String,
        gradeId: Int,
        publicationYear: Int?,
        track: String,
        partNumber: Int?
    ): String {
        val subjectName = SubjectNormalizer.subjectMeta(subjectId).second
        val gradeName = SchoolHierarchy.getGradeName(gradeId)
        val parts = mutableListOf(
            AppLocaleManager.str(R.string.book_title_simple, "كتاب %1\$s", subjectName),
            gradeName
        )
        if (partNumber != null && partNumber > 0) {
            parts.add(
                when (partNumber) {
                    1 -> AppLocaleManager.str(R.string.book_part_1, "الجزء الأول")
                    2 -> AppLocaleManager.str(R.string.book_part_2, "الجزء الثاني")
                    3 -> AppLocaleManager.str(R.string.book_part_3, "الجزء الثالث")
                    else -> AppLocaleManager.str(R.string.book_part_numbered, "الجزء %1\$d", partNumber)
                }
            )
        }
        if (publicationYear != null && publicationYear > 0) {
            parts.add(AppLocaleManager.str(R.string.library_edition_year_label, "الطبعة %1\$d", publicationYear))
        }
        val normalizedTrack = SubjectNormalizer.normalizeTrack(track)
        if (normalizedTrack != "GENERAL") {
            parts.add(SubjectNormalizer.trackDisplayName(normalizedTrack))
        }
        return parts.joinToString(" — ")
    }
}
