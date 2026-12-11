package com.magd.tanweer.ui.screens

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.AddComment
import androidx.compose.material.icons.filled.ChatBubbleOutline
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.magd.tanweer.R
import com.magd.tanweer.data.local.CachedPrivateConversationEntity
import com.magd.tanweer.data.local.CachedPrivateMessageEntity
import com.magd.tanweer.data.remote.PrivateChatContact
import com.magd.tanweer.ui.TanweerViewModel
import com.magd.tanweer.ui.components.CanvasCommunityWaveBackdrop
import com.magd.tanweer.ui.components.CanvasHexMedallion
import com.magd.tanweer.ui.components.ColorfulGlassCard
import com.magd.tanweer.ui.components.EmptyStateGlass
import com.magd.tanweer.ui.components.GlassPill
import com.magd.tanweer.ui.theme.CyanAccent
import com.magd.tanweer.ui.theme.ElectricBlue
import com.magd.tanweer.ui.theme.EmeraldGreen
import com.magd.tanweer.ui.theme.GlassBorderSubtle
import com.magd.tanweer.ui.theme.GlassSurface
import com.magd.tanweer.ui.theme.MidnightBackground
import com.magd.tanweer.ui.theme.MidnightSurface
import com.magd.tanweer.ui.theme.PurpleAccent
import com.magd.tanweer.ui.theme.RubyRed
import com.magd.tanweer.ui.theme.TextOnAccent
import com.magd.tanweer.ui.theme.TextPrimary
import com.magd.tanweer.ui.theme.TextSecondary
import com.magd.tanweer.ui.theme.WarmAmber
import com.magd.tanweer.ui.theme.tanweerTextSize
import java.text.DateFormat
import java.util.Date
import kotlin.math.absoluteValue
import kotlinx.coroutines.flow.flowOf

private val peerPalette = listOf(ElectricBlue, EmeraldGreen, WarmAmber, RubyRed, PurpleAccent, CyanAccent)

