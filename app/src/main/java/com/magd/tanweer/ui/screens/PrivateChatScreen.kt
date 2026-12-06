package com.magd.tanweer.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import android.widget.Toast
import com.magd.tanweer.R
import com.magd.tanweer.data.local.CachedPrivateConversationEntity
import com.magd.tanweer.data.local.CachedPrivateMessageEntity
import com.magd.tanweer.data.remote.PrivateChatContact
import com.magd.tanweer.ui.TanweerViewModel
import com.magd.tanweer.ui.theme.CyanAccent
import com.magd.tanweer.ui.theme.GlassBorderSubtle
import com.magd.tanweer.ui.theme.MidnightBackground
import com.magd.tanweer.ui.theme.MidnightSurface
import com.magd.tanweer.ui.theme.TextPrimary
import com.magd.tanweer.ui.theme.TextSecondary
import com.magd.tanweer.ui.theme.tanweerTextSize
import kotlinx.coroutines.flow.flowOf
import java.text.DateFormat
import java.util.Date

@Composable
fun PrivateChatScreen(
    viewModel: TanweerViewModel,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val user by viewModel.currentUser.collectAsStateWithLifecycle()
    val accountId = user?.id.orEmpty()
    var activeConversationId by rememberSaveable(accountId) { mutableStateOf<String?>(null) }
    var activePeerName by rememberSaveable(accountId) { mutableStateOf("") }
    var showContacts by remember { mutableStateOf(false) }
    var contacts by remember { mutableStateOf(emptyList<PrivateChatContact>()) }
    var contactsLoading by remember { mutableStateOf(false) }
    var creatingConversation by remember { mutableStateOf(false) }
    var showArchived by rememberSaveable(accountId) { mutableStateOf(false) }
    var menuExpanded by remember { mutableStateOf(false) }
    var composerText by rememberSaveable(accountId, activeConversationId) { mutableStateOf("") }
    var reportMessageId by remember { mutableStateOf<String?>(null) }
    var reportReason by remember { mutableStateOf("SPAM") }
    var reportDetails by remember { mutableStateOf("") }
    var reporting by remember { mutableStateOf(false) }

    val conversationFlow = remember(accountId, showArchived) {
        if (accountId.isBlank()) flowOf(emptyList())
        else viewModel.repository.privateChat.observeConversations(accountId, showArchived)
    }
    val conversations by conversationFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    val messageFlow = remember(accountId, activeConversationId) {
        if (accountId.isBlank() || activeConversationId.isNullOrBlank()) flowOf(emptyList())
        else viewModel.repository.privateChat.observeMessages(accountId, activeConversationId!!)
    }
    val messages by messageFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    val activeConversation = conversations.firstOrNull { it.id == activeConversationId }

    LaunchedEffect(accountId, showArchived) {
        if (accountId.isNotBlank()) viewModel.refreshPrivateConversations(showArchived)
    }
    LaunchedEffect(activeConversationId, accountId) {
        val id = activeConversationId ?: return@LaunchedEffect
        if (accountId.isNotBlank()) {
            viewModel.syncPrivateMessages(id)
            viewModel.markPrivateConversationRead(id)
        }
    }
    LaunchedEffect(messages.size, activeConversationId) {
        if (activeConversationId != null && messages.isNotEmpty()) {
            viewModel.markPrivateConversationRead(activeConversationId!!)
        }
    }
    BackHandler(enabled = activeConversationId != null || showContacts) {
        when {
            showContacts -> showContacts = false
            activeConversationId != null -> activeConversationId = null
        }
    }

    if (showContacts) {
        PrivateContactsDialog(
            contacts = contacts,
            loading = contactsLoading,
            creating = creatingConversation,
            onDismiss = { showContacts = false },
            onRefresh = {
                contactsLoading = true
                viewModel.loadPrivateChatContacts {
                    contacts = it
                    contactsLoading = false
                }
            },
            onSelect = { contact ->
                creatingConversation = true
                viewModel.createPrivateConversation(contact.userId) { id ->
                    creatingConversation = false
                    if (id == null) {
                        Toast.makeText(context, R.string.private_chat_connection_error, Toast.LENGTH_SHORT).show()
                    } else {
                        activePeerName = contact.fullName
                        activeConversationId = id
                        showContacts = false
                    }
                }
            }
        )
    }

    if (reportMessageId != null) {
        PrivateMessageReportDialog(
            reason = reportReason,
            details = reportDetails,
            sending = reporting,
            onReasonChange = { reportReason = it },
            onDetailsChange = { reportDetails = it },
            onDismiss = { reportMessageId = null },
            onSubmit = {
                val id = reportMessageId ?: return@PrivateMessageReportDialog
                reporting = true
                viewModel.reportPrivateChatMessage(id, reportReason, reportDetails.takeIf { it.isNotBlank() }) { success ->
                    reporting = false
                    if (success) {
                        Toast.makeText(context, R.string.private_chat_report_sent, Toast.LENGTH_SHORT).show()
                        reportMessageId = null
                        reportDetails = ""
                    } else {
                        Toast.makeText(context, R.string.private_chat_connection_error, Toast.LENGTH_SHORT).show()
                    }
                }
            }
        )
    }

    if (activeConversationId == null) {
        PrivateConversationInbox(
            conversations = conversations,
            archived = showArchived,
            onBack = onBack,
            onNewConversation = {
                contactsLoading = true
                showContacts = true
                viewModel.loadPrivateChatContacts {
                    contacts = it
                    contactsLoading = false
                }
            },
            onToggleArchived = {
                showArchived = !showArchived
            },
            onRefresh = { viewModel.refreshPrivateConversations(showArchived) },
            onOpen = { conversation ->
                activePeerName = conversation.peerName
                activeConversationId = conversation.id
            }
        )
    } else {
        PrivateConversationThread(
            accountId = accountId,
            conversationId = activeConversationId!!,
            peerName = activeConversation?.peerName ?: activePeerName,
            conversation = activeConversation,
            archived = showArchived,
            messages = messages,
            composerText = composerText,
            menuExpanded = menuExpanded,
            onComposerChange = { composerText = it },
            onBack = { activeConversationId = null },
            onMenuChange = { menuExpanded = it },
            onSend = {
                val text = composerText
                if (text.isNotBlank()) {
                    composerText = ""
                    viewModel.sendPrivateChatMessage(activeConversationId!!, text) { success ->
                        if (!success) Toast.makeText(context, R.string.private_chat_send_failed, Toast.LENGTH_LONG).show()
                    }
                }
            },
            onRefresh = {
                viewModel.syncPrivateMessages(activeConversationId!!)
                viewModel.markPrivateConversationRead(activeConversationId!!)
            },
            onRetry = { viewModel.syncPrivateMessages(activeConversationId!!) },
            onArchive = {
                viewModel.updatePrivateConversationSettings(activeConversationId!!, archived = !showArchived) { success ->
                    if (success) activeConversationId = null
                    else Toast.makeText(context, R.string.private_chat_connection_error, Toast.LENGTH_SHORT).show()
                }
            },
            onNotifications = { enabled ->
                viewModel.updatePrivateConversationSettings(
                    activeConversationId!!,
                    notificationsEnabled = enabled
                ) { success ->
                    if (!success) Toast.makeText(context, R.string.private_chat_connection_error, Toast.LENGTH_SHORT).show()
                }
            },
            onMute = {
                viewModel.updatePrivateConversationSettings(
                    activeConversationId!!,
                    mutedUntil = System.currentTimeMillis() + 8L * 60L * 60L * 1000L
                ) { success ->
                    if (!success) Toast.makeText(context, R.string.private_chat_connection_error, Toast.LENGTH_SHORT).show()
                }
            },
            onBlock = {
                val targetId = activeConversation?.peerUserId ?: return@PrivateConversationThread
                viewModel.blockPrivateChatUser(targetId) { success ->
                    if (success) {
                        activeConversationId = null
                        Toast.makeText(context, R.string.private_chat_blocked, Toast.LENGTH_SHORT).show()
                    } else Toast.makeText(context, R.string.private_chat_connection_error, Toast.LENGTH_SHORT).show()
                }
            },
            onUnblock = {
                val targetId = activeConversation?.peerUserId ?: return@PrivateConversationThread
                viewModel.unblockPrivateChatUser(targetId) { success ->
                    if (success) viewModel.refreshPrivateConversations(showArchived)
                    else Toast.makeText(context, R.string.private_chat_connection_error, Toast.LENGTH_SHORT).show()
                }
            },
            onReportMessage = { messageId -> reportMessageId = messageId }
        )
    }
}

