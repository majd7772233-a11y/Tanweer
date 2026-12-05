package com.magd.tanweer.util

/**
 * Presentation-only rules for subject knowledge-base counters and issue metadata.
 * Values remain hidden until their source has an authoritative snapshot.
 */
object ClassKnowledgeBasePresentationPolicy {
    fun countLabel(count: Int, hasAuthoritativeSnapshot: Boolean): String =
        if (hasAuthoritativeSnapshot) count.coerceAtLeast(0).toString() else "—"

    fun issueOwnerLabel(
        createdByUserId: String,
        currentUserId: String,
        authorName: String
    ): String {
        return if (
            createdByUserId.isNotBlank() &&
            currentUserId.isNotBlank() &&
            createdByUserId == currentUserId
        ) {
            "سألت أنت"
        } else {
            authorName.takeIf { it.isNotBlank() }?.let { "بواسطة: $it" } ?: "صاحب الاستفسار"
        }
    }

    fun issueStatusLabel(status: String): String = when (status.trim().uppercase()) {
        "OPEN" -> "مفتوح"
        "IN_DISCUSSION" -> "قيد النقاش"
        "SOLVED" -> "تم الحل"
        "CLOSED" -> "مغلق"
        else -> "حالة غير معروفة"
    }
}
