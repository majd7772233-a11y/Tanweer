package com.magd.tanweer.ui.screens

import com.magd.tanweer.data.model.ChatMessageItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatMessageInteractionPolicyTest {
    @Test
    fun editPolicyAllowsOnlyOwnLiveUserMessageWithinFifteenMinutes() {
        val now = 2_000_000_000_000L
        val message = message(timestamp = now - CHAT_MESSAGE_EDIT_WINDOW_MS)
        assertTrue(GroupChatMessageEditPolicy.canEdit(message, "user-1", now))
        assertTrue(GroupChatMessageEditPolicy.canEdit(message.copy(timestamp = now - CHAT_MESSAGE_EDIT_WINDOW_MS + 1), "user-1", now))
        assertFalse(GroupChatMessageEditPolicy.canEdit(message.copy(timestamp = now - CHAT_MESSAGE_EDIT_WINDOW_MS - 1), "user-1", now))
        assertFalse(GroupChatMessageEditPolicy.canEdit(message, "another-user", now))
    }

    @Test
    fun editPolicyRejectsDeletedSystemPendingAndFutureMessages() {
        val now = 2_000_000_000_000L
        val base = message(timestamp = now - 1_000L)
        assertFalse(GroupChatMessageEditPolicy.canEdit(base.copy(deletedAt = now), "user-1", now))
        assertFalse(GroupChatMessageEditPolicy.canEdit(base.copy(messageType = "SYSTEM"), "user-1", now))
        assertFalse(GroupChatMessageEditPolicy.canEdit(base.copy(status = "SENDING"), "user-1", now))
        assertFalse(GroupChatMessageEditPolicy.canEdit(base.copy(timestamp = now + 1), "user-1", now))
        assertFalse(GroupChatMessageEditPolicy.canEdit(base, "", now))
    }

    @Test
    fun draftScopeIsolatedByBothAccountAndGroup() {
        assertEquals("user-1|group-1", chatDraftScopeKey("user-1", "group-1"))
        assertFalse(chatDraftScopeKey("user-1", "group-1") == chatDraftScopeKey("user-2", "group-1"))
        assertFalse(chatDraftScopeKey("user-1", "group-1") == chatDraftScopeKey("user-1", "group-2"))
        assertNull(chatDraftScopeKey("", "group-1"))
        assertNull(chatDraftScopeKey("user-1", " "))
    }

    @Test
    fun replyTargetLookupPreservesTimelineIndicesAndMissingFallback() {
        val ids = listOf("oldest", "middle", "newest")
        assertEquals(0, chatMessageIndex(ids, "oldest"))
        assertEquals(1, chatMessageIndex(ids, "middle"))
        assertEquals(2, chatMessageIndex(ids, "newest"))
        assertEquals(-1, chatMessageIndex(ids, "not-loaded"))
    }

    private fun message(timestamp: Long) = ChatMessageItem(
        id = "message-1",
        groupId = "group-1",
        senderId = "user-1",
        senderName = "Sender",
        senderGradeSection = "10-A",
        text = "Body",
        timestamp = timestamp
    )
}
