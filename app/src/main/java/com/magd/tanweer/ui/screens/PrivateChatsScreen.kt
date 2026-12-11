package com.magd.tanweer.ui.screens

import android.content.Intent
import android.database.Cursor
import android.net.Uri
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.FileProvider
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.Chat
import androidx.compose.material.icons.filled.Done
import androidx.compose.material.icons.filled.DoneAll
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.NotificationsOff
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Unarchive
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.magd.tanweer.R
import com.magd.tanweer.data.local.CachedPrivateConversationEntity
import com.magd.tanweer.data.local.CachedPrivateMessageEntity
import com.magd.tanweer.data.local.CachedPrivateAttachmentOutboxEntity
import com.magd.tanweer.data.remote.PrivateChatContact
import com.magd.tanweer.data.remote.PrivateChatSearchResult
import com.magd.tanweer.data.remote.ChatSettingsResponse
import com.magd.tanweer.data.remote.UpdateChatSettingsRequest
import com.magd.tanweer.ui.TanweerViewModel
import com.magd.tanweer.ui.components.CanvasCommunityWaveBackdrop
import com.magd.tanweer.ui.components.CanvasHexMedallion
import com.magd.tanweer.ui.components.ColorfulGlassCard
import com.magd.tanweer.ui.components.EmptyStateGlass
import com.magd.tanweer.ui.components.GlassPill
import java.io.ByteArrayOutputStream
import java.io.File
import com.magd.tanweer.ui.theme.*
import kotlin.math.absoluteValue
import kotlinx.coroutines.flow.flowOf
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

private val privatePeerColors = listOf(
    ElectricBlue,
    EmeraldGreen,
    WarmAmber,
    RubyRed,
    PurpleAccent,
    CyanAccent
)

private fun privatePeerAccent(seed: String): Color =
    privatePeerColors[seed.hashCode().absoluteValue % privatePeerColors.size]

private val privateReportReasons = listOf(
    "HARASSMENT" to R.string.private_chats_reason_harassment,
    "BULLYING" to R.string.private_chats_reason_bullying,
    "SPAM" to R.string.private_chats_reason_spam,
    "INAPPROPRIATE_CONTENT" to R.string.private_chats_reason_inappropriate,
    "THREATS" to R.string.private_chats_reason_threats,
    "OTHER" to R.string.private_chats_reason_other
)

