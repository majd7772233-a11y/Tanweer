package com.magd.tanweer.ui.screens

import com.magd.tanweer.data.model.ChatMessageItem

internal const val CHAT_MESSAGE_EDIT_WINDOW_MS = 15 * 60 * 1000L

/** Client-side affordance only; the server revalidates owner, membership, and edit deadline. */
internal object GroupChatMessageEditPolicy {
    fun canEdit(message: ChatMessageItem, currentUserId: String?, nowMillis: Long): Boolean {
        if (currentUserId.isNullOrBlank() || message.senderId != currentUserId) return false
        if (message.id.isBlank() || message.groupId.isBlank()) return false
        if (message.messageType != "USER" || message.deletedAt != null) return false
        if (message.status in setOf("SENDING", "FAILED", "QUEUED", "LOCAL")) return false
        if (message.timestamp <= 0L || nowMillis < message.timestamp) return false
        return nowMillis - message.timestamp <= CHAT_MESSAGE_EDIT_WINDOW_MS
    }
}

/** Keeps offline drafts isolated by both authenticated account and group. */
internal fun chatDraftScopeKey(userId: String?, groupId: String?): String? {
    if (userId.isNullOrBlank() || groupId.isNullOrBlank()) return null
    return "$userId|$groupId"
}

internal fun chatMessageIndex(messageIds: List<String>, targetMessageId: String): Int =
    messageIds.indexOf(targetMessageId)