@Composable
private fun PrivateConversationInbox(
    conversations: List<CachedPrivateConversationEntity>,
    archived: Boolean,
    onBack: () -> Unit,
    onNewConversation: () -> Unit,
    onToggleArchived: () -> Unit,
    onRefresh: () -> Unit,
    onOpen: (CachedPrivateConversationEntity) -> Unit
) {
    Column(
        modifier = Modifier.fillMaxSize().background(MidnightBackground).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack) { Text("?  " + stringResource(R.string.private_chat_back)) }
            Column(modifier = Modifier.weight(1f)) {
                Text(stringResource(R.string.private_chat_title), color = CyanAccent, fontWeight = FontWeight.Bold, fontSize = 20.sp)
                Text(stringResource(R.string.private_chat_subtitle), color = TextSecondary, fontSize = tanweerTextSize(10f))
            }
            TextButton(onClick = onRefresh) { Text(stringResource(R.string.private_chat_refresh)) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            Button(
                onClick = onNewConversation,
                modifier = Modifier.weight(1f),
                colors = ButtonDefaults.buttonColors(containerColor = CyanAccent, contentColor = MidnightBackground)
            ) { Text("?  " + stringResource(R.string.private_chat_new), fontWeight = FontWeight.Bold) }
            TextButton(onClick = onToggleArchived) {
                Text(if (archived) stringResource(R.string.private_chat_unarchive) else stringResource(R.string.private_chat_archive))
            }
        }
        if (conversations.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    stringResource(R.string.private_chat_empty),
                    color = TextSecondary,
                    fontSize = tanweerTextSize(13f)
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(conversations, key = { it.accountId + "_" + it.id }) { conversation ->
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        onClick = { onOpen(conversation) },
                        colors = CardDefaults.cardColors(containerColor = MidnightSurface),
                        border = androidx.compose.foundation.BorderStroke(1.dp, GlassBorderSubtle),
                        shape = RoundedCornerShape(18.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier.size(42.dp).clip(CircleShape).background(CyanAccent.copy(alpha = 0.14f)),
                                contentAlignment = Alignment.Center
                            ) { Text(conversation.peerName.take(1).uppercase(), color = CyanAccent, fontWeight = FontWeight.Bold) }
                            Spacer(Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(conversation.peerName, color = TextPrimary, fontWeight = FontWeight.SemiBold)
                                Text(conversation.lastMessage ?: stringResource(R.string.private_chat_no_messages), color = TextSecondary, fontSize = tanweerTextSize(10f), maxLines = 1)
                            }
                            if (conversation.unreadCount > 0) {
                                Surface(shape = CircleShape, color = CyanAccent) {
                                    Text(
                                        conversation.unreadCount.coerceAtMost(99).toString(),
                                        color = MidnightBackground,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PrivateConversationThread(
    accountId: String,
    conversationId: String,
    peerName: String,
    conversation: CachedPrivateConversationEntity?,
    archived: Boolean,
    messages: List<CachedPrivateMessageEntity>,
    composerText: String,
    menuExpanded: Boolean,
    onComposerChange: (String) -> Unit,
    onBack: () -> Unit,
    onMenuChange: (Boolean) -> Unit,
    onSend: () -> Unit,
    onRefresh: () -> Unit,
    onRetry: () -> Unit,
    onArchive: () -> Unit,
    onNotifications: (Boolean) -> Unit,
    onMute: () -> Unit,
    onBlock: () -> Unit,
    onUnblock: () -> Unit,
    onReportMessage: (String) -> Unit
) {
    val listState = rememberLazyListState()
    val blocked = conversation?.let { it.blockedByMe == 1 || it.blockedByPeer == 1 } ?: false
    LaunchedEffect(messages.size) {
        if (messages.isNotEmpty()) listState.animateScrollToItem(messages.lastIndex)
    }
    Column(
        modifier = Modifier.fillMaxSize().background(MidnightBackground).padding(12.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack) { Text("?") }
            Column(modifier = Modifier.weight(1f)) {
                Text(peerName.ifBlank { stringResource(R.string.private_chat_title) }, color = CyanAccent, fontWeight = FontWeight.Bold)
                if (blocked) Text(stringResource(R.string.private_chat_blocked), color = TextSecondary, fontSize = 10.sp)
            }
            TextButton(onClick = onRefresh) { Text("?") }
            Box {
                TextButton(onClick = { onMenuChange(true) }) { Text("?", fontSize = 22.sp) }
                DropdownMenu(expanded = menuExpanded, onDismissRequest = { onMenuChange(false) }) {
                    DropdownMenuItem(
                        text = { Text(if (archived) stringResource(R.string.private_chat_unarchive) else stringResource(R.string.private_chat_archive)) },
                        onClick = { onMenuChange(false); onArchive() }
                    )
                    DropdownMenuItem(
                        text = { Text(
                            if (conversation?.notificationsEnabled == 1)
                                stringResource(R.string.private_chat_notifications_on)
                            else stringResource(R.string.private_chat_notifications_off)
                        ) },
                        onClick = { onMenuChange(false); onNotifications(conversation?.notificationsEnabled != 1) }
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.private_chat_settings) + " ? 8h") },
                        onClick = { onMenuChange(false); onMute() }
                    )
                    DropdownMenuItem(
                        text = { Text(
                            if (conversation?.blockedByMe == 1)
                                stringResource(R.string.private_chat_unblock)
                            else stringResource(R.string.private_chat_block)
                        ) },
                        onClick = {
                            onMenuChange(false)
                            if (conversation?.blockedByMe == 1) onUnblock() else onBlock()
                        }
                    )
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        LazyColumn(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            state = listState,
            contentPadding = PaddingValues(vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (messages.isEmpty()) {
                item {
                    Box(Modifier.fillMaxWidth().padding(28.dp), contentAlignment = Alignment.Center) {
                        Text(stringResource(R.string.private_chat_no_messages), color = TextSecondary)
                    }
                }
            }
            items(messages, key = { it.accountId + "_" + it.id }) { message ->
                val mine = message.senderId == accountId
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = if (mine) Arrangement.End else Arrangement.Start
                ) {
                    Card(
                        modifier = Modifier
                            .fillMaxWidth(0.86f)
                            .combinedClickable(
                                onClick = {},
                                onLongClick = { if (!mine) onReportMessage(message.id) }
                            ),
                        shape = RoundedCornerShape(16.dp),
                        colors = CardDefaults.cardColors(
                            containerColor = if (mine) CyanAccent.copy(alpha = 0.16f) else MidnightSurface
                        ),
                        border = androidx.compose.foundation.BorderStroke(
                            1.dp,
                            if (mine) CyanAccent.copy(alpha = 0.35f) else GlassBorderSubtle
                        )
                    ) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Text(
                                if (message.deletedAt != null) stringResource(R.string.private_chat_deleted) else message.body,
                                color = TextPrimary,
                                fontSize = tanweerTextSize(12f)
                            )
                            Spacer(Modifier.height(4.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.End,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                if (mine && message.status == "FAILED") {
                                    TextButton(onClick = onRetry, contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp)) {
                                        Text(stringResource(R.string.private_chat_retry), color = Color(0xFFFFB36B), fontSize = 9.sp)
                                    }
                                } else if (mine && message.status == "SENDING") {
                                    Text(stringResource(R.string.private_chat_pending), color = TextSecondary, fontSize = 9.sp)
                                }
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(message.createdAt)),
                                    color = TextSecondary,
                                    fontSize = 9.sp
                                )
                            }
                        }
                    }
                }
            }
        }
        if (!blocked) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = composerText,
                    onValueChange = onComposerChange,
                    modifier = Modifier.weight(1f),
                    placeholder = { Text(stringResource(R.string.private_chat_message_hint)) },
                    shape = RoundedCornerShape(20.dp),
                    maxLines = 4
                )
                Button(
                    onClick = onSend,
                    enabled = composerText.isNotBlank(),
                    shape = CircleShape,
                    contentPadding = PaddingValues(12.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = CyanAccent, contentColor = MidnightBackground)
                ) { Text("?", fontSize = 17.sp) }
            }
        }
    }
}