@Composable
fun PrivateChatsScreen(viewModel: TanweerViewModel) {
    val context = LocalContext.current
    val currentUser by viewModel.currentUser.collectAsStateWithLifecycle()
    val accountId = currentUser?.id.orEmpty()
    val attachmentUploadProgress by viewModel.privateAttachmentUploadProgress.collectAsStateWithLifecycle()
    val navigationRequest by viewModel.privateChatNavigationRequest.collectAsStateWithLifecycle()
    var archived by rememberSaveable(accountId) { mutableStateOf(false) }
    var selectedId by rememberSaveable(accountId) { mutableStateOf("") }
    var selectedName by rememberSaveable(accountId) { mutableStateOf("") }
    var draft by rememberSaveable(accountId, selectedId) { mutableStateOf("") }
    var contacts by remember { mutableStateOf<List<PrivateChatContact>>(emptyList()) }
    var contactsDialog by remember { mutableStateOf(false) }
    var reportId by remember { mutableStateOf<String?>(null) }
    var reportReason by remember { mutableStateOf("OTHER") }
    var reportDetails by remember { mutableStateOf("") }
    var blockDialog by remember { mutableStateOf(false) }
    var searchQuery by rememberSaveable(accountId) { mutableStateOf("") }
    var searchResults by remember(accountId) { mutableStateOf<List<PrivateChatSearchResult>?>(null) }
    var searchBusy by remember { mutableStateOf(false) }
    var globalSettingsDialog by remember { mutableStateOf(false) }
    var mediaBrowserDialog by remember { mutableStateOf(false) }
    var attachmentDeleteTarget by remember { mutableStateOf<CachedPrivateMessageEntity?>(null) }
    var globalChatSettings by remember(accountId) { mutableStateOf<ChatSettingsResponse?>(null) }
    var globalNotificationsEnabled by remember(accountId) { mutableStateOf(true) }
    var quietHoursEnabled by remember(accountId) { mutableStateOf(false) }
    var quietHoursStartText by remember(accountId) { mutableStateOf("22:00") }
    var quietHoursEndText by remember(accountId) { mutableStateOf("07:00") }
    var quietHoursTimeZone by remember(accountId) { mutableStateOf(TimeZone.getDefault().id) }

    val conversationsFlow = remember(accountId, archived) {
        if (accountId.isBlank()) flowOf<List<CachedPrivateConversationEntity>>(emptyList())
        else viewModel.repository.privateChat.observeConversations(accountId, archived)
    }
    val conversations by conversationsFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    val otherConversationsFlow = remember(accountId, archived) {
        if (accountId.isBlank()) flowOf<List<CachedPrivateConversationEntity>>(emptyList())
        else viewModel.repository.privateChat.observeConversations(accountId, !archived)
    }
    val otherConversations by otherConversationsFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    val conversation = (conversations + otherConversations).firstOrNull { it.id == selectedId }
    val messagesFlow = remember(accountId, selectedId) {
        if (accountId.isBlank() || selectedId.isBlank()) flowOf<List<CachedPrivateMessageEntity>>(emptyList())
        else viewModel.repository.privateChat.observeMessages(accountId, selectedId)
    }
    val messages by messagesFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    val pendingAttachmentsFlow = remember(accountId, selectedId) {
        if (accountId.isBlank() || selectedId.isBlank()) flowOf<List<CachedPrivateAttachmentOutboxEntity>>(emptyList())
        else viewModel.repository.privateChat.observePendingAttachments(accountId, selectedId)
    }
    val pendingAttachments by pendingAttachmentsFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    var retryingAttachments by remember(accountId, selectedId) { mutableStateOf(false) }
    val mediaMessages = messages.filter { it.deletedAt == null && !it.attachmentId.isNullOrBlank() }
    val listState = rememberLazyListState()
    val attachmentPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null && selectedId.isNotBlank()) {
            val mimeType = (context.contentResolver.getType(uri) ?: "").lowercase()
                .let { if (it == "image/jpg") "image/jpeg" else it }
            val fileName = queryPrivateAttachmentName(context, uri)
            val bytes = readPrivateAttachment(context, uri, 1_800_000)
            if (bytes == null || bytes.isEmpty()) {
                Toast.makeText(context, R.string.private_chats_attachment_too_large, Toast.LENGTH_LONG).show()
            } else if (mimeType !in setOf("image/jpeg", "image/png", "image/webp", "image/gif", "application/pdf")) {
                Toast.makeText(context, R.string.private_chats_attachment_type, Toast.LENGTH_LONG).show()
            } else {
                viewModel.sendPrivateChatAttachment(selectedId, fileName, mimeType, bytes) { ok ->
                    Toast.makeText(
                        context,
                        if (ok) R.string.private_chats_attachment_sent else R.string.private_chats_send_failed,
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        }
    }

    fun openAttachment(message: CachedPrivateMessageEntity) {
        val attachmentId = message.attachmentId ?: return
        viewModel.downloadPrivateChatAttachment(attachmentId) { bytes ->
            if (bytes == null) {
                Toast.makeText(context, R.string.private_chats_attachment_download_failed, Toast.LENGTH_LONG).show()
            } else {
                runCatching {
                    val directory = File(context.cacheDir, "private_attachments").apply { mkdirs() }
                    val safeName = (message.attachmentFileName ?: "attachment")
                        .replace(Regex("[\\\\/\\u0000-\\u001f\\u007f<>:\"|?*]"), "_")
                        .take(120).ifBlank { "attachment" }
                    val file = File(directory, safeName)
                    file.writeBytes(bytes)
                    val uri = FileProvider.getUriForFile(context, context.packageName + ".fileprovider", file)
                    val intent = Intent(Intent.ACTION_VIEW).apply {
                        setDataAndType(uri, message.attachmentMimeType ?: "*/*")
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    context.startActivity(Intent.createChooser(intent, context.getString(R.string.private_chats_attachment_open)))
                }.onFailure {
                    Toast.makeText(context, R.string.private_chats_attachment_download_failed, Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    fun toast(resourceId: Int) = Toast.makeText(context, resourceId, Toast.LENGTH_SHORT).show()
    fun openChat(id: String, name: String) {
        selectedId = id
        selectedName = name
        draft = ""
    }

    LaunchedEffect(accountId, archived) {
        if (accountId.isNotBlank()) viewModel.refreshPrivateConversations(archived)
    }
    LaunchedEffect(accountId, navigationRequest?.requestId) {
        val request = navigationRequest ?: return@LaunchedEffect
        if (accountId.isNotBlank()) {
            selectedId = request.conversationId
            selectedName = context.getString(R.string.private_chats_notification_peer)
            draft = ""
            viewModel.consumePrivateChatNavigationRequest(request.requestId)
            viewModel.refreshPrivateConversations(false)
            viewModel.refreshPrivateConversations(true)
        }
    }
    LaunchedEffect(accountId, selectedId) {
        if (accountId.isNotBlank() && selectedId.isNotBlank()) {
            viewModel.syncPrivateMessages(selectedId)
            viewModel.markPrivateConversationRead(selectedId)
        }
    }
    LaunchedEffect(messages.size, selectedId) {
        if (selectedId.isNotBlank() && messages.isNotEmpty()) listState.animateScrollToItem(messages.lastIndex)
    }
    BackHandler(enabled = selectedId.isNotBlank()) {
        selectedId = ""
        draft = ""
    }

    Column(
        modifier = Modifier.fillMaxSize().background(MidnightBackground).imePadding().padding(horizontal = 14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (selectedId.isNotBlank()) {
            val threadAccent = privatePeerAccent(conversation?.peerUserId ?: selectedName)
            ColorfulGlassCard(
                accentColor = threadAccent,
                secondaryColor = ElectricBlue,
                modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                contentPadding = 8.dp
            ) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { selectedId = ""; draft = ""; viewModel.refreshPrivateConversations(archived) }) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.private_chat_back),
                            tint = CyanAccent
                        )
                    }
                    Column(Modifier.weight(1f)) {
                        Text(conversation?.peerName ?: selectedName, color = TextPrimary, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            stringResource(
                                when {
                                    conversation?.blockedByMe == 1 -> R.string.private_chats_you_blocked
                                    conversation?.blockedByPeer == 1 -> R.string.private_chats_blocked_by_peer
                                    else -> R.string.private_chats_private_hint
                                }
                            ),
                            color = if (conversation?.blockedByMe == 1 || conversation?.blockedByPeer == 1) RubyRed else TextSecondary,
                            fontSize = 11.sp
                        )
                    }
                    IconButton(onClick = { viewModel.syncPrivateMessages(selectedId); viewModel.refreshPrivateConversations(archived) }) {
                        Icon(Icons.Default.Refresh, contentDescription = stringResource(R.string.private_chats_refresh), tint = CyanAccent)
                    }
                IconButton(onClick = { mediaBrowserDialog = true }) {
                    Icon(Icons.Default.PhotoLibrary, contentDescription = stringResource(R.string.private_chats_media), tint = CyanAccent)
                }
                IconButton(onClick = {
                    val item = conversation ?: return@IconButton
                    viewModel.updatePrivateConversationSettings(selectedId, notificationsEnabled = item.notificationsEnabled == 0) { ok ->
                        toast(if (ok) R.string.private_chats_saved else R.string.private_chats_action_failed)
                        if (ok) viewModel.refreshPrivateConversations(archived)
                    }
                }) {
                    Icon(
                        if (conversation?.notificationsEnabled == 0) Icons.Default.NotificationsOff else Icons.Default.Notifications,
                        contentDescription = stringResource(R.string.private_chats_notifications),
                        tint = CyanAccent
                    )
                }
                TextButton(onClick = {
                    val item = conversation ?: return@TextButton
                    val muted = (item.mutedUntil ?: 0L) > System.currentTimeMillis()
                    viewModel.updatePrivateConversationSettings(
                        selectedId,
                        mutedUntil = if (muted) null else System.currentTimeMillis() + 60L * 60L * 1000L,
                        clearMute = muted
                    ) { ok ->
                        toast(if (ok) R.string.private_chats_saved else R.string.private_chats_action_failed)
                        if (ok) viewModel.refreshPrivateConversations(archived)
                    }
                }, contentPadding = PaddingValues(horizontal = 4.dp)) {
                    Text(
                        stringResource(
                            if ((conversation?.mutedUntil ?: 0L) > System.currentTimeMillis())
                                R.string.private_chats_unmute else R.string.private_chats_mute
                        ),
                        color = TextSecondary,
                        fontSize = 10.sp
                    )
                }
                IconButton(onClick = { blockDialog = true }) {
                    Icon(Icons.Default.Block, contentDescription = stringResource(R.string.private_chats_block), tint = WarmAmber)
                }
                IconButton(onClick = {
                    val item = conversation ?: return@IconButton
                    viewModel.updatePrivateConversationSettings(selectedId, archived = item.archivedAt == null) { ok ->
                        toast(if (ok) R.string.private_chats_saved else R.string.private_chats_action_failed)
                        if (ok) {
                            viewModel.refreshPrivateConversations(archived)
                            selectedId = ""
                        }
                    }
                }) {
                    Icon(
                        if (conversation?.archivedAt == null) Icons.Default.Archive else Icons.Default.Unarchive,
                        contentDescription = stringResource(R.string.private_chats_archive),
                        tint = CyanAccent
                    )
                }
            }
            }
            HorizontalDivider(color = GlassBorder)
            if (conversation?.blockedByPeer == 1) {
                Text(stringResource(R.string.private_chats_blocked_by_peer), color = WarmAmber, modifier = Modifier.padding(vertical = 6.dp))
            } else if (conversation?.blockedByMe == 1) {
                Text(stringResource(R.string.private_chats_you_blocked), color = WarmAmber, modifier = Modifier.padding(vertical = 6.dp))
            }
            if (messages.isEmpty()) {
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Text(stringResource(R.string.private_chats_no_messages), color = TextSecondary)
                }
            } else {
                LazyColumn(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    state = listState,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(vertical = 12.dp)
                ) {
                    items(messages, key = { it.id }) { message ->
                        PrivateMessageBubble(
                            message = message,
                            currentUserId = accountId,
                            onReport = {
                                reportId = message.id
                                reportReason = "OTHER"
                                reportDetails = ""
                            },
                            onRetry = { viewModel.syncPrivateMessages(selectedId) },
                            onOpenAttachment = { openAttachment(message) }
                        )
                    }
                }
            }
            attachmentUploadProgress?.let { progress ->
                val percent = (progress.coerceIn(0f, 1f) * 100f).toInt()
                Column(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    LinearProgressIndicator(progress = { progress.coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
                    Text(
                        stringResource(R.string.private_chats_attachment_upload_progress, percent),
                        color = TextSecondary,
                        fontSize = 10.sp
                    )
                }
            }
            if (pendingAttachments.isNotEmpty()) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            stringResource(R.string.private_chats_attachment_pending_count, pendingAttachments.size),
                            color = WarmAmber, fontSize = 11.sp, fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            pendingAttachments.joinToString { it.fileName }.take(120),
                            color = TextMuted, fontSize = 10.sp, maxLines = 1, overflow = TextOverflow.Ellipsis
                        )
                    }
                    TextButton(
                        enabled = !retryingAttachments && attachmentUploadProgress == null,
                        onClick = {
                            retryingAttachments = true
                            viewModel.retryPrivateChatAttachments(selectedId) { count ->
                                retryingAttachments = false
                                Toast.makeText(
                                    context,
                                    context.getString(R.string.private_chats_attachment_retry_done, count),
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        }
                    ) {
                        Text(
                            stringResource(if (retryingAttachments) R.string.private_chats_searching else R.string.private_chats_attachment_retry),
                            color = CyanAccent, fontSize = 11.sp
                        )
                    }
                }
            }
            Row(Modifier.fillMaxWidth().padding(bottom = 6.dp), verticalAlignment = Alignment.Bottom) {
                IconButton(
                    onClick = { attachmentPicker.launch(arrayOf("image/*", "application/pdf")) },
                    enabled = conversation?.blockedByMe != 1 &&
                        conversation?.blockedByPeer != 1 && attachmentUploadProgress == null
                ) {
                    Icon(
                        Icons.Default.AttachFile,
                        contentDescription = stringResource(R.string.private_chats_attach),
                        tint = CyanAccent
                    )
                }
                OutlinedTextField(
                    value = draft,
                    onValueChange = { if (it.codePointCount(0, it.length) <= 4000) draft = it },
                    modifier = Modifier.weight(1f),
                    placeholder = { Text(stringResource(R.string.private_chats_message_hint), color = TextMuted) },
                    minLines = 1,
                    maxLines = 5,
                    shape = RoundedCornerShape(18.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = CyanAccent, unfocusedBorderColor = GlassBorder,
                        focusedTextColor = TextPrimary, unfocusedTextColor = TextPrimary, cursorColor = CyanAccent
                    ),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(onSend = {
                        val body = draft.trim()
                        if (body.isNotEmpty() && conversation?.blockedByMe != 1 && conversation?.blockedByPeer != 1) {
                            viewModel.sendPrivateChatMessage(selectedId, body) { ok ->
                                if (ok) draft = "" else toast(R.string.private_chats_send_failed)
                            }
                        }
                    })
                )
                Spacer(Modifier.width(8.dp))
                IconButton(
                    onClick = {
                        val body = draft.trim()
                        if (body.isNotEmpty() && conversation?.blockedByMe != 1 && conversation?.blockedByPeer != 1) {
                            viewModel.sendPrivateChatMessage(selectedId, body) { ok ->
                                if (ok) draft = "" else toast(R.string.private_chats_send_failed)
                            }
                        }
                    },
                    modifier = Modifier.size(52.dp).clip(CircleShape).background(CyanAccent)
                ) {
                    Icon(Icons.AutoMirrored.Filled.Send, contentDescription = stringResource(R.string.private_chats_send), tint = TextOnAccent)
                }
            }
        } else {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 6.dp)
                    .clip(RoundedCornerShape(22.dp))
                    .border(1.dp, PurpleAccent.copy(alpha = 0.45f), RoundedCornerShape(22.dp))
            ) {
                CanvasCommunityWaveBackdrop(
                    primaryColor = PurpleAccent,
                    secondaryColor = ElectricBlue,
                    accentColor = EmeraldGreen,
                    modifier = Modifier.matchParentSize()
                )
                Column(
                    modifier = Modifier.fillMaxWidth().padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        CanvasHexMedallion(color = PurpleAccent, modifier = Modifier.size(40.dp)) {
                            Icon(Icons.Default.Chat, contentDescription = null, tint = PurpleAccent, modifier = Modifier.size(19.dp))
                        }
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                stringResource(R.string.private_chats_title),
                                color = TextPrimary,
                                fontWeight = FontWeight.Black,
                                fontSize = tanweerTextSize(19f)
                            )
                            Text(
                                stringResource(R.string.private_chats_subtitle),
                                color = TextSecondary,
                                fontSize = tanweerTextSize(11f)
                            )
                        }
                        IconButton(onClick = { viewModel.refreshPrivateConversations(archived) }) {
                            Icon(Icons.Default.Refresh, contentDescription = stringResource(R.string.private_chats_refresh), tint = CyanAccent)
                        }
                        IconButton(onClick = {
                            viewModel.loadChatSettings { settings ->
                                if (settings == null) {
                                    toast(R.string.private_chats_settings_load_failed)
                                } else {
                                    globalChatSettings = settings
                                    globalNotificationsEnabled = settings.notificationsEnabled
                                    quietHoursEnabled = settings.quietHoursEnabled
                                    quietHoursStartText = formatQuietMinute(settings.quietHoursStartMinute)
                                    quietHoursEndText = formatQuietMinute(settings.quietHoursEndMinute)
                                    quietHoursTimeZone = if (settings.settingsConfigured) {
                                        settings.timeZone
                                    } else {
                                        TimeZone.getDefault().id
                                    }
                                    globalSettingsDialog = true
                                }
                            }
                        }) {
                            Icon(Icons.Default.Schedule, contentDescription = stringResource(R.string.private_chats_quiet_hours), tint = WarmAmber)
                        }
                        IconButton(onClick = {
                            contacts = emptyList()
                            contactsDialog = true
                            viewModel.loadPrivateChatContacts { contacts = it }
                        }) {
                            Icon(Icons.Default.PersonAdd, contentDescription = stringResource(R.string.private_chats_new), tint = EmeraldGreen)
                        }
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(MidnightSurface.copy(alpha = 0.8f))
                            .border(1.dp, GlassBorderSubtle, RoundedCornerShape(14.dp))
                            .padding(4.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = 40.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(if (!archived) ElectricBlue else Color.Transparent)
                                .clickable { archived = false; selectedId = ""; searchResults = null },
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                stringResource(R.string.private_chats_active),
                                color = if (!archived) Color.White else TextSecondary,
                                fontWeight = if (!archived) FontWeight.Bold else FontWeight.Medium,
                                fontSize = tanweerTextSize(12f)
                            )
                        }
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = 40.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(if (archived) PurpleAccent else Color.Transparent)
                                .clickable { archived = true; selectedId = ""; searchResults = null },
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                stringResource(R.string.private_chats_archived),
                                color = if (archived) Color.White else TextSecondary,
                                fontWeight = if (archived) FontWeight.Bold else FontWeight.Medium,
                                fontSize = tanweerTextSize(12f)
                            )
                        }
                    }
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it.take(80); searchResults = null },
                    modifier = Modifier.weight(1f),
                    singleLine = true,
                    shape = RoundedCornerShape(16.dp),
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, tint = CyanAccent) },
                    placeholder = { Text(stringResource(R.string.private_chats_search_hint), color = TextMuted) },
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedContainerColor = MidnightSurface,
                        unfocusedContainerColor = GlassSurfaceLight,
                        focusedBorderColor = CyanAccent,
                        unfocusedBorderColor = GlassBorderSubtle,
                        focusedTextColor = TextPrimary,
                        unfocusedTextColor = TextPrimary,
                        cursorColor = CyanAccent
                    )
                )
                Button(
                    enabled = searchQuery.trim().codePointCount(0, searchQuery.trim().length) in 2..80 && !searchBusy,
                    onClick = {
                        searchBusy = true
                        viewModel.searchPrivateChatMessages(searchQuery) { results ->
                            searchResults = results
                            searchBusy = false
                        }
                    },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = CyanAccent, contentColor = TextOnAccent)
                ) {
                    Text(
                        stringResource(if (searchBusy) R.string.private_chats_searching else R.string.private_chats_search),
                        fontWeight = FontWeight.Bold
                    )
                }
            }
            if (searchResults != null) {
                if (searchResults!!.isEmpty()) {
                    Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                        Text(stringResource(R.string.private_chats_search_empty), color = TextSecondary)
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        contentPadding = PaddingValues(bottom = 18.dp)
                    ) {
                        items(searchResults!!, key = { it.id }) { result ->
                            Card(
                                modifier = Modifier.fillMaxWidth().clickable {
                                    openChat(result.conversationId, result.peerName)
                                },
                                shape = RoundedCornerShape(16.dp),
                                colors = CardDefaults.cardColors(containerColor = MidnightSurface.copy(alpha = 0.82f)),
                                border = androidx.compose.foundation.BorderStroke(1.dp, GlassBorder)
                            ) {
                                Column(Modifier.fillMaxWidth().padding(13.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text(result.peerName, color = CyanAccent, fontWeight = FontWeight.SemiBold)
                                    Text(result.body, color = TextPrimary, fontSize = 13.sp, maxLines = 3, overflow = TextOverflow.Ellipsis)
                                    Text(
                                        SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(result.createdAt)),
                                        color = TextMuted, fontSize = 10.sp
                                    )
                                }
                            }
                        }
                    }
                }
            } else if (conversations.isEmpty()) {
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    EmptyStateGlass(
                        title = stringResource(R.string.private_chats_title),
                        subtitle = stringResource(R.string.private_chats_empty),
                        icon = "💌",
                        actionButtonText = stringResource(R.string.private_chats_start),
                        onActionClick = {
                            contactsDialog = true
                            viewModel.loadPrivateChatContacts { contacts = it }
                        }
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(bottom = 18.dp)
                ) {
                    items(conversations, key = { it.id }) { item ->
                        PrivateConversationCard(
                            item,
                            onClick = { openChat(item.id, item.peerName) },
                            onMarkUnread = {
                                viewModel.markPrivateConversationUnread(item.id) { ok ->
                                    toast(if (ok) R.string.private_chats_marked_unread else R.string.private_chats_action_failed)
                                    if (ok) viewModel.refreshPrivateConversations(archived)
                                }
                            }
                        )
                    }
                }
            }
        }
    }

    if (contactsDialog) {
        AlertDialog(
            onDismissRequest = { contactsDialog = false },
            title = { Text(stringResource(R.string.private_chats_contacts_title), color = TextPrimary) },
            text = {
                if (contacts.isEmpty()) Text(stringResource(R.string.private_chats_contacts_empty), color = TextSecondary)
                else LazyColumn(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    items(contacts, key = { it.userId }) { contact ->
                        TextButton(
                            onClick = {
                                contactsDialog = false
                                viewModel.createPrivateConversation(contact.userId) { id ->
                                    if (id == null) toast(R.string.private_chats_action_failed)
                                    else {
                                        openChat(id, contact.fullName)
                                        viewModel.refreshPrivateConversations(false)
                                    }
                                }
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(Modifier.fillMaxWidth()) {
                                Text(contact.fullName, color = TextPrimary, fontWeight = FontWeight.SemiBold)
                                Text(
                                    listOfNotNull(
                                        contact.gradeId?.let { grade -> stringResource(R.string.private_chats_grade, grade) },
                                        contact.sectionId?.takeIf(String::isNotBlank)?.let { section -> stringResource(R.string.private_chats_section, section) }
                                    ).joinToString(" • "),
                                    color = TextSecondary, fontSize = 11.sp
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { contactsDialog = false }) { Text(stringResource(R.string.private_chats_close)) } }
        )
    }

    if (reportId != null) {
        AlertDialog(
            onDismissRequest = { reportId = null },
            title = { Text(stringResource(R.string.private_chats_report_title), color = TextPrimary) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    privateReportReasons.forEach { (code, labelId) ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(selected = reportReason == code, onClick = { reportReason = code })
                            Text(stringResource(labelId), color = TextPrimary, modifier = Modifier.clickable { reportReason = code })
                        }
                    }
                    OutlinedTextField(
                        value = reportDetails,
                        onValueChange = { if (it.codePointCount(0, it.length) <= 500) reportDetails = it },
                        label = { Text(stringResource(R.string.private_chats_report_details)) },
                        maxLines = 3
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val id = reportId ?: return@TextButton
                    viewModel.reportPrivateChatMessage(id, reportReason, reportDetails) { ok ->
                        toast(if (ok) R.string.private_chats_reported else R.string.private_chats_action_failed)
                    }
                    reportId = null
                }) { Text(stringResource(R.string.private_chats_report_submit), color = CyanAccent) }
            },
            dismissButton = { TextButton(onClick = { reportId = null }) { Text(stringResource(R.string.private_chats_cancel)) } }
        )
    }

    if (globalSettingsDialog) {
        AlertDialog(
            onDismissRequest = { globalSettingsDialog = false },
            title = {
                Text(stringResource(R.string.private_chats_quiet_hours_title), color = TextPrimary)
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(stringResource(R.string.private_chats_account_notifications), color = TextPrimary, modifier = Modifier.weight(1f))
                        Switch(
                            checked = globalNotificationsEnabled,
                            onCheckedChange = { globalNotificationsEnabled = it }
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(stringResource(R.string.private_chats_quiet_hours_enabled), color = TextPrimary, modifier = Modifier.weight(1f))
                        Switch(
                            checked = quietHoursEnabled,
                            onCheckedChange = { quietHoursEnabled = it }
                        )
                    }
                    if (quietHoursEnabled) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(
                                value = quietHoursStartText,
                                onValueChange = { value ->
                                    if (value.length <= 5 && value.all { it.isDigit() || it == ':' }) quietHoursStartText = value
                                },
                                modifier = Modifier.weight(1f),
                                label = { Text(stringResource(R.string.private_chats_quiet_start)) },
                                singleLine = true,
                                placeholder = { Text("22:00") }
                            )
                            OutlinedTextField(
                                value = quietHoursEndText,
                                onValueChange = { value ->
                                    if (value.length <= 5 && value.all { it.isDigit() || it == ':' }) quietHoursEndText = value
                                },
                                modifier = Modifier.weight(1f),
                                label = { Text(stringResource(R.string.private_chats_quiet_end)) },
                                singleLine = true,
                                placeholder = { Text("07:00") }
                            )
                        }
                    }
                    Text(
                        stringResource(R.string.private_chats_quiet_zone, quietHoursTimeZone),
                        color = TextSecondary,
                        fontSize = 11.sp
                    )
                    Text(
                        stringResource(R.string.private_chats_quiet_explanation),
                        color = TextMuted,
                        fontSize = 11.sp
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val startMinute = parseQuietMinute(quietHoursStartText)
                    val endMinute = parseQuietMinute(quietHoursEndText)
                    if (startMinute == null || endMinute == null || startMinute == endMinute) {
                        toast(R.string.private_chats_quiet_time_invalid)
                    } else {
                        viewModel.updateGlobalChatSettings(
                            UpdateChatSettingsRequest(
                                readReceiptsEnabled = globalChatSettings?.readReceiptsEnabled ?: true,
                                notificationsEnabled = globalNotificationsEnabled,
                                quietHoursEnabled = quietHoursEnabled,
                                quietHoursStartMinute = startMinute,
                                quietHoursEndMinute = endMinute,
                                timeZone = quietHoursTimeZone
                            )
                        ) { ok ->
                            toast(if (ok) R.string.private_chats_saved else R.string.private_chats_action_failed)
                            if (ok) globalSettingsDialog = false
                        }
                    }
                }) {
                    Text(stringResource(R.string.private_chats_save), color = CyanAccent)
                }
            },
            dismissButton = {
                TextButton(onClick = { globalSettingsDialog = false }) {
                    Text(stringResource(R.string.private_chats_cancel))
                }
            }
        )
    }

    if (attachmentDeleteTarget != null) {
        val target = attachmentDeleteTarget
        AlertDialog(
            onDismissRequest = { attachmentDeleteTarget = null },
            title = { Text(stringResource(R.string.private_chats_attachment_delete_title), color = TextPrimary) },
            text = { Text(stringResource(R.string.private_chats_attachment_delete_confirm), color = TextSecondary) },
            confirmButton = {
                TextButton(onClick = {
                    val attachmentId = target?.attachmentId
                    if (attachmentId.isNullOrBlank()) {
                        attachmentDeleteTarget = null
                    } else {
                        viewModel.deletePrivateChatAttachment(selectedId, attachmentId) { ok ->
                            toast(if (ok) R.string.private_chats_attachment_deleted else R.string.private_chats_action_failed)
                            if (ok) viewModel.syncPrivateMessages(selectedId)
                        }
                        attachmentDeleteTarget = null
                    }
                }) {
                    Text(stringResource(R.string.private_chats_attachment_delete), color = WarmAmber)
                }
            },
            dismissButton = {
                TextButton(onClick = { attachmentDeleteTarget = null }) {
                    Text(stringResource(R.string.private_chats_cancel))
                }
            }
        )
    }

    if (mediaBrowserDialog) {
        AlertDialog(
            onDismissRequest = { mediaBrowserDialog = false },
            title = { Text(stringResource(R.string.private_chats_media_title), color = TextPrimary) },
            text = {
                if (mediaMessages.isEmpty()) {
                    Text(stringResource(R.string.private_chats_media_empty), color = TextSecondary)
                } else {
                    LazyColumn(
                        modifier = Modifier.heightIn(max = 360.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(mediaMessages, key = { it.id }) { item ->
                            Row(
                                modifier = Modifier.fillMaxWidth().clickable { openAttachment(item) }.padding(vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    if (item.attachmentMimeType == "application/pdf") Icons.Default.PictureAsPdf else Icons.Default.Image,
                                    contentDescription = null,
                                    tint = CyanAccent
                                )
                                Spacer(Modifier.width(10.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        item.attachmentFileName ?: stringResource(R.string.private_chats_attachment_open),
                                        color = TextPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        item.attachmentMimeType.orEmpty(),
                                        color = TextMuted, fontSize = 10.sp
                                    )
                                }
                                if (item.senderId == accountId) {
                                    TextButton(onClick = { attachmentDeleteTarget = item }) {
                                        Text(stringResource(R.string.private_chats_attachment_delete), color = WarmAmber)
                                    }
                                }
                                TextButton(onClick = { openAttachment(item) }) {
                                    Text(stringResource(R.string.private_chats_attachment_open), color = CyanAccent)
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { mediaBrowserDialog = false }) {
                    Text(stringResource(R.string.private_chats_close))
                }
            }
        )
    }

    if (blockDialog && conversation != null) {
        val blocked = conversation.blockedByMe == 1
        AlertDialog(
            onDismissRequest = { blockDialog = false },
            title = { Text(stringResource(if (blocked) R.string.private_chats_unblock else R.string.private_chats_block), color = TextPrimary) },
            text = {
                Text(
                    stringResource(if (blocked) R.string.private_chats_confirm_unblock else R.string.private_chats_confirm_block, conversation.peerName),
                    color = TextSecondary
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val target = conversation.peerUserId
                    if (blocked) viewModel.unblockPrivateChatUser(target) { ok ->
                        toast(if (ok) R.string.private_chats_saved else R.string.private_chats_action_failed)
                        if (ok) viewModel.refreshPrivateConversations(archived)
                    } else viewModel.blockPrivateChatUser(target) { ok ->
                        toast(if (ok) R.string.private_chats_saved else R.string.private_chats_action_failed)
                        if (ok) viewModel.refreshPrivateConversations(archived)
                    }
                    blockDialog = false
                }) { Text(stringResource(R.string.private_chats_confirm), color = CyanAccent) }
            },
            dismissButton = { TextButton(onClick = { blockDialog = false }) { Text(stringResource(R.string.private_chats_cancel)) } }
        )
    }
}

@Composable
private fun PrivateConversationCard(
    item: CachedPrivateConversationEntity,
    onClick: () -> Unit,
    onMarkUnread: () -> Unit
) {
    val ringColor = privatePeerAccent(item.peerUserId.ifBlank { item.peerName })
    ColorfulGlassCard(
        accentColor = ringColor,
        secondaryColor = PurpleAccent,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("private-conversation-" + item.id),
        onClick = onClick,
        contentPadding = 14.dp
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier
                    .size(46.dp)
                    .clip(CircleShape)
                    .background(Brush.linearGradient(listOf(ringColor.copy(alpha = 0.28f), PurpleAccent.copy(alpha = 0.25f))))
                    .border(1.5.dp, ringColor.copy(alpha = 0.72f), CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    item.peerName.firstOrNull()?.uppercase() ?: "•",
                    color = ringColor,
                    fontWeight = FontWeight.Black,
                    fontSize = 16.sp
                )
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(item.peerName, color = TextPrimary, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(item.lastMessage ?: stringResource(R.string.private_chats_no_messages), color = TextSecondary, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Text(item.lastMessageAt?.let { SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(it)) }.orEmpty(), color = TextMuted, fontSize = 10.sp)
                if (item.unreadCount > 0) {
                    Surface(shape = CircleShape, color = ringColor) {
                        Text(
                            item.unreadCount.toString(),
                            color = TextOnAccent,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
                        )
                    }
                } else {
                    TextButton(
                        onClick = onMarkUnread,
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                        modifier = Modifier.heightIn(min = 24.dp)
                    ) {
                        Text(stringResource(R.string.private_chats_mark_unread), color = ringColor, fontSize = 10.sp, maxLines = 1)
                    }
                }
            }
        }
    }
}

@Composable
private fun PrivateMessageBubble(
    message: CachedPrivateMessageEntity,
    currentUserId: String,
    onReport: () -> Unit,
    onRetry: () -> Unit,
    onOpenAttachment: () -> Unit
) {
    val outgoing = message.senderId == currentUserId
    val bubbleShape = RoundedCornerShape(
        topStart = 18.dp,
        topEnd = 18.dp,
        bottomStart = if (outgoing) 18.dp else 4.dp,
        bottomEnd = if (outgoing) 4.dp else 18.dp
    )
    Row(Modifier.fillMaxWidth(), horizontalArrangement = if (outgoing) Arrangement.End else Arrangement.Start) {
        Column(
            Modifier
                .fillMaxWidth(0.86f)
                .clip(bubbleShape)
                .background(
                    if (outgoing) {
                        Brush.linearGradient(listOf(ElectricBlue.copy(alpha = 0.24f), CyanAccent.copy(alpha = 0.14f)))
                    } else {
                        Brush.linearGradient(listOf(GlassSurface, MidnightSurface))
                    }
                )
                .border(
                    1.dp,
                    if (outgoing) CyanAccent.copy(alpha = 0.42f) else PurpleAccent.copy(alpha = 0.28f),
                    bubbleShape
                )
                .padding(horizontal = 12.dp, vertical = 9.dp),
            horizontalAlignment = if (outgoing) Alignment.End else Alignment.Start
        ) {
            if (message.deletedAt != null) {
                Text(stringResource(R.string.private_chats_message_deleted), color = TextMuted, fontSize = 14.sp)
            } else if (!message.attachmentId.isNullOrBlank()) {
                Text(stringResource(R.string.private_chats_attachment_message), color = TextSecondary, fontSize = 12.sp)
                TextButton(onClick = onOpenAttachment, contentPadding = PaddingValues(horizontal = 4.dp)) {
                    Text(
                        message.attachmentFileName ?: stringResource(R.string.private_chats_attachment_open),
                        color = CyanAccent, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis
                    )
                }
            } else {
                Text(message.body, color = TextPrimary, fontSize = 14.sp)
            }
            Spacer(Modifier.height(3.dp))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                Text(SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(message.createdAt)), color = TextMuted, fontSize = 10.sp)
                if (outgoing) {
                    val statusIcon = when {
                        message.readAt != null || message.deliveredAt != null -> Icons.Default.DoneAll
                        message.status == "FAILED" -> Icons.Default.ErrorOutline
                        message.status == "SENDING" -> Icons.Default.Schedule
                        else -> Icons.Default.Done
                    }
                    val statusTint = when {
                        message.readAt != null -> CyanAccent
                        message.status == "FAILED" -> RubyRed
                        message.deliveredAt != null -> EmeraldGreen
                        else -> TextMuted
                    }
                    Icon(
                        imageVector = statusIcon,
                        contentDescription = null,
                        tint = statusTint,
                        modifier = Modifier.size(14.dp)
                    )
                    if (message.status == "FAILED") {
                        TextButton(onClick = onRetry, contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp)) {
                            Text(stringResource(R.string.private_chats_retry), color = WarmAmber, fontSize = 10.sp)
                        }
                    }
                } else if (message.deletedAt == null) {
                    TextButton(onClick = onReport, contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp)) {
                        Text(stringResource(R.string.private_chats_report), color = WarmAmber, fontSize = 10.sp)
                    }
                }
            }
        }
    }
}

