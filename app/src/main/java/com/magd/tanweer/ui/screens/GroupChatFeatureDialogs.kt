package com.magd.tanweer.ui.screens

import android.widget.Toast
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
import com.magd.tanweer.R
import com.magd.tanweer.data.model.CreateGroupChatPollRequest
import com.magd.tanweer.data.model.GroupChatPollItem
import com.magd.tanweer.ui.TanweerViewModel
import com.magd.tanweer.ui.theme.*
import kotlinx.coroutines.delay

@Composable
fun GroupChatPollsDialog(
    groupId: String,
    viewModel: TanweerViewModel,
    currentUserId: String?,
    canManage: Boolean,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    var polls by remember(groupId) { mutableStateOf(emptyList<GroupChatPollItem>()) }
    var loading by remember(groupId) { mutableStateOf(true) }
    var showCreate by remember(groupId) { mutableStateOf(false) }
    var question by remember(groupId) { mutableStateOf("") }
    var options by remember(groupId) { mutableStateOf(listOf("", "")) }
    var allowMultiple by remember(groupId) { mutableStateOf(false) }
    var hideVoters by remember(groupId) { mutableStateOf(false) }
    var busy by remember(groupId) { mutableStateOf(false) }

    val reload: () -> Unit = {
        loading = true
        viewModel.loadGroupChatPolls(groupId) {
            polls = it
            loading = false
        }
    }

    LaunchedEffect(groupId) {
        reload()
        while (true) {
            delay(15_000)
            reload()
        }
    }

    fun showActionFailure() {
        Toast.makeText(context, R.string.chat_action_failed, Toast.LENGTH_SHORT).show()
    }

    if (!showCreate) {
        AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text(stringResource(R.string.group_chat_polls_title), color = TextPrimary, fontWeight = FontWeight.Bold) },
            text = {
                Column(Modifier.heightIn(max = 500.dp).verticalScroll(rememberScrollState())) {
                    if (loading && polls.isEmpty()) {
                        Box(Modifier.fillMaxWidth().padding(18.dp), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator(color = CyanAccent)
                        }
                    } else if (polls.isEmpty()) {
                        Text(stringResource(R.string.group_chat_polls_empty), color = TextSecondary)
                    }
                    polls.forEach { poll ->
                        Column(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                            Text(poll.question, color = TextPrimary, fontWeight = FontWeight.Bold)
                            if (poll.allowMultiple) Text(stringResource(R.string.group_chat_poll_multiple_hint), color = TextMuted, style = MaterialTheme.typography.labelSmall)
                            poll.options.forEach { option ->
                                val selectedIds = poll.options.filter { it.votedByMe }.map { it.id }.toSet()
                                Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                                    if (poll.allowMultiple) {
                                        Checkbox(
                                            checked = option.votedByMe,
                                            enabled = !poll.isClosed && !busy,
                                            onCheckedChange = { checked ->
                                                val next = if (checked) selectedIds + option.id else selectedIds - option.id
                                                busy = true
                                                viewModel.voteGroupChatPoll(groupId, poll.id, next.toList()) { success ->
                                                    busy = false
                                                    if (success) reload() else showActionFailure()
                                                }
                                            }
                                        )
                                    } else {
                                        RadioButton(
                                            selected = option.votedByMe,
                                            enabled = !poll.isClosed && !busy,
                                            onClick = {
                                                busy = true
                                                viewModel.voteGroupChatPoll(groupId, poll.id, listOf(option.id)) { success ->
                                                    busy = false
                                                    if (success) reload() else showActionFailure()
                                                }
                                            }
                                        )
                                    }
                                    Column(Modifier.weight(1f)) {
                                        Text(option.text, color = TextPrimary)
                                        Text(
                                            buildString {
                                                append(option.voteCount)
                                                append(' ')
                                                append(context.getString(R.string.group_chat_poll_votes))
                                                if (!poll.hideVoters && option.voters.isNotEmpty()) {
                                                    append(" · ")
                                                    append(option.voters.joinToString { it.fullName })
                                                }
                                            },
                                            color = TextMuted,
                                            style = MaterialTheme.typography.labelSmall
                                        )
                                    }
                                }
                            }
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    if (poll.isClosed) stringResource(R.string.group_chat_poll_closed)
                                    else "${poll.totalVotes} ${stringResource(R.string.group_chat_poll_votes)}",
                                    color = if (poll.isClosed) WarmAmber else TextMuted,
                                    style = MaterialTheme.typography.labelSmall
                                )
                                if (!poll.isClosed && (poll.createdBy == currentUserId || canManage)) {
                                    TextButton(enabled = !busy, onClick = {
                                        busy = true
                                        viewModel.closeGroupChatPoll(groupId, poll.id) { success ->
                                            busy = false
                                            if (success) reload() else showActionFailure()
                                        }
                                    }) { Text(stringResource(R.string.group_chat_poll_close)) }
                                }
                            }
                            Divider(color = GlassBorderSubtle)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(enabled = !busy, onClick = { showCreate = true }) { Text(stringResource(R.string.group_chat_poll_create)) }
            },
            dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.chat_group_close)) } }
        )
    } else {
        AlertDialog(
            onDismissRequest = { if (!busy) showCreate = false },
            title = { Text(stringResource(R.string.group_chat_poll_create), color = TextPrimary) },
            text = {
                Column(Modifier.heightIn(max = 500.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = question,
                        onValueChange = { question = it.take(180) },
                        label = { Text(stringResource(R.string.group_chat_poll_question)) },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = false
                    )
                    options.forEachIndexed { index, option ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            OutlinedTextField(
                                value = option,
                                onValueChange = { value -> options = options.toMutableList().also { it[index] = value.take(80) } },
                                label = { Text(stringResource(R.string.group_chat_poll_option_label, index + 1)) },
                                modifier = Modifier.weight(1f),
                                singleLine = true
                            )
                            if (options.size > 2) TextButton(onClick = {
                                options = options.filterIndexed { itemIndex, _ -> itemIndex != index }
                            }) { Text("−", color = RubyRed) }
                        }
                    }
                    TextButton(enabled = options.size < 6, onClick = { options = options + "" }) {
                        Text(stringResource(R.string.group_chat_poll_add_option))
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = allowMultiple, onCheckedChange = { allowMultiple = it })
                        Text(stringResource(R.string.group_chat_poll_allow_multiple), color = TextSecondary)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = hideVoters, onCheckedChange = { hideVoters = it })
                        Text(stringResource(R.string.group_chat_poll_hide_voters), color = TextSecondary)
                    }
                }
            },
            confirmButton = {
                TextButton(enabled = !busy && question.isNotBlank() && options.count { it.isNotBlank() } >= 2, onClick = {
                    val cleanOptions = options.map(String::trim).filter(String::isNotEmpty)
                    busy = true
                    viewModel.createGroupChatPoll(groupId, CreateGroupChatPollRequest(question.trim(), cleanOptions, allowMultiple, hideVoters)) { pollId ->
                        busy = false
                        if (pollId != null) {
                            question = ""
                            options = listOf("", "")
                            allowMultiple = false
                            hideVoters = false
                            showCreate = false
                            reload()
                        } else showActionFailure()
                    }
                }) {
                    if (busy) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                    else Text(stringResource(R.string.group_chat_poll_create))
                }
            },
            dismissButton = {
                TextButton(enabled = !busy, onClick = { showCreate = false }) { Text(stringResource(R.string.homework_study_date_cancel)) }
            }
        )
    }
}