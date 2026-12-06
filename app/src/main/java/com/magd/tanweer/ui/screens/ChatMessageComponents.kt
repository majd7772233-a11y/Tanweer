package com.magd.tanweer.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.magd.tanweer.R
import com.magd.tanweer.data.model.ChatMessageItem
import com.magd.tanweer.data.model.ChatReactionItem
import com.magd.tanweer.ui.components.GlassTextField
import com.magd.tanweer.ui.theme.CyanAccent
import com.magd.tanweer.ui.theme.GlassBorderSubtle
import com.magd.tanweer.ui.theme.GlassSurface
import com.magd.tanweer.ui.theme.TextMuted
import com.magd.tanweer.ui.theme.TextPrimary
import com.magd.tanweer.ui.theme.TextSecondary
import com.magd.tanweer.ui.theme.WarmAmber

@Composable
internal fun ChatReplyPreview(
    message: ChatMessageItem,
    onJump: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .clickable { onJump(message.id) }
            .testTag("chat_reply_target_${message.id}")
            .padding(horizontal = 9.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Text(text = message.senderName, color = CyanAccent, fontWeight = FontWeight.Bold)
        Text(
            text = if (message.deletedAt != null) stringResource(R.string.chat_message_deleted) else message.text,
            color = TextSecondary,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
internal fun ChatMessageContent(
    message: ChatMessageItem,
    bodyColor: Color = TextPrimary,
    bodyFontSize: TextUnit,
    modifier: Modifier = Modifier
) {
    when {
        message.deletedAt != null -> Text(
            text = stringResource(R.string.chat_message_deleted),
            fontSize = (bodyFontSize.value * 12f / 13f).sp,
            color = TextMuted,
            fontStyle = FontStyle.Italic,
            modifier = modifier.fillMaxWidth().padding(top = 2.dp).testTag("chat_message_tombstone_${message.id}")
        )
        message.messageType == "SYSTEM" -> Text(
            text = message.text,
            fontSize = (bodyFontSize.value * 11f / 13f).sp,
            color = WarmAmber,
            textAlign = TextAlign.Center,
            modifier = modifier.fillMaxWidth().padding(vertical = 3.dp).testTag("chat_system_event_${message.id}")
        )
        else -> Column(modifier = modifier.fillMaxWidth()) {
            ChatMarkdownText(
                text = message.text,
                fontSize = bodyFontSize,
                color = bodyColor,
                modifier = Modifier.fillMaxWidth().padding(top = 2.dp)
            )
            if (message.editedAt != null) {
                Text(
                    text = stringResource(R.string.chat_message_edited),
                    fontSize = (bodyFontSize.value * 9f / 13f).sp,
                    color = TextMuted,
                    modifier = Modifier.testTag("chat_message_edited_${message.id}")
                )
            }
        }
    }
}

@Composable
internal fun ChatReactionChips(
    reactions: List<ChatReactionItem>,
    onReactionClick: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    if (reactions.isEmpty()) return
    Row(
        modifier = modifier.fillMaxWidth().padding(top = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        reactions.forEach { reaction ->
            Surface(
                onClick = { onReactionClick(reaction.emoji) },
                shape = RoundedCornerShape(16.dp),
                color = if (reaction.reactedByMe) CyanAccent.copy(alpha = 0.18f) else GlassSurface,
                border = BorderStroke(
                    1.dp,
                    if (reaction.reactedByMe) CyanAccent.copy(alpha = 0.75f) else GlassBorderSubtle
                ),
                modifier = Modifier.testTag("chat_reaction_${reaction.emoji}")
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(reaction.emoji)
                    Spacer(Modifier.width(4.dp))
                    Text(
                        reaction.count.toString(),
                        color = if (reaction.reactedByMe) CyanAccent else TextSecondary,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }
    }
}

@Composable
internal fun ChatPinnedLabel(
    isPinned: Boolean,
    modifier: Modifier = Modifier,
    fontSize: TextUnit = TextUnit.Unspecified
) {
    if (isPinned) {
        Text(
            text = "📌 " + stringResource(R.string.chat_message_pinned_label),
            color = WarmAmber,
            fontWeight = FontWeight.SemiBold,
            fontSize = fontSize,
            modifier = modifier.testTag("chat_message_pinned")
        )
    }
}

@Composable
internal fun ChatEditMessageDialog(
    originalText: String,
    value: String,
    onValueChange: (String) -> Unit,
    onDismiss: () -> Unit,
    onSave: (String) -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.chat_edit_dialog_title)) },
        text = {
            GlassTextField(
                value = value,
                onValueChange = onValueChange,
                label = stringResource(R.string.chat_edit_dialog_title),
                placeholder = stringResource(R.string.chat_markdown_edit),
                singleLine = false,
                minLines = 3,
                maxLines = 6,
                testTag = "chat_edit_input"
            )
        },
        confirmButton = {
            TextButton(
                enabled = value.isNotBlank() && value != originalText,
                onClick = { onSave(value) },
                modifier = Modifier.testTag("chat_edit_save")
            ) { Text(stringResource(R.string.chat_edit_save)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.testTag("chat_edit_cancel")) {
                Text(stringResource(R.string.chat_edit_cancel))
            }
        }
    )
}

@Composable
internal fun ChatDeleteMessageDialog(
    isDeleting: Boolean,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit
) {
    AlertDialog(
        onDismissRequest = { if (!isDeleting) onDismiss() },
        title = { Text(stringResource(R.string.chat_message_delete_title)) },
        text = { Text(stringResource(R.string.chat_message_delete_message)) },
        confirmButton = {
            TextButton(
                enabled = !isDeleting,
                onClick = onConfirm,
                modifier = Modifier.testTag("chat_delete_confirm")
            ) {
                Text(stringResource(if (isDeleting) R.string.chat_message_delete_in_progress else R.string.chat_message_delete_confirm))
            }
        },
        dismissButton = {
            TextButton(
                enabled = !isDeleting,
                onClick = onDismiss,
                modifier = Modifier.testTag("chat_delete_cancel")
            ) { Text(stringResource(R.string.chat_message_delete_cancel)) }
        }
    )
}

@Composable
internal fun ChatReactionPickerDialog(
    onDismiss: () -> Unit,
    onSelect: (String) -> Unit
) {
    val choices = listOf("👍", "❤️", "😂", "😮", "😢", "🙏", "🔥", "✅")
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.chat_reaction_action)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                choices.chunked(4).forEach { rowItems ->
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                        rowItems.forEach { emoji ->
                            TextButton(onClick = { onSelect(emoji) }, modifier = Modifier.testTag("chat_reaction_choice_$emoji")) {
                                Text(emoji)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.chat_group_close)) }
        }
    )
}