internal fun queryPrivateAttachmentName(context: android.content.Context, uri: Uri): String {
    var name: String? = null
    val cursor: Cursor? = context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
    cursor?.use {
        if (it.moveToFirst()) {
            val column = it.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (column >= 0) name = it.getString(column)
        }
    }
    return (name ?: "attachment").replace(Regex("[\\\\/\\u0000-\\u001f\\u007f<>:\"|?*]"), "_")
        .take(120).ifBlank { "attachment" }
}

internal fun readPrivateAttachment(context: android.content.Context, uri: Uri, maxBytes: Int): ByteArray? {
    val input = context.contentResolver.openInputStream(uri) ?: return null
    val output = ByteArrayOutputStream()
    val buffer = ByteArray(16 * 1024)
    input.use { stream ->
        while (true) {
            val count = stream.read(buffer)
            if (count < 0) break
            if (output.size() + count > maxBytes) return null
            output.write(buffer, 0, count)
        }
    }
    return output.toByteArray()
}


private fun parseQuietMinute(value: String): Int? {
    val parts = value.trim().split(':')
    if (parts.size != 2) return null
    val hour = parts[0].toIntOrNull() ?: return null
    val minute = parts[1].toIntOrNull() ?: return null
    if (hour !in 0..23 || minute !in 0..59) return null
    return hour * 60 + minute
}

private fun formatQuietMinute(value: Int): String {
    val safe = value.coerceIn(0, 1439)
    return "%02d:%02d".format(Locale.US, safe / 60, safe % 60)
}
