package com.magd.tanweer.util

/** Uses immutable user IDs only; display names are never an ownership signal. */
internal object IssueOwnershipPolicy {
    fun isOwner(issueAuthorUserId: String?, currentUserId: String?): Boolean {
        return !issueAuthorUserId.isNullOrBlank() &&
            !currentUserId.isNullOrBlank() &&
            issueAuthorUserId == currentUserId
    }
}