private fun peerColor(seed: String): Color {
    val idx = (seed.hashCode().absoluteValue) % peerPalette.size
    return peerPalette[idx]
}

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
            onToggleArchived = { showArchived = !showArchived },
            onRefresh = { viewModel.refreshPrivateConversations(showArchived) },
            onOpen = { conversation ->
                activePeerName = conversation.peerName
                activeConversationId = conversation.id
            }
        )
    } else {
        PrivateConversationThread(
            accountId = accountId,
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
        modifier = Modifier
            .fillMaxSize()
            .background(MidnightBackground)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(22.dp))
                .border(1.dp, PurpleAccent.copy(alpha = 0.45f), RoundedCornerShape(22.dp))
        ) {
            CanvasCommunityWaveBackdrop(
                primaryColor = PurpleAccent,
                secondaryColor = ElectricBlue,
                accentColor = WarmAmber,
                modifier = Modifier.matchParentSize()
            )
            Column(
                modifier = Modifier.fillMaxWidth().padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier.size(48.dp)
                    ) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.private_chat_back),
                            tint = CyanAccent
                        )
                    }
                    CanvasHexMedallion(color = PurpleAccent, modifier = Modifier.size(38.dp)) {
                        Icon(Icons.Default.ChatBubbleOutline, contentDescription = null, tint = PurpleAccent, modifier = Modifier.size(18.dp))
                    }
                    Spacer(Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.private_chat_title),
                            color = TextPrimary,
                            fontWeight = FontWeight.Black,
                            fontSize = tanweerTextSize(18f)
                        )
                        Text(
                            text = stringResource(R.string.private_chat_subtitle),
                            color = TextSecondary,
                            fontSize = tanweerTextSize(11f)
                        )
                    }
                    IconButton(
                        onClick = onRefresh,
                        modifier = Modifier.size(48.dp)
                    ) {
                        Icon(
                            Icons.Default.Refresh,
                            contentDescription = stringResource(R.string.private_chat_refresh),
                            tint = CyanAccent
                        )
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    Button(
                        onClick = onNewConversation,
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minHeight = 48.dp),
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = CyanAccent, contentColor = TextOnAccent)
                    ) {
                        Icon(Icons.Default.AddComment, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.private_chat_new), fontWeight = FontWeight.Bold)
                    }
                    OutlinedButton(
                        onClick = onToggleArchived,
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(1.dp, WarmAmber.copy(alpha = 0.55f))
                    ) {
                        Text(
                            text = if (archived) stringResource(R.string.private_chat_unarchive) else stringResource(R.string.private_chat_archive),
                            color = WarmAmber,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }
        }

        if (conversations.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                EmptyStateGlass(
                    title = stringResource(R.string.private_chat_title),
                    subtitle = stringResource(R.string.private_chat_empty),
                    icon = "💬"
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(conversations, key = { it.accountId + "_" + it.id }) { conversation ->
                    val ringColor = peerColor(conversation.peerUserId.ifBlank { conversation.peerName })
                    ColorfulGlassCard(
                        accentColor = ringColor,
                        modifier = Modifier.fillMaxWidth(),
                        onClick = { onOpen(conversation) },
                        contentPadding = 14.dp
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(44.dp)
                                    .clip(CircleShape)
                                    .background(
                                        Brush.linearGradient(
                                            listOf(ringColor.copy(alpha = 0.28f), PurpleAccent.copy(alpha = 0.16f))
                                        )
                                    )
                                    .border(1.5.dp, ringColor.copy(alpha = 0.7f), CircleShape),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = conversation.peerName.take(1).uppercase(),
                                    color = ringColor,
                                    fontWeight = FontWeight.Black
                                )
                            }
                            Spacer(Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(
                                    text = conversation.peerName,
                                    color = TextPrimary,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = conversation.lastMessage ?: stringResource(R.string.private_chat_no_messages),
                                    color = TextSecondary,
                                    fontSize = tanweerTextSize(11f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            if (conversation.unreadCount > 0) {
                                Surface(shape = CircleShape, color = ringColor) {
                                    Text(
                                        text = conversation.unreadCount.coerceAtMost(99).toString(),
                                        color = TextOnAccent,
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
    val accent = peerColor(conversation?.peerUserId ?: peerName)

    LaunchedEffect(messages.size) {
        if (messages.isNotEmpty()) listState.animateScrollToItem(messages.lastIndex)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MidnightBackground)
            .padding(12.dp)
    ) {
        ColorfulGlassCard(
            accentColor = accent,
            secondaryColor = ElectricBlue,
            modifier = Modifier.fillMaxWidth(),
            contentPadding = 10.dp
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack, modifier = Modifier.size(48.dp)) {
                    Icon(
                        Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = stringResource(R.string.private_chat_back),
                        tint = CyanAccent
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = peerName.ifBlank { stringResource(R.string.private_chat_title) },
                        color = TextPrimary,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (blocked) {
                        Text(stringResource(R.string.private_chat_blocked), color = RubyRed, fontSize = 11.sp)
                    }
                }
                IconButton(onClick = onRefresh, modifier = Modifier.size(48.dp)) {
                    Icon(
                        Icons.Default.Refresh,
                        contentDescription = stringResource(R.string.private_chat_refresh),
                        tint = CyanAccent
                    )
                }
                Box {
                    IconButton(onClick = { onMenuChange(true) }, modifier = Modifier.size(48.dp)) {
                        Icon(
                            Icons.Default.MoreVert,
                            contentDescription = stringResource(R.string.private_chat_settings),
                            tint = CyanAccent
                        )
                    }
                    DropdownMenu(expanded = menuExpanded, onDismissRequest = { onMenuChange(false) }) {
                        DropdownMenuItem(
                            text = { Text(if (archived) stringResource(R.string.private_chat_unarchive) else stringResource(R.string.private_chat_archive)) },
                            onClick = { onMenuChange(false); onArchive() }
                        )
                        DropdownMenuItem(
                            text = {
                                Text(
                                    if (conversation?.notificationsEnabled == 1)
                                        stringResource(R.string.private_chat_notifications_on)
                                    else stringResource(R.string.private_chat_notifications_off)
                                )
                            },
                            onClick = { onMenuChange(false); onNotifications(conversation?.notificationsEnabled != 1) }
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.private_chat_mute_8h)) },
                            onClick = { onMenuChange(false); onMute() }
                        )
                        DropdownMenuItem(
                            text = {
                                Text(
                                    if (conversation?.blockedByMe == 1)
                                        stringResource(R.string.private_chat_unblock)
                                    else stringResource(R.string.private_chat_block),
                                    color = RubyRed
                                )
                            },
                            onClick = {
                                onMenuChange(false)
                                if (conversation?.blockedByMe == 1) onUnblock() else onBlock()
                            }
                        )
                    }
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
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(0.84f)
                            .clip(
                                RoundedCornerShape(
                                    topStart = 18.dp,
                                    topEnd = 18.dp,
                                    bottomStart = if (mine) 18.dp else 4.dp,
                                    bottomEnd = if (mine) 4.dp else 18.dp
                                )
                            )
                            .background(
                                if (mine) {
                                    Brush.linearGradient(
                                        listOf(ElectricBlue.copy(alpha = 0.24f), CyanAccent.copy(alpha = 0.14f))
                                    )
                                } else {
                                    Brush.linearGradient(
                                        listOf(GlassSurface, MidnightSurface)
                                    )
                                }
                            )
                            .border(
                                1.dp,
                                if (mine) CyanAccent.copy(alpha = 0.42f) else accent.copy(alpha = 0.28f),
                                RoundedCornerShape(
                                    topStart = 18.dp,
                                    topEnd = 18.dp,
                                    bottomStart = if (mine) 18.dp else 4.dp,
                                    bottomEnd = if (mine) 4.dp else 18.dp
                                )
                            )
                            .combinedClickable(
                                onClick = {},
                                onLongClick = { if (!mine) onReportMessage(message.id) }
                            )
                            .padding(12.dp)
                    ) {
                        Column {
                            Text(
                                text = if (message.deletedAt != null) stringResource(R.string.private_chat_deleted) else message.body,
                                color = TextPrimary,
                                fontSize = tanweerTextSize(13f)
                            )
                            Spacer(Modifier.height(4.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.End,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                if (mine && message.status == "FAILED") {
                                    TextButton(onClick = onRetry, contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp)) {
                                        Text(stringResource(R.string.private_chat_retry), color = WarmAmber, fontSize = 10.sp)
                                    }
                                } else if (mine && message.status == "SENDING") {
                                    Text(stringResource(R.string.private_chat_pending), color = TextSecondary, fontSize = 10.sp)
                                }
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    text = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(message.createdAt)),
                                    color = TextSecondary,
                                    fontSize = 10.sp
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
                    maxLines = 4,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = CyanAccent,
                        unfocusedBorderColor = GlassBorderSubtle,
                        focusedTextColor = TextPrimary,
                        unfocusedTextColor = TextPrimary,
                        cursorColor = CyanAccent
                    )
                )
                IconButton(
                    onClick = onSend,
                    enabled = composerText.isNotBlank(),
                    modifier = Modifier
                        .size(50.dp)
                        .clip(CircleShape)
                        .background(
                            if (composerText.isNotBlank()) CyanAccent else CyanAccent.copy(alpha = 0.4f)
                        )
                ) {
                    Icon(
                        Icons.AutoMirrored.Filled.Send,
                        contentDescription = stringResource(R.string.private_chats_send),
                        tint = TextOnAccent
                    )
                }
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
                                ).joinToString(" • ")
                                if (section.isNotBlank()) Text(section, color = TextSecondary, fontSize = 10.sp)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onRefresh) { Text(stringResource(R.string.private_chat_refresh)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.private_chat_cancel)) } },
        containerColor = MidnightSurface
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
        },
        containerColor = MidnightSurface
    )
}
