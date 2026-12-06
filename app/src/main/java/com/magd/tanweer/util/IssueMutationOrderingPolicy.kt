package com.magd.tanweer.util

/** Serializes question creation, comments and deletion under one issue-level queue key. */
object IssueMutationOrderingPolicy {
    fun entityKey(entityType: String, entityId: String, parentIssueId: String? = null): String? {
        if (entityId.isBlank()) return null
        return when (entityType) {
            "ISSUE_CREATE", "ISSUE_DELETE" -> "ISSUE:$entityId"
            "ISSUE_COMMENT", "ISSUE_COMMENT_CREATE" ->
                parentIssueId?.takeIf { it.isNotBlank() }?.let { "ISSUE:$it" }
                    ?: "ISSUE_COMMENT:$entityId"
            else -> "$entityType:$entityId"
        }
    }
}
