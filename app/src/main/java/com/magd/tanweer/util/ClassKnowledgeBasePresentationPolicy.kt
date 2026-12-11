package com.magd.tanweer.util

import com.magd.tanweer.R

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
            AppLocaleManager.str(R.string.kb_issue_owner_you, "سألت أنت")
        } else {
            authorName.takeIf { it.isNotBlank() }?.let {
                AppLocaleManager.str(R.string.kb_issue_owner_by, "بواسطة: %1\$s", it)
            } ?: AppLocaleManager.str(R.string.kb_issue_owner_author, "صاحب الاستفسار")
        }
    }

    fun issueStatusLabel(status: String): String = when (status.trim().uppercase()) {
        "OPEN" -> AppLocaleManager.str(R.string.kb_issue_status_open, "مفتوح")
        "IN_DISCUSSION" -> AppLocaleManager.str(R.string.kb_issue_status_in_discussion, "قيد النقاش")
        "SOLVED" -> AppLocaleManager.str(R.string.kb_issue_status_solved, "تم الحل")
        "CLOSED" -> AppLocaleManager.str(R.string.kb_issue_status_closed, "مغلق")
        else -> AppLocaleManager.str(R.string.kb_issue_status_unknown, "حالة غير معروفة")
    }
}
