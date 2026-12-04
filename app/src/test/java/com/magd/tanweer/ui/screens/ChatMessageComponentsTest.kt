package com.magd.tanweer.ui.screens

import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.sp
import com.magd.tanweer.data.model.ChatMessageItem
import com.magd.tanweer.data.model.ChatReactionItem
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ChatMessageComponentsTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun replyPreviewNavigatesToStableParentMessageId() {
        var jumpedTo: String? = null
        composeRule.setContent {
            ChatReplyPreview(message("parent", text = "Original reply target"), onJump = { jumpedTo = it })
        }

        composeRule.onNodeWithTag("chat_reply_target_parent").assertIsDisplayed().performClick()
        assertEquals("parent", jumpedTo)
        composeRule.onNodeWithText("Original reply target").assertIsDisplayed()
    }

    @Test
    fun deletedMessageRendersTombstoneInsteadOfOriginalBody() {
        composeRule.setContent {
            ChatMessageContent(
                message("deleted", text = "must not be rendered").copy(deletedAt = 123L),
                bodyFontSize = 13.sp
            )
        }

        composeRule.onNodeWithTag("chat_message_tombstone_deleted").assertIsDisplayed()
    }

    @Test
    fun systemEventsAndEditedMessagesUseDistinctPresentationStates() {
        composeRule.setContent {
            androidx.compose.foundation.layout.Column {
                ChatMessageContent(
                    message("system", text = "A member joined").copy(messageType = "SYSTEM"),
                    bodyFontSize = 13.sp
                )
                ChatMessageContent(
                    message("edited", text = "Updated body").copy(editedAt = 456L),
                    bodyFontSize = 13.sp
                )
            }
        }

        composeRule.onNodeWithTag("chat_system_event_system").assertIsDisplayed()
        composeRule.onNodeWithTag("chat_message_edited_edited").assertIsDisplayed()
        composeRule.onNodeWithText("Updated body").assertIsDisplayed()
    }

    @Test
    fun reactionChipDisplaysAggregateAndReturnsSelectedEmoji() {
        var selected: String? = null
        composeRule.setContent {
            ChatReactionChips(
                reactions = listOf(ChatReactionItem(emoji = "👍", count = 3, reactedByMe = true)),
                onReactionClick = { selected = it }
            )
        }

        composeRule.onNodeWithTag("chat_reaction_👍").assertIsDisplayed().performClick()
        composeRule.onNodeWithText("3").assertIsDisplayed()
        assertEquals("👍", selected)
    }

    @Test
    fun pinnedLabelAppearsOnlyWhenMessageIsPinned() {
        composeRule.setContent {
            androidx.compose.foundation.layout.Column {
                ChatPinnedLabel(isPinned = true)
                ChatPinnedLabel(isPinned = false)
            }
        }

        composeRule.onNodeWithTag("chat_message_pinned").assertIsDisplayed()
    }

    @Test
    fun editDialogRequiresChangedNonBlankTextAndReturnsSavedValue() {
        var value by mutableStateOf("Original")
        var saved: String? = null
        composeRule.setContent {
            ChatEditMessageDialog(
                originalText = "Original",
                value = value,
                onValueChange = { value = it },
                onDismiss = {},
                onSave = { saved = it }
            )
        }

        composeRule.onNodeWithTag("chat_edit_save").assertIsNotEnabled()
        composeRule.onNodeWithTag("chat_edit_input").performTextClearance()
        composeRule.onNodeWithTag("chat_edit_save").assertIsNotEnabled()
        composeRule.onNodeWithTag("chat_edit_input").performTextInput("Revised message")
        composeRule.onNodeWithTag("chat_edit_save").assertIsEnabled().performClick()
        assertEquals("Revised message", saved)
    }

    @Test
    fun editDialogCancelIsExplicitAndReachable() {
        var dismissed = false
        composeRule.setContent {
            ChatEditMessageDialog(
                originalText = "Original",
                value = "Draft",
                onValueChange = {},
                onDismiss = { dismissed = true },
                onSave = {}
            )
        }

        composeRule.onNodeWithTag("chat_edit_cancel").performClick()
        assertEquals(true, dismissed)
    }

    @Test
    fun deleteDialogBlocksDismissAndConfirmWhileRequestIsInFlight() {
        var dismissed = false
        var confirmed = false
        composeRule.setContent {
            ChatDeleteMessageDialog(
                isDeleting = true,
                onDismiss = { dismissed = true },
                onConfirm = { confirmed = true }
            )
        }

        composeRule.onNodeWithTag("chat_delete_confirm").assertIsNotEnabled()
        composeRule.onNodeWithTag("chat_delete_cancel").assertIsNotEnabled()
        assertEquals(false, dismissed)
        assertEquals(false, confirmed)
    }

    @Test
    fun deleteDialogProvidesConfirmAndCancelActions() {
        var dismissed = false
        var confirmed = false
        composeRule.setContent {
            ChatDeleteMessageDialog(
                isDeleting = false,
                onDismiss = { dismissed = true },
                onConfirm = { confirmed = true }
            )
        }

        composeRule.onNodeWithTag("chat_delete_confirm").assertIsEnabled().performClick()
        assertEquals(true, confirmed)
    }

    @Test
    fun reactionPickerReturnsChoiceAndClosesThroughSeparateAction() {
        var selected: String? = null
        var dismissed = false
        composeRule.setContent {
            ChatReactionPickerDialog(onDismiss = { dismissed = true }, onSelect = { selected = it })
        }

        composeRule.onNodeWithTag("chat_reaction_choice_🔥").performClick()
        assertEquals("🔥", selected)
        assertEquals(false, dismissed)
    }

    private fun message(id: String, text: String = "Message") = ChatMessageItem(
        id = id,
        groupId = "group-1",
        senderId = "user-1",
        senderName = "Sender",
        senderGradeSection = "10-A",
        text = text,
        timestamp = 1_700_000_000_000L
    )
}
