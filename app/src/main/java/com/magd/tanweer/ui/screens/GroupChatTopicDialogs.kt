package com.magd.tanweer.ui.screens

import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.magd.tanweer.R
import com.magd.tanweer.data.model.ChatMessageItem
import com.magd.tanweer.data.model.GroupChatTopicItem
import com.magd.tanweer.ui.TanweerViewModel
import com.magd.tanweer.ui.theme.CyanAccent
import com.magd.tanweer.ui.theme.GlassBorderSubtle
import com.magd.tanweer.ui.theme.TextMuted
import com.magd.tanweer.ui.theme.TextPrimary
import com.magd.tanweer.ui.theme.TextSecondary

@Composable
fun GroupChatTopicsDialog(
    groupId: String,
    viewModel: TanweerViewModel,
    onSelectTopic: (GroupChatTopicItem) -> Unit,
    onDismiss: () -> Unit
) {
    val topicsFlow = remember(groupId) { viewModel.repository.observeGroupChatTopics(groupId) }
    val topics by topicsFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    LaunchedEffect(groupId) { viewModel.loadGroupChatTopics(groupId) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.group_chat_topics), color = TextPrimary, fontWeight = FontWeight.Bold) },
        text = {
            Column(Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (topics.isEmpty()) {
                    Text(stringResource(R.string.group_chat_topics_empty), color = TextSecondary)
                }
                topics.forEach { topic ->
                    Surface(
                        modifier = Modifier.fillMaxWidth().clickable { onSelectTopic(topic) },
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.32f),
                        shape = MaterialTheme.shapes.medium,
                        border = androidx.compose.foundation.BorderStroke(1.dp, GlassBorderSubtle)
                    ) {
                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(topic.title, modifier = Modifier.weight(1f), color = TextPrimary, fontWeight = FontWeight.SemiBold)
                                if (topic.closedAt != null) Text(stringResource(R.string.group_chat_topic_closed), color = TextMuted, style = MaterialTheme.typography.labelSmall)
                            }
                            Text(
                                stringResource(R.string.group_chat_topic_reply_count, topic.messageCount),
                                color = CyanAccent,
                                style = MaterialTheme.typography.labelSmall
                            )
                            if (topic.rootText.isNotBlank()) Text(topic.rootText, color = TextSecondary, maxLines = 2)
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.chat_group_close)) } }
    )
}

@Composable
fun GroupChatCreateTopicDialog(
    groupId: String,
    rootMessage: ChatMessageItem,
    viewModel: TanweerViewModel,
    onCreated: (GroupChatTopicItem) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    var title by remember(groupId, rootMessage.id) { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(stringResource(R.string.group_chat_topic_start), color = TextPrimary, fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(rootMessage.text, color = TextSecondary, maxLines = 4)
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it.take(80) },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.group_chat_topic_title)) },
                    singleLine = true
                )
            }
        },
        confirmButton = {
            TextButton(enabled = !busy && title.trim().length in 3..80, onClick = {
                busy = true
                viewModel.createGroupChatTopic(groupId, title, rootMessage.id) { topic ->
                    busy = false
                    if (topic != null) onCreated(topic)
                    else Toast.makeText(context, R.string.chat_action_failed, Toast.LENGTH_SHORT).show()
                }
            }) {
                if (busy) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                else Text(stringResource(R.string.group_chat_topic_create))
            }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = onDismiss) { Text(stringResource(R.string.homework_study_date_cancel)) } }
    )
}

@Composable
fun GroupChatTopicThreadDialog(
    groupId: String,
    topic: GroupChatTopicItem,
    viewModel: TanweerViewModel,
    currentUserId: String?,
    canManage: Boolean,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val messagesFlow = remember(groupId, topic.id) { viewModel.repository.observeGroupChatTopicMessages(groupId, topic.id) }
    val messages by messagesFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    var draft by remember(groupId, topic.id) { mutableStateOf("") }
    var busy by remember(groupId, topic.id) { mutableStateOf(false) }
    var closedAt by remember(groupId, topic.id) { mutableStateOf(topic.closedAt) }

    val threadScrollState = rememberScrollState()
    LaunchedEffect(groupId, topic.id) { viewModel.loadGroupChatTopicMessages(groupId, topic.id) }
    LaunchedEffect(messages.size) { threadScrollState.animateScrollTo(threadScrollState.maxValue) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(topic.title, color = TextPrimary, fontWeight = FontWeight.Bold)
                Text(stringResource(R.string.group_chat_topic_thread), color = TextSecondary, style = MaterialTheme.typography.labelSmall)
            }
        },
        text = {
            Column(Modifier.heightIn(max = 470.dp).verticalScroll(threadScrollState), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Surface(color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.30f), shape = MaterialTheme.shapes.medium) {
                    Column(Modifier.fillMaxWidth().padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(stringResource(R.string.group_chat_topic_root_message), color = CyanAccent, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                        if (topic.rootSenderName.isNotBlank()) Text(topic.rootSenderName, color = TextMuted, style = MaterialTheme.typography.labelSmall)
                        Text(topic.rootText, color = TextPrimary)
                    }
                }
                if (messages.isEmpty()) Text(stringResource(R.string.group_chat_topic_no_replies), color = TextSecondary)
                messages.forEach { message ->
                    Column(
                        Modifier.fillMaxWidth(),
                        horizontalAlignment = if (message.senderId == currentUserId) Alignment.End else Alignment.Start
                    ) {
                        Text(message.senderName, color = CyanAccent, style = MaterialTheme.typography.labelSmall)
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.38f),
                            shape = MaterialTheme.shapes.medium
                        ) {
                            Text(message.text, Modifier.padding(horizontal = 10.dp, vertical = 7.dp), color = TextPrimary)
                        }
                        Text(java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault()).format(java.util.Date(message.timestamp)), color = TextMuted, style = MaterialTheme.typography.labelSmall)
                    }
                }
                if (closedAt == null) {
                    OutlinedTextField(
                        value = draft,
                        onValueChange = { draft = it.take(4000) },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text(stringResource(R.string.group_chat_topic_reply)) },
                        minLines = 2,
                        maxLines = 4
                    )
                    TextButton(
                        enabled = !busy && draft.isNotBlank(),
                        onClick = {
                            val text = draft.trim()
                            busy = true
                            viewModel.sendGroupChatTopicMessage(groupId, topic.id, text) { success ->
                                busy = false
                                if (success) draft = ""
                                else Toast.makeText(context, R.string.chat_action_failed, Toast.LENGTH_SHORT).show()
                            }
                        }
                    ) {
                        if (busy) CircularProgressIndicator(Modifier.size(15.dp), strokeWidth = 2.dp)
                        else Text(stringResource(R.string.group_chat_topic_send))
                    }
                } else {
                    Text(stringResource(R.string.group_chat_topic_closed), color = TextMuted, fontWeight = FontWeight.SemiBold)
                }
            }
        },
        confirmButton = {
            if (closedAt == null && (topic.createdBy == currentUserId || canManage)) {
                TextButton(onClick = {
                    viewModel.closeGroupChatTopic(groupId, topic.id) { success ->
                        if (success) closedAt = System.currentTimeMillis()
                        else Toast.makeText(context, R.string.chat_action_failed, Toast.LENGTH_SHORT).show()
                    }
                }) { Text(stringResource(R.string.group_chat_topic_close)) }
            }
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.chat_group_close)) }
        }
    )
}