@Composable
private fun PrivateContactsDialog(
    contacts: List<PrivateChatContact>,
    loading: Boolean,
    creating: Boolean,
    onDismiss: () -> Unit,
    onRefresh: () -> Unit,
    onSelect: (PrivateChatContact) -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.private_chat_new)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (loading || creating) Text(stringResource(R.string.private_chat_loading), color = TextSecondary)
                if (!loading && contacts.isEmpty()) Text(stringResource(R.string.private_chat_no_contacts), color = TextSecondary)
                LazyColumn(modifier = Modifier.height(280.dp)) {
                    items(contacts, key = { it.userId }) { contact ->
                        TextButton(
                            onClick = { onSelect(contact) },
                            enabled = !creating,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.fillMaxWidth()) {
                                Text(contact.fullName, color = TextPrimary)
                                val section = listOfNotNull(
                                    contact.gradeId?.toString(),
                                    contact.sectionId?.takeIf { it.isNotBlank() }
                                ).joinToString(" ? ")
                                if (section.isNotBlank()) Text(section, color = TextSecondary, fontSize = 10.sp)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onRefresh) { Text(stringResource(R.string.private_chat_refresh)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.private_chat_cancel)) } }
    )
}

@Composable
private fun PrivateMessageReportDialog(
    reason: String,
    details: String,
    sending: Boolean,
    onReasonChange: (String) -> Unit,
    onDetailsChange: (String) -> Unit,
    onDismiss: () -> Unit,
    onSubmit: () -> Unit
) {
    val choices = listOf(
        "SPAM" to R.string.private_chat_report_spam,
        "HARASSMENT" to R.string.private_chat_report_harassment,
        "BULLYING" to R.string.private_chat_report_bullying,
        "INAPPROPRIATE_CONTENT" to R.string.private_chat_report_inappropriate,
        "THREATS" to R.string.private_chat_report_threats,
        "OTHER" to R.string.private_chat_report_other
    )
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.private_chat_report_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                choices.forEach { (code, label) ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = reason == code, onClick = { onReasonChange(code) })
                        Text(stringResource(label), color = TextPrimary)
                    }
                }
                OutlinedTextField(
                    value = details,
                    onValueChange = onDetailsChange,
                    label = { Text(stringResource(R.string.private_chat_report_details)) },
                    maxLines = 3
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onSubmit, enabled = !sending) { Text(stringResource(R.string.private_chat_confirm)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !sending) { Text(stringResource(R.string.private_chat_cancel)) }
        }
    )
}
