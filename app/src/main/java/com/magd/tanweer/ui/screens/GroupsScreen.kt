package com.magd.tanweer.ui.screens
import com.magd.tanweer.data.repository.GroupChatPinActionResult

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.FileProvider
import java.io.File
import kotlinx.coroutines.flow.flowOf
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.*
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.annotation.StringRes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.magd.tanweer.R
import com.magd.tanweer.data.model.ChatMessageItem
import com.magd.tanweer.data.model.GroupItem
import com.magd.tanweer.data.model.GroupChatTopicItem
import com.magd.tanweer.data.model.Role
import com.magd.tanweer.data.model.getRoleEnum
import com.magd.tanweer.data.remote.ConnectionStatus
import com.magd.tanweer.ui.TanweerViewModel
import com.magd.tanweer.ui.components.*
import com.magd.tanweer.ui.theme.*
import kotlinx.coroutines.launch

enum class GroupsTab(@StringRes val labelRes: Int) {
    MY_GROUPS(R.string.groups_tab_my),
    DISCOVER(R.string.groups_tab_discover)
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun GroupsScreen(
    viewModel: TanweerViewModel
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val myGroups by viewModel.repository.getMyGroups().collectAsStateWithLifecycle(initialValue = emptyList())
    val discoverGroups by viewModel.repository.getDiscoverGroups().collectAsStateWithLifecycle(initialValue = emptyList())
    val selectedGroupId by viewModel.selectedGroupId.collectAsStateWithLifecycle()
    val currentUser by viewModel.currentUser.collectAsStateWithLifecycle()
    val chatStatus by viewModel.chatConnectionStatus.collectAsStateWithLifecycle()
    val groupChatTypingUsers by viewModel.groupChatTypingUsers.collectAsStateWithLifecycle()
    val chatHistorySyncState by viewModel.chatHistorySyncState.collectAsStateWithLifecycle()
    val chatHistorySyncGroupId by viewModel.chatHistorySyncGroupId.collectAsStateWithLifecycle()
    val groupsSyncState by viewModel.groupsSyncState.collectAsStateWithLifecycle()
    val groupMembersState by viewModel.groupMembersState.collectAsStateWithLifecycle()
    val groupMembersSnapshotGroupId by viewModel.groupMembersSnapshotGroupId.collectAsStateWithLifecycle()
    val isGroupMembersLoading by viewModel.isGroupMembersLoading.collectAsStateWithLifecycle()
    val groupMembersError by viewModel.groupMembersError.collectAsStateWithLifecycle()
    val groupChatSearchState by viewModel.groupChatSearchState.collectAsStateWithLifecycle()
    val userRole = currentUser?.getRoleEnum() ?: Role.STUDENT
    val canManageMembers = userRole == Role.ADMIN || userRole == Role.TEACHER || userRole == Role.MODERATOR ||
        currentUser?.role == "SYSTEM_OWNER"
    val canManageGroupMembers: (GroupItem) -> Boolean = { group ->
        canManageMembers || group.role in setOf("MODERATOR", "TEACHER", "ADMIN")
    }

    var activeTab by remember { mutableStateOf(GroupsTab.MY_GROUPS) }
    var groupSearchQuery by remember { mutableStateOf("") }
    val visibleMyGroups = remember(myGroups, groupSearchQuery) {
        val query = groupSearchQuery.trim()
        if (query.isBlank()) myGroups else myGroups.filter {
            it.name.contains(query, ignoreCase = true) ||
                it.description.orEmpty().contains(query, ignoreCase = true)
        }
    }
    val visibleDiscoverGroups = remember(discoverGroups, groupSearchQuery) {
        val query = groupSearchQuery.trim()
        if (query.isBlank()) discoverGroups else discoverGroups.filter {
            it.name.contains(query, ignoreCase = true) ||
                it.description.orEmpty().contains(query, ignoreCase = true)
        }
    }
    var activeChatGroup by remember { mutableStateOf<GroupItem?>(null) }
    var showPrivateChats by remember { mutableStateOf(false) }
    val scopedChatHistorySyncState = syncStateForScope(chatHistorySyncState, chatHistorySyncGroupId, activeChatGroup?.id.orEmpty())
    var managingGroup by remember { mutableStateOf<GroupItem?>(null) }
    var editingMetadataGroup by remember { mutableStateOf<GroupItem?>(null) }
    var groupMetadataName by remember { mutableStateOf("") }
    var groupMetadataDescription by remember { mutableStateOf("") }
    var groupMetadataIcon by remember { mutableStateOf("") }
    var isSavingGroupMetadata by remember { mutableStateOf(false) }
    var joinRequestGroup by remember { mutableStateOf<GroupItem?>(null) }
    var joinReasonText by remember { mutableStateOf("") }
    var isSubmittingJoin by remember { mutableStateOf(false) }
    var showCreateGroupDialog by remember { mutableStateOf(false) }
    val activeChatGroupCanSend = activeChatGroup?.let { group ->
        group.chatPolicy != "STAFF_ONLY" ||
            userRole == Role.TEACHER ||
            userRole == Role.ADMIN ||
            currentUser?.role == "SYSTEM_OWNER" ||
            group.role == "TEACHER" ||
            group.role == "ADMIN"
    } ?: false
    val chatMessages by viewModel.repository.getChatMessages(activeChatGroup?.id ?: "")
        .collectAsStateWithLifecycle(initialValue = emptyList())
    val groupChatAttachmentUploadProgress by viewModel.groupChatAttachmentUploadProgress.collectAsStateWithLifecycle()
    val pendingGroupAttachmentsFlow = remember(activeChatGroup?.id, currentUser?.id) {
        val accountId = currentUser?.id.orEmpty()
        val groupId = activeChatGroup?.id.orEmpty()
        if (accountId.isBlank() || groupId.isBlank()) flowOf(emptyList())
        else viewModel.repository.observePendingGroupChatAttachments(accountId, groupId)
    }
    val pendingGroupAttachments by pendingGroupAttachmentsFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    val activeChatGroupId = activeChatGroup?.id
    val groupTopicsFlow = remember(activeChatGroupId) {
        activeChatGroupId?.let { viewModel.repository.observeGroupChatTopics(it) } ?: flowOf(emptyList())
    }
    val groupTopics by groupTopicsFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    LaunchedEffect(activeChatGroupId) {
        activeChatGroupId?.takeIf { it.isNotBlank() }?.let(viewModel::loadGroupChatTopics)
    }
    val pinnedGroupMessagesFlow = remember(activeChatGroupId) {
        activeChatGroupId?.let(viewModel::observeGroupMessagePins) ?: flowOf(emptyList())
    }
    val pinnedGroupMessages by pinnedGroupMessagesFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    var pinnedBannerIndex by remember(activeChatGroupId) { mutableStateOf(0) }
    val activeChatCanPin = activeChatGroup?.let { canManageGroupMembers(it) } ?: false
    // A previous group's last Room emission must never flash or affect the new group's scroll state.
    val visibleChatMessages = remember(chatMessages, activeChatGroupId) {
        chatMessages.filter { it.groupId == activeChatGroupId }
    }
    val chatMessagePresentations = remember(visibleChatMessages) {
        buildChatMessagePresentations(visibleChatMessages)
    }
    val chatMessageIds = remember(visibleChatMessages) { visibleChatMessages.map { it.id } }
    var chatScrollInitialized by remember(activeChatGroupId) { mutableStateOf(false) }
    var knownChatMessageIds by remember(activeChatGroupId) { mutableStateOf(emptyList<String>()) }
    var unreadChatMessageIds by remember(activeChatGroupId) { mutableStateOf(emptySet<String>()) }
    var chatInputText by remember(activeChatGroupId, currentUser?.id) { mutableStateOf("") }
    val visibleTypingUsers = groupChatTypingUsers[activeChatGroupId].orEmpty().take(3)
    var loadedChatDraftScopeKey by remember { mutableStateOf<String?>(null) }
    var isSendingChat by remember { mutableStateOf(false) }
    var replyingToMessage by remember { mutableStateOf<ChatMessageItem?>(null) }
    var showMarkdownPreview by remember { mutableStateOf(false) }
    var showGroupChatSearch by remember { mutableStateOf(false) }
    var groupChatSearchQuery by remember(activeChatGroupId) { mutableStateOf("") }
    var groupChatSearchSenderId by remember(activeChatGroupId) { mutableStateOf<String?>(null) }
    var groupChatSearchDays by remember(activeChatGroupId) { mutableStateOf<Int?>(null) }
    var showGroupChatSearchSenderMenu by remember { mutableStateOf(false) }
    val activeGroupSearchMembers = remember(
        groupMembersState,
        groupMembersSnapshotGroupId,
        activeChatGroupId
    ) {
        if (groupMembersSnapshotGroupId == activeChatGroupId) {
            groupMembersState?.members.orEmpty().filter { it.status == "ACTIVE" }
        } else emptyList()
    }
    var selectedMentionIds by remember(activeChatGroupId, currentUser?.id) { mutableStateOf(emptySet<String>()) }
    val mentionTokenStart = remember(chatInputText) {
        val at = chatInputText.lastIndexOf('@')
        if (at >= 0 && (at == 0 || chatInputText[at - 1].isWhitespace()) && chatInputText.substring(at + 1).none { it.isWhitespace() }) at else -1
    }
    val mentionQuery = if (mentionTokenStart >= 0) chatInputText.substring(mentionTokenStart + 1) else ""
    val mentionSuggestions = remember(mentionQuery, mentionTokenStart, activeGroupSearchMembers, currentUser?.id) {
        if (mentionTokenStart < 0) emptyList() else activeGroupSearchMembers
            .filter { it.userId != currentUser?.id && it.fullName.contains(mentionQuery, ignoreCase = true) }
            .take(6)
    }
    var showGroupInformation by remember { mutableStateOf(false) }
    var showGroupPollsDialog by remember(activeChatGroupId) { mutableStateOf(false) }
    var showGroupTopicsDialog by remember(activeChatGroupId) { mutableStateOf(false) }
    var topicRootMessage by remember(activeChatGroupId) { mutableStateOf<ChatMessageItem?>(null) }
    var activeGroupTopic by remember(activeChatGroupId) { mutableStateOf<GroupChatTopicItem?>(null) }
    var pendingDeleteMessage by remember { mutableStateOf<ChatMessageItem?>(null) }
    var deletingMessageId by remember { mutableStateOf<String?>(null) }
    var reactionPickerMessage by remember { mutableStateOf<ChatMessageItem?>(null) }
    var editingMessage by remember { mutableStateOf<ChatMessageItem?>(null) }
    var editMessageText by remember { mutableStateOf("") }
    var editHistoryText by remember { mutableStateOf<String?>(null) }
    var chatReadReceiptsEnabled by remember { mutableStateOf(true) }
    var chatSettingsSaving by remember { mutableStateOf(false) }

    val groupAttachmentPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        val groupId = activeChatGroup?.id
        if (uri != null && groupId != null) {
            val mimeType = (context.contentResolver.getType(uri) ?: "").lowercase()
                .let { if (it == "image/jpg") "image/jpeg" else it }
            val fileName = queryPrivateAttachmentName(context, uri)
            val bytes = readPrivateAttachment(context, uri, 1_800_000)
            when {
                bytes == null || bytes.isEmpty() -> Toast.makeText(
                    context, R.string.group_chat_attachment_too_large, Toast.LENGTH_LONG
                ).show()
                mimeType !in setOf("image/jpeg", "image/png", "image/webp", "image/gif", "application/pdf") ->
                    Toast.makeText(context, R.string.group_chat_attachment_type, Toast.LENGTH_LONG).show()
                else -> viewModel.sendGroupChatAttachment(groupId, fileName, mimeType, bytes) { success ->
                    Toast.makeText(
                        context,
                        if (success) R.string.group_chat_attachment_sent else R.string.group_chat_attachment_failed,
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        }
    }

    fun openGroupChatAttachment(message: ChatMessageItem) {
        val attachmentId = message.attachmentId ?: return
        viewModel.downloadGroupChatAttachment(message.groupId, attachmentId) { bytes ->
            if (bytes == null) {
                Toast.makeText(context, R.string.group_chat_attachment_download_failed, Toast.LENGTH_LONG).show()
            } else {
                runCatching {
                    val directory = File(context.cacheDir, "group_chat_attachments").apply { mkdirs() }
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
                    context.startActivity(Intent.createChooser(intent, context.getString(R.string.group_chat_attachment_open)))
                }.onFailure {
                    Toast.makeText(context, R.string.group_chat_attachment_download_failed, Toast.LENGTH_LONG).show()
                }
            }
        }
    }
    val pendingChatGroupId by viewModel.pendingDeepLinkChatGroupId.collectAsStateWithLifecycle()
    val pendingMessageId by viewModel.pendingDeepLinkMessageId.collectAsStateWithLifecycle()
    val chatListState = remember(activeChatGroupId) { LazyListState() }
    val chatScrollScope = rememberCoroutineScope()
    val chatBottomThresholdPx = with(LocalDensity.current) { 80.dp.roundToPx() }

    // Handle incoming deep link from Search
    LaunchedEffect(pendingChatGroupId, myGroups, discoverGroups) {
        val targetGId = pendingChatGroupId
        if (!targetGId.isNullOrBlank()) {
            val targetGroup = myGroups.find { it.id == targetGId }
                ?: discoverGroups.find { it.id == targetGId }
                ?: GroupItem(id = targetGId, name = context.getString(R.string.groups_chat_default_name), type = "CLASS")
            activeChatGroup = targetGroup
        }
    }

    var highlightedMessageId by remember { mutableStateOf<String?>(null) }
    val jumpToChatMessage: (String) -> Unit = { targetMessageId ->
        val targetIndex = chatMessageIndex(chatMessageIds, targetMessageId)
        if (targetIndex < 0) {
            Toast.makeText(context, context.getString(R.string.chat_reply_target_not_loaded), Toast.LENGTH_SHORT).show()
        } else {
            highlightedMessageId = targetMessageId
            chatScrollScope.launch {
                chatListState.animateScrollToItem(targetIndex)
                kotlinx.coroutines.delay(2500)
                if (highlightedMessageId == targetMessageId) highlightedMessageId = null
            }
        }
    }

    LaunchedEffect(activeChatGroupId) {
        pinnedBannerIndex = 0
        activeChatGroupId?.let { groupId ->
            viewModel.refreshGroupMessagePins(groupId)
            viewModel.loadGroupMembers(groupId)
        }
    }
    DisposableEffect(activeChatGroupId, lifecycleOwner) {
        val typingGroupId = activeChatGroupId
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                typingGroupId?.let(viewModel::stopGroupChatTyping)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            typingGroupId?.let(viewModel::stopGroupChatTyping)
        }
    }
    LaunchedEffect(activeChatGroupId, currentUser?.id) {
        val targetGroupId = activeChatGroupId
        val targetUserId = currentUser?.id.orEmpty()
        val targetScopeKey = chatDraftScopeKey(targetUserId, targetGroupId)
        loadedChatDraftScopeKey = null
        chatInputText = ""
        replyingToMessage = null
        showMarkdownPreview = false
        if (targetGroupId != null && targetScopeKey != null) {
            viewModel.loadGroupChatDraft(targetGroupId, targetUserId) { draft ->
                if (activeChatGroup?.id == targetGroupId && currentUser?.id == targetUserId) {
                    chatInputText = draft
                    loadedChatDraftScopeKey = targetScopeKey
                }
            }
        }
    }

    LaunchedEffect(activeChatGroupId, currentUser?.id, chatInputText, loadedChatDraftScopeKey) {
        val targetGroupId = activeChatGroupId ?: return@LaunchedEffect
        val targetUserId = currentUser?.id.orEmpty()
        val targetScopeKey = chatDraftScopeKey(targetUserId, targetGroupId)
            ?: return@LaunchedEffect
        if (loadedChatDraftScopeKey != targetScopeKey) return@LaunchedEffect
        kotlinx.coroutines.delay(400)
        if (activeChatGroup?.id == targetGroupId &&
            currentUser?.id == targetUserId &&
            loadedChatDraftScopeKey == targetScopeKey
        ) {
            viewModel.saveGroupChatDraft(targetGroupId, targetUserId, chatInputText)
        }
    }

    LaunchedEffect(showGroupInformation) {
        if (showGroupInformation) {
            viewModel.loadChatReadReceiptsPreference { enabled ->
                chatReadReceiptsEnabled = enabled
            }
        }
    }


    // Scroll to a message reached through Search without letting initial auto-follow override it.
    LaunchedEffect(pendingMessageId, visibleChatMessages) {
        val targetMsgId = pendingMessageId
        if (!targetMsgId.isNullOrBlank() && visibleChatMessages.isNotEmpty()) {
            val index = visibleChatMessages.indexOfFirst { it.id == targetMsgId }
            if (index != -1) {
                highlightedMessageId = targetMsgId
                chatListState.animateScrollToItem(index)
                viewModel.clearPendingDeepLink()
                kotlinx.coroutines.delay(2500)
                highlightedMessageId = null
            }
        }
    }

    // Initialize at the latest message once Room has data (or the server confirms an empty history).
    // Later additions follow only when the user was already at the previous end of the list.
    LaunchedEffect(
        activeChatGroupId,
        chatMessageIds,
        scopedChatHistorySyncState,
        pendingMessageId,
        highlightedMessageId
    ) {
        if (activeChatGroupId.isNullOrBlank()) return@LaunchedEffect

        if (!chatScrollInitialized) {
            val hasInitialHistory = chatMessageIds.isNotEmpty() ||
                hasAuthoritativeSnapshot(scopedChatHistorySyncState)
            if (!hasInitialHistory) return@LaunchedEffect

            val deepLinkOwnsPosition = !highlightedMessageId.isNullOrBlank() ||
                (!pendingMessageId.isNullOrBlank() && chatMessageIds.contains(pendingMessageId))
            chatScrollInitialized = true
            knownChatMessageIds = chatMessageIds
            unreadChatMessageIds = emptySet()
            if (!deepLinkOwnsPosition && chatMessageIds.isNotEmpty()) {
                chatListState.scrollToItem(chatMessageIds.lastIndex)
            }
            return@LaunchedEffect
        }

        val delta = GroupChatAutoScrollPolicy.calculateDelta(
            previousIds = knownChatMessageIds,
            currentIds = chatMessageIds
        )
        val currentIds = chatMessageIds.toSet()
        val previousLastIndex = knownChatMessageIds.lastOrNull()
            ?.let(chatMessageIds::indexOf)
            ?: -1
        val layoutInfo = chatListState.layoutInfo
        val lastVisibleItem = layoutInfo.visibleItemsInfo.lastOrNull()
        val shouldFollowLatest = delta.addedIds.isNotEmpty() &&
            GroupChatAutoScrollPolicy.shouldAutoFollow(
                previousLastMessageIndex = previousLastIndex,
                lastVisibleItemIndex = lastVisibleItem?.index,
                lastVisibleItemEnd = lastVisibleItem?.let { it.offset + it.size },
                viewportEndOffset = layoutInfo.viewportEndOffset,
                thresholdPx = chatBottomThresholdPx
            )

        unreadChatMessageIds = GroupChatAutoScrollPolicy.mergeUnreadMessageIds(
            previousUnreadIds = unreadChatMessageIds,
            delta = delta,
            currentMessageIds = currentIds,
            shouldAutoFollow = shouldFollowLatest
        )

        if (shouldFollowLatest && chatMessageIds.isNotEmpty()) {
            chatListState.animateScrollToItem(chatMessageIds.lastIndex)
        }
        knownChatMessageIds = chatMessageIds
    }

    // Reading to the latest item manually also clears the unread affordance.
    val isLatestChatMessageVisible by remember(chatListState, chatMessageIds, chatBottomThresholdPx) {
        derivedStateOf {
            if (chatMessageIds.isEmpty()) {
                true
            } else {
                val layoutInfo = chatListState.layoutInfo
                val lastVisibleItem = layoutInfo.visibleItemsInfo.lastOrNull()
                lastVisibleItem != null &&
                    lastVisibleItem.index == chatMessageIds.lastIndex &&
                    layoutInfo.viewportEndOffset - (lastVisibleItem.offset + lastVisibleItem.size) <= chatBottomThresholdPx
            }
        }
    }
    LaunchedEffect(isLatestChatMessageVisible) {
        if (isLatestChatMessageVisible) unreadChatMessageIds = emptySet()
    }

    // Connect WebSocket when inside chat, disconnect cleanly when activeChatGroup becomes null
    LaunchedEffect(activeChatGroup?.id) {
        val g = activeChatGroup
        replyingToMessage = null
        showMarkdownPreview = false
        chatInputText = ""
        if (g != null) {
            viewModel.connectGroupChat(g.id)
        } else {
            viewModel.disconnectGroupChat()
        }
    }

    // Ensure disconnect when GroupsScreen is entirely disposed/left
    DisposableEffect(Unit) {
        onDispose {
            viewModel.disconnectGroupChat()
            viewModel.clearPendingDeepLink()
        }
    }

    if (showPrivateChats) {
        PrivateChatScreen(
            viewModel = viewModel,
            onBack = { showPrivateChats = false }
        )
        return
    }

    if (activeChatGroup != null) {
        BackHandler {
            activeChatGroup = null
            viewModel.disconnectGroupChat()
        }

        // -------------------------------------------------------------
        // GROUP CHAT VIEW (Live WebSocket + REST Sync + Room Persistence)
        // -------------------------------------------------------------
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(MidnightBackground)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .imePadding()
                    .padding(horizontal = 16.dp, vertical = 12.dp)
            ) {
                ColorfulGlassCard(
                    accentColor = ElectricBlue,
                    secondaryColor = CyanAccent,
                    modifier = Modifier.fillMaxWidth(),
                    contentPadding = 12.dp
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.weight(1f)
                        ) {
                            IconButton(onClick = {
                                activeChatGroup = null
                                viewModel.disconnectGroupChat()
                            }) {
                                Icon(
                                    Icons.AutoMirrored.Filled.ArrowBack,
                                    contentDescription = stringResource(R.string.groups_back_cd),
                                    tint = CyanAccent
                                )
                            }
                            Text(text = activeChatGroup?.icon ?: "💬", fontSize = tanweerTextSize(22f))
                            Spacer(modifier = Modifier.width(8.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = activeChatGroup?.name ?: stringResource(R.string.groups_chat_default_name),
                                    fontSize = tanweerTextSize(15f),
                                    fontWeight = FontWeight.Bold,
                                    color = TextPrimary,
                                    maxLines = 1,
                                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                                )
                                Text(
                                    text = stringResource(R.string.groups_chat_subtitle),
                                    fontSize = tanweerTextSize(10f),
                                    color = TextSecondary,
                                    maxLines = 1,
                                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                                )
                            }
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            IconButton(
                                onClick = {
                                    activeChatGroup?.id?.let { groupId ->
                                        groupChatSearchQuery = ""
                                        groupChatSearchSenderId = null
                                        groupChatSearchDays = null
                                        showGroupChatSearch = true
                                        viewModel.clearGroupChatSearch()
                                        viewModel.loadGroupMembers(groupId)
                                    }
                                },
                                modifier = Modifier.testTag("group_chat_search_open")
                            ) {
                                Icon(
                                    Icons.Default.Search,
                                    contentDescription = stringResource(R.string.group_chat_search),
                                    tint = CyanAccent
                                )
                            }
                            IconButton(onClick = { showGroupPollsDialog = true }, modifier = Modifier.testTag("group_chat_polls_open")) {
                                Text("\uD83D\uDCCA", fontSize = tanweerTextSize(17f))
                            }
                            IconButton(onClick = { showGroupTopicsDialog = true }, modifier = Modifier.testTag("group_chat_topics_open")) {
                                Text("\uD83E\uDDE9", fontSize = tanweerTextSize(17f))
                            }
                            IconButton(onClick = { showGroupInformation = true }) {
                                Icon(
                                    Icons.Default.Info,
                                    contentDescription = stringResource(R.string.chat_group_info),
                                    tint = CyanAccent
                                )
                            }
                            when (chatStatus) {
                                ConnectionStatus.CONNECTED -> GlassPill(
                                    text = stringResource(R.string.groups_chat_status_connected),
                                    color = EmeraldGreen,
                                    bgColor = EmeraldGreen.copy(alpha = 0.16f)
                                )
                                ConnectionStatus.CONNECTING -> GlassPill(
                                    text = stringResource(R.string.groups_chat_status_connecting),
                                    color = WarmAmber,
                                    bgColor = AmberGlow
                                )
                                ConnectionStatus.DISCONNECTED -> GlassPill(
                                    text = stringResource(R.string.groups_chat_status_offline),
                                    color = RubyRed,
                                    bgColor = RubyRed.copy(alpha = 0.16f)
                                )
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))

                if (pinnedGroupMessages.isNotEmpty() && activeChatGroupId != null) {
                    val selectedPinIndex = pinnedBannerIndex.coerceIn(0, pinnedGroupMessages.lastIndex)
                    val selectedPin = pinnedGroupMessages[selectedPinIndex]
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("group_pinned_messages_banner")
                            .clickable {
                                viewModel.navigateToGroupChatMessage(activeChatGroupId, selectedPin.id)
                            },
                        colors = CardDefaults.cardColors(containerColor = CyanGlow.copy(alpha = 0.72f)),
                        border = BorderStroke(1.dp, CyanAccent.copy(alpha = 0.36f)),
                        shape = RoundedCornerShape(13.dp)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 11.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                Icons.Default.PushPin,
                                contentDescription = null,
                                tint = CyanAccent,
                                modifier = Modifier.size(17.dp)
                            )
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                Text(
                                    stringResource(R.string.group_chat_pinned),
                                    color = CyanAccent,
                                    fontSize = tanweerTextSize(10f),
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    selectedPin.text.ifBlank {
                                        selectedPin.attachmentFileName.orEmpty().ifBlank {
                                            stringResource(R.string.group_chat_pinned_attachment)
                                        }
                                    },
                                    color = TextPrimary,
                                    fontSize = tanweerTextSize(11f),
                                    maxLines = 1
                                )
                            }
                            Text(
                                stringResource(
                                    R.string.group_chat_pinned_count,
                                    selectedPinIndex + 1,
                                    pinnedGroupMessages.size
                                ),
                                color = TextSecondary,
                                fontSize = tanweerTextSize(10f),
                                fontWeight = FontWeight.SemiBold
                            )
                            if (pinnedGroupMessages.size > 1) {
                                TextButton(
                                    onClick = {
                                        pinnedBannerIndex = (selectedPinIndex - 1 + pinnedGroupMessages.size) % pinnedGroupMessages.size
                                    },
                                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 2.dp),
                                    modifier = Modifier.testTag("group_pinned_previous")
                                ) {
                                    Text("‹", color = CyanAccent, fontSize = tanweerTextSize(20f))
                                }
                                TextButton(
                                    onClick = {
                                        pinnedBannerIndex = (selectedPinIndex + 1) % pinnedGroupMessages.size
                                    },
                                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 2.dp),
                                    modifier = Modifier.testTag("group_pinned_next")
                                ) {
                                    Text("›", color = CyanAccent, fontSize = tanweerTextSize(20f))
                                }
                            }
                        }
                    }
                    Spacer(modifier = Modifier.height(7.dp))
                }
                if (!hasAuthoritativeSnapshot(scopedChatHistorySyncState)) {
                    SyncStatusBar(
                        syncState = scopedChatHistorySyncState,
                        onRefresh = { activeChatGroup?.id?.let(viewModel::connectGroupChat) }
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                }

                // Chat Messages List
                LazyColumn(
                    state = chatListState,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    contentPadding = PaddingValues(vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    if (visibleChatMessages.isEmpty() && hasAuthoritativeSnapshot(scopedChatHistorySyncState)) {
                        item {
                            EmptyStateGlass(
                                title = stringResource(com.magd.tanweer.R.string.chat_empty_title),
                                subtitle = stringResource(com.magd.tanweer.R.string.chat_empty_subtitle),
                                icon = "💬"
                            )
                        }
                    } else if (visibleChatMessages.isEmpty()) {
                        item {
                            PendingSyncEmptyState(
                                dataLabel = stringResource(com.magd.tanweer.R.string.chat_history_label),
                                syncState = scopedChatHistorySyncState
                            )
                        }
                    } else {
                        itemsIndexed(chatMessagePresentations, key = { _, presentation -> presentation.message.id }) { _, presentation ->
                            val msg = presentation.message
                            val isMe = msg.senderId == currentUser?.id || msg.isMe
                            val isHighlighted = msg.id == highlightedMessageId
                            var isMessageMenuExpanded by remember(msg.id) { mutableStateOf(false) }
                            val canDeleteMessage = GroupChatMessageDeletePolicy.canDelete(
                                message = msg,
                                user = currentUser,
                                group = activeChatGroup
                            )
                            val canEditMessage = GroupChatMessageEditPolicy.canEdit(
                                message = msg,
                                currentUserId = currentUser?.id,
                                nowMillis = System.currentTimeMillis()
                            )
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                if (presentation.startsNewDay) {
                                    Box(
                                        modifier = Modifier.fillMaxWidth(),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            text = presentation.dateLabel,
                                            fontSize = tanweerTextSize(10f),
                                            color = TextMuted,
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(12.dp))
                                                .background(GlassSurface)
                                                .padding(horizontal = 12.dp, vertical = 5.dp)
                                                .testTag("chat_date_divider_${presentation.dayKey}")
                                        )
                                    }
                                }
                                Box(
                                    modifier = Modifier.fillMaxWidth(),
                                    contentAlignment = when {
                                        msg.messageType == "SYSTEM" -> Alignment.Center
                                        isMe -> Alignment.CenterEnd
                                        else -> Alignment.CenterStart
                                    }
                                ) {
                                    val senderPalette = listOf(ElectricBlue, EmeraldGreen, WarmAmber, PurpleAccent, CyanAccent)
                                    val senderAccent = senderPalette[(msg.senderName.hashCode() and 0x7fffffff) % senderPalette.size]
                                    val bubbleShape = RoundedCornerShape(
                                        topStart = 18.dp,
                                        topEnd = 18.dp,
                                        bottomStart = if (isMe) 18.dp else 5.dp,
                                        bottomEnd = if (isMe) 5.dp else 18.dp
                                    )
                                    val bubbleBrush = when {
                                        isHighlighted -> Brush.linearGradient(
                                            listOf(WarmAmber.copy(alpha = 0.28f), WarmAmber.copy(alpha = 0.16f))
                                        )
                                        msg.messageType == "SYSTEM" -> Brush.linearGradient(
                                            listOf(WarmAmber.copy(alpha = 0.12f), GlassSurface)
                                        )
                                        isMe -> Brush.linearGradient(
                                            listOf(ElectricBlue.copy(alpha = 0.26f), CyanAccent.copy(alpha = 0.18f))
                                        )
                                        else -> Brush.linearGradient(
                                            listOf(senderAccent.copy(alpha = 0.12f), MidnightSurface.copy(alpha = 0.94f))
                                        )
                                    }
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth(if (msg.messageType == "SYSTEM") 0.9f else 0.82f)
                                        .clip(bubbleShape)
                                        .background(bubbleBrush)
                                        .border(
                                            if (isHighlighted) 2.dp else 1.dp,
                                            if (isHighlighted) WarmAmber
                                            else if (msg.messageType == "SYSTEM") WarmAmber.copy(alpha = 0.35f)
                                            else if (isMe) CyanAccent.copy(alpha = 0.50f)
                                            else senderAccent.copy(alpha = 0.28f),
                                            bubbleShape
                                        )
                                        .combinedClickable(
                                            enabled = msg.messageType != "SYSTEM",
                                            onClick = {},
                                            onLongClick = { isMessageMenuExpanded = true }
                                        )
                                        .padding(11.dp)
                                ) {
                                    if (!isMe && msg.messageType != "SYSTEM") {
                                        Text(
                                            text = "${msg.senderName} (${msg.senderGradeSection})",
                                            fontSize = tanweerTextSize(11f),
                                            fontWeight = FontWeight.Bold,
                                            color = senderAccent
                                        )
                                    }

                                    val repliedMessage = remember(visibleChatMessages, msg.replyToMessageId) {
                                        visibleChatMessages.firstOrNull { it.id == msg.replyToMessageId }
                                    }
                                    if (repliedMessage != null) {
                                        ChatReplyPreview(
                                            message = repliedMessage,
                                            onJump = jumpToChatMessage,
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clip(RoundedCornerShape(10.dp))
                                                .background(Color.Black.copy(alpha = 0.16f))
                                        )
                                        Spacer(modifier = Modifier.height(5.dp))
                                    }
                                    ChatMessageContent(
                                        message = msg,
                                        bodyColor = TextPrimary,
                                        bodyFontSize = tanweerTextSize(13f)
                                    )
                                    if (msg.messageType == "POLL" && msg.deletedAt == null) {
                                        TextButton(
                                            onClick = { showGroupPollsDialog = true },
                                            modifier = Modifier.testTag("chat_poll_open_${msg.id}")
                                        ) {
                                            Text("\uD83D\uDCCA " + stringResource(R.string.group_chat_poll_open), color = CyanAccent, fontWeight = FontWeight.SemiBold)
                                        }
                                    }
                                    if (msg.messageType == "USER" && msg.deletedAt == null && msg.topicId == null) {
                                        val linkedTopic = groupTopics.firstOrNull { it.rootMessageId == msg.id }
                                        TextButton(
                                            onClick = {
                                                if (linkedTopic != null) {
                                                    activeGroupTopic = linkedTopic
                                                    viewModel.loadGroupChatTopicMessages(activeChatGroupId.orEmpty(), linkedTopic.id)
                                                } else topicRootMessage = msg
                                            },
                                            modifier = Modifier.testTag("chat_topic_open_${msg.id}")
                                        ) {
                                            Text(
                                                if (linkedTopic == null) "\uD83E\uDDE9 " + stringResource(R.string.group_chat_topic_start)
                                                else "\uD83E\uDDE9 " + stringResource(R.string.group_chat_topic_thread) + " · ${linkedTopic.messageCount}",
                                                color = CyanAccent,
                                                fontWeight = FontWeight.SemiBold
                                            )
                                        }
                                    }
                                    if (msg.deletedAt == null && !msg.attachmentId.isNullOrBlank()) {
                                        if (msg.attachmentMimeType == "audio/mp4") {
                                            GroupChatVoiceNotePlayer(
                                                attachmentId = msg.attachmentId!!,
                                                durationMs = msg.attachmentDurationMs,
                                                modifier = Modifier.fillMaxWidth(),
                                                onDownload = { complete ->
                                                    viewModel.downloadGroupChatAttachment(msg.groupId, msg.attachmentId!!) { complete(it) }
                                                }
                                            )
                                        } else {
                                            Row(
                                                modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
                                                    .background(Color.Black.copy(alpha = 0.12f))
                                                    .clickable { openGroupChatAttachment(msg) }
                                                    .padding(horizontal = 10.dp, vertical = 9.dp),
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Icon(Icons.Default.AttachFile, contentDescription = null, tint = CyanAccent)
                                                Spacer(Modifier.width(8.dp))
                                                Text(msg.attachmentFileName ?: stringResource(R.string.group_chat_attachment_file),
                                                    color = TextPrimary, fontSize = tanweerTextSize(11f), maxLines = 1,
                                                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                                                    modifier = Modifier.weight(1f))
                                                Text(stringResource(R.string.group_chat_attachment_download),
                                                    color = CyanAccent, fontSize = tanweerTextSize(10f))
                                            }
                                        }
                                    }
                                    if (msg.deletedAt == null) {
                                        ChatReactionChips(
                                            reactions = msg.reactions,
                                            onReactionClick = { emoji -> viewModel.toggleGroupChatReaction(msg, emoji) {} }
                                        )
                                    }

                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(top = 4.dp),
                                        horizontalArrangement = Arrangement.End,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        if (msg.isPinned && msg.messageType == "USER" && msg.deletedAt == null) {
                                            ChatPinnedLabel(isPinned = true, fontSize = tanweerTextSize(9f))
                                            Spacer(Modifier.width(6.dp))
                                        }
                                        Text(
                                            text = presentation.timeLabel,
                                            fontSize = tanweerTextSize(9f),
                                            color = TextMuted,
                                            modifier = Modifier.testTag("chat_message_time_${msg.id}")
                                        )
                                        if (isMe && msg.messageType != "SYSTEM") {
                                            Spacer(modifier = Modifier.width(6.dp))
                                            when (msg.status) {
                                                "SENDING" -> {
                                                    Text(stringResource(R.string.groups_chat_sending), fontSize = tanweerTextSize(9f), color = TextMuted)
                                                }
                                                "FAILED" -> {
                                                    val retryToast = stringResource(R.string.groups_chat_retrying)
                                                    Row(
                                                        verticalAlignment = Alignment.CenterVertically,
                                                        modifier = Modifier.clickable {
                                                            viewModel.retryChatMessage(msg)
                                                            Toast.makeText(context, retryToast, Toast.LENGTH_SHORT).show()
                                                        }
                                                    ) {
                                                        Text(stringResource(R.string.groups_chat_send_failed), fontSize = tanweerTextSize(9f), color = RubyRed, fontWeight = FontWeight.Bold)
                                                    }
                                                }
                                                else -> {
                                                    val allDelivered = msg.recipientCount > 0 &&
                                                        msg.deliveredCount >= msg.recipientCount
                                                    val allEligibleRead = msg.readReceiptEligibleCount > 0 &&
                                                        msg.readCount >= msg.readReceiptEligibleCount
                                                    val tickColor = if (allEligibleRead) CyanAccent
                                                        else if (allDelivered) TextSecondary else TextMuted
                                                    val tickText = when {
                                                        allEligibleRead -> "✓✓"
                                                        allDelivered -> "✓✓"
                                                        else -> "✓"
                                                    }
                                                    Text(tickText, fontSize = tanweerTextSize(10f), color = tickColor)
                                                    if (msg.recipientCount > 1) {
                                                        Spacer(Modifier.width(3.dp))
                                                        Text(
                                                            "${msg.deliveredCount}/${msg.recipientCount}",
                                                            fontSize = tanweerTextSize(9f),
                                                            color = TextMuted
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                    }

                                    DropdownMenu(
                                        expanded = isMessageMenuExpanded,
                                        onDismissRequest = { isMessageMenuExpanded = false }
                                    ) {
                                        DropdownMenuItem(
                                            text = { Text(stringResource(R.string.chat_reply_action)) },
                                            leadingIcon = {
                                                Icon(Icons.Default.Reply, contentDescription = null, tint = CyanAccent)
                                            },
                                            onClick = {
                                                replyingToMessage = msg
                                                showMarkdownPreview = false
                                                isMessageMenuExpanded = false
                                            }
                                        )
                                        if (activeChatCanPin && msg.messageType == "USER" && msg.deletedAt == null) {
                                            DropdownMenuItem(
                                                text = {
                                                    Text(
                                                        stringResource(
                                                            if (msg.isPinned) R.string.chat_message_unpin_action
                                                            else R.string.chat_message_pin_action
                                                        )
                                                    )
                                                },
                                                leadingIcon = { Text("📌", fontSize = tanweerTextSize(16f)) },
                                                onClick = {
                                                    isMessageMenuExpanded = false
                                                    viewModel.setGroupChatMessagePin(msg, !msg.isPinned) { result ->
                                                        when (result) {
                                                            GroupChatPinActionResult.SUCCESS -> Unit
                                                            GroupChatPinActionResult.LIMIT_REACHED -> Toast.makeText(context, R.string.chat_pin_limit_reached, Toast.LENGTH_SHORT).show()
                                                            GroupChatPinActionResult.FAILED -> Toast.makeText(context, R.string.chat_action_failed, Toast.LENGTH_SHORT).show()
                                                        }
                                                    }
                                                }
                                            )
                                        }
                                        DropdownMenuItem(
                                            text = { Text(stringResource(R.string.chat_reaction_action)) },
                                            leadingIcon = { Text("👍", fontSize = tanweerTextSize(16f)) },
                                            onClick = {
                                                reactionPickerMessage = msg
                                                isMessageMenuExpanded = false
                                            }
                                        )
                                        if (canEditMessage) {
                                            DropdownMenuItem(
                                                text = { Text(stringResource(R.string.chat_edit_action)) },
                                                leadingIcon = { Icon(Icons.Default.Edit, contentDescription = null, tint = CyanAccent) },
                                                onClick = {
                                                    editingMessage = msg
                                                    editMessageText = msg.text
                                                    isMessageMenuExpanded = false
                                                }
                                            )
                                        }
                                        if (canDeleteMessage && msg.deletedAt == null) {
                                            DropdownMenuItem(
                                                text = { Text(stringResource(R.string.chat_message_delete_action)) },
                                                leadingIcon = {
                                                    Icon(Icons.Default.Delete, contentDescription = null, tint = RubyRed)
                                                },
                                                onClick = {
                                                    isMessageMenuExpanded = false
                                                    if (msg.status in setOf("SENT", "SENT_TO_SERVER", "DELIVERED_TO_ALL", "READ_BY_ALL")) {
                                                        pendingDeleteMessage = msg
                                                    }
                                                }
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                }

                if (activeChatGroupCanSend) {
                    replyingToMessage?.let { target ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 8.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(GlassSurface)
                                .border(1.dp, CyanAccent.copy(alpha = 0.3f), RoundedCornerShape(12.dp))
                                .padding(start = 10.dp, top = 6.dp, bottom = 6.dp, end = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = stringResource(R.string.chat_replying_to) + " " + target.senderName,
                                    color = CyanAccent,
                                    fontSize = tanweerTextSize(10f),
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    text = target.text,
                                    color = TextSecondary,
                                    fontSize = tanweerTextSize(11f),
                                    maxLines = 1,
                                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                                )
                            }
                            IconButton(onClick = { replyingToMessage = null }) {
                                Icon(Icons.Default.Close, contentDescription = null, tint = TextMuted)
                            }
                        }
                    }
                    if (pendingGroupAttachments.isNotEmpty()) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.End
                        ) {
                            Text(
                                stringResource(R.string.group_chat_attachment_pending, pendingGroupAttachments.size),
                                color = WarmAmber,
                                fontSize = tanweerTextSize(10f)
                            )
                            TextButton(onClick = {
                                val groupId = activeChatGroup?.id ?: return@TextButton
                                viewModel.retryPendingGroupChatAttachments(groupId) { count ->
                                    Toast.makeText(
                                        context,
                                        context.getString(R.string.group_chat_attachment_retried, count),
                                        Toast.LENGTH_SHORT
                                    ).show()
                                }
                            }, enabled = groupChatAttachmentUploadProgress == null) {
                                Text(stringResource(R.string.group_chat_attachment_retry), color = CyanAccent)
                            }
                        }
                    }
                    groupChatAttachmentUploadProgress?.let { progress ->
                        Text(
                            stringResource(R.string.group_chat_attachment_uploading, (progress * 100f).toInt()),
                            color = CyanAccent,
                            fontSize = tanweerTextSize(10f)
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End
                    ) {
                        TextButton(onClick = { showMarkdownPreview = !showMarkdownPreview }) {
                            Icon(Icons.Default.Code, contentDescription = null, tint = CyanAccent)
                            Spacer(Modifier.width(6.dp))
                            Text(
                                stringResource(if (showMarkdownPreview) R.string.chat_markdown_edit else R.string.chat_markdown_preview),
                                color = CyanAccent,
                                fontSize = tanweerTextSize(11f)
                            )
                        }
                    }
                    if (mentionSuggestions.isNotEmpty() && mentionTokenStart >= 0) {
                        Surface(
                            modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp),
                            color = GlassSurface,
                            shape = RoundedCornerShape(14.dp),
                            border = BorderStroke(1.dp, CyanAccent.copy(alpha = 0.28f))
                        ) {
                            Column(modifier = Modifier.padding(8.dp)) {
                                Text(stringResource(R.string.group_chat_mention_hint), color = CyanAccent, fontSize = tanweerTextSize(10f), fontWeight = FontWeight.Bold)
                                mentionSuggestions.forEach { member ->
                                    TextButton(
                                        onClick = {
                                            val start = mentionTokenStart.coerceAtLeast(0)
                                            if (selectedMentionIds.size >= 10 && member.userId !in selectedMentionIds) {
                                                Toast.makeText(context, R.string.group_chat_mention_limit, Toast.LENGTH_SHORT).show()
                                            } else {
                                                chatInputText = chatInputText.substring(0, start) + "@${member.fullName} "
                                                selectedMentionIds = selectedMentionIds + member.userId
                                            }
                                        },
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Text("@${member.fullName}", color = TextPrimary, modifier = Modifier.fillMaxWidth())
                                    }
                                }
                            }
                        }
                    }
                    if (showMarkdownPreview && chatInputText.isNotBlank()) {
                        Surface(
                            modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp),
                            color = GlassSurface,
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(1.dp, GlassBorderSubtle)
                        ) {
                            ChatMarkdownText(
                                text = chatInputText,
                                color = TextPrimary,
                                fontSize = tanweerTextSize(13f),
                                modifier = Modifier.padding(12.dp)
                            )
                        }
                    }
                    if (visibleTypingUsers.isNotEmpty()) {
                        val typingText = if (visibleTypingUsers.size == 1) {
                            stringResource(R.string.group_chat_typing_single, visibleTypingUsers.first().fullName)
                        } else {
                            stringResource(
                                R.string.group_chat_typing_multiple,
                                visibleTypingUsers.first().fullName,
                                visibleTypingUsers.size - 1
                            )
                        }
                        Text(
                            text = typingText,
                            color = CyanAccent,
                            fontSize = tanweerTextSize(11f),
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.fillMaxWidth().padding(start = 12.dp, bottom = 2.dp)
                        )
                    }
                    if (activeChatGroupCanSend && !activeChatGroupId.isNullOrBlank()) {
                        GroupChatVoiceRecorder(
                            enabled = groupChatAttachmentUploadProgress == null &&
                                loadedChatDraftScopeKey == chatDraftScopeKey(currentUser?.id, activeChatGroupId),
                            modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                            onSend = { bytes, durationMs ->
                                viewModel.sendGroupChatAttachment(
                                    activeChatGroupId,
                                    "voice-note.m4a",
                                    "audio/mp4",
                                    bytes,
                                    onComplete = { success ->
                                        if (!success) Toast.makeText(context, R.string.group_chat_voice_upload_failed, Toast.LENGTH_SHORT).show()
                                    },
                                    durationMs = durationMs
                                )
                            }
                        )
                    }
                    // Server enforces this same permission on REST and WebSocket.
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        IconButton(
                            onClick = { groupAttachmentPicker.launch(arrayOf("image/jpeg", "image/png", "image/webp", "image/gif", "application/pdf")) },
                            enabled = groupChatAttachmentUploadProgress == null &&
                                loadedChatDraftScopeKey == chatDraftScopeKey(currentUser?.id, activeChatGroupId)
                        ) {
                            Icon(Icons.Default.AttachFile, contentDescription = stringResource(R.string.group_chat_attachment_choose), tint = CyanAccent)
                        }
                        GlassTextField(
                            value = chatInputText,
                            onValueChange = { value ->
                                chatInputText = value
                                activeChatGroupId?.let { viewModel.updateGroupChatTyping(it, value.isNotBlank()) }
                            },
                            label = "",
                            placeholder = stringResource(R.string.groups_chat_input_placeholder),
                            modifier = Modifier.weight(1f),
                            singleLine = false,
                            minLines = 1,
                            maxLines = 5,
                            enabled = loadedChatDraftScopeKey == chatDraftScopeKey(currentUser?.id, activeChatGroupId)
                        )
                        IconButton(
                            onClick = {
                                val text = chatInputText.trim()
                                val gId = activeChatGroup?.id
                                if (text.isNotBlank() && gId != null && !isSendingChat) {
                                    isSendingChat = true
                                    val sentText = text
                                    val replyTargetId = replyingToMessage?.id
                                    val mentionedIds = activeGroupSearchMembers
                                        .filter { it.userId in selectedMentionIds && sentText.contains("@${it.fullName}") }
                                        .map { it.userId }
                                    viewModel.stopGroupChatTyping(gId)
                                    chatInputText = ""
                                    viewModel.sendChatMessage(
                                        sentText,
                                        targetGroupId = gId,
                                        onComplete = { success ->
                                            isSendingChat = false
                                            if (success) {
                                                replyingToMessage = null
                                                selectedMentionIds = emptySet()
                                                showMarkdownPreview = false
                                            } else {
                                                chatInputText = sentText
                                                android.widget.Toast.makeText(context, context.getString(R.string.chat_send_failure_draft_restored), android.widget.Toast.LENGTH_SHORT).show()
                                            }
                                        },
                                        replyToMessageId = replyTargetId,
                                        mentionUserIds = mentionedIds
                                    )
                                }
                            },
                            enabled = !isSendingChat &&
                                loadedChatDraftScopeKey == chatDraftScopeKey(currentUser?.id, activeChatGroupId) &&
                                chatInputText.isNotBlank(),
                            modifier = Modifier
                                .size(48.dp)
                                .clip(CircleShape)
                                .background(if (chatInputText.isNotBlank() && !isSendingChat) CyanAccent else CyanAccent.copy(alpha = 0.5f))
                        ) {
                            if (isSendingChat) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(20.dp),
                                    color = TextOnAccent,
                                    strokeWidth = 2.dp
                                )
                            } else {
                                Icon(Icons.AutoMirrored.Filled.Send, contentDescription = stringResource(R.string.groups_chat_send), tint = TextOnAccent)
                            }
                        }
                    }
                } else {
                    Text(
                        text = stringResource(R.string.groups_chat_readonly_notice),
                        color = WarmAmber,
                        fontSize = tanweerTextSize(11f),
                        modifier = Modifier.fillMaxWidth().padding(top = 10.dp)
                    )
                }
            }
            AnimatedVisibility(
                visible = unreadChatMessageIds.isNotEmpty(),
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = if (activeChatGroupCanSend) 72.dp else 16.dp)
            ) {
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(24.dp))
                        .background(CyanAccent)
                        .clickable {
                            val latestIndex = chatMessageIds.lastIndex
                            if (latestIndex >= 0) {
                                chatScrollScope.launch {
                                    chatListState.animateScrollToItem(latestIndex)
                                    unreadChatMessageIds = emptySet()
                                }
                            }
                        }
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = pluralStringResource(
                            com.magd.tanweer.R.plurals.chat_new_messages_count,
                            unreadChatMessageIds.size,
                            unreadChatMessageIds.size
                        ),
                        color = TextOnAccent,
                        fontSize = tanweerTextSize(12f),
                        fontWeight = FontWeight.Bold
                    )
                    Icon(
                        Icons.Default.KeyboardArrowDown,
                        contentDescription = null,
                        tint = TextOnAccent
                    )
                }
            }
        }
        pendingDeleteMessage?.let { message ->
            ChatDeleteMessageDialog(
                isDeleting = deletingMessageId == message.id,
                onDismiss = { pendingDeleteMessage = null },
                onConfirm = {
                    if (deletingMessageId == null) {
                        deletingMessageId = message.id
                        viewModel.deleteGroupChatMessage(message) { success ->
                            deletingMessageId = null
                            if (success) {
                                if (pendingDeleteMessage?.id == message.id) pendingDeleteMessage = null
                                Toast.makeText(
                                    context,
                                    context.getString(R.string.chat_message_delete_success),
                                    Toast.LENGTH_SHORT
                                ).show()
                            } else {
                                Toast.makeText(
                                    context,
                                    context.getString(R.string.chat_message_delete_failed),
                                    Toast.LENGTH_LONG
                                ).show()
                            }
                        }
                    }
                }
            )
        }

        reactionPickerMessage?.let { target ->
            ChatReactionPickerDialog(
                onDismiss = { reactionPickerMessage = null },
                onSelect = { emoji ->
                    viewModel.toggleGroupChatReaction(target, emoji) { success ->
                        if (!success) Toast.makeText(context, R.string.chat_action_failed, Toast.LENGTH_SHORT).show()
                    }
                    reactionPickerMessage = null
                }
            )
        }

        editingMessage?.let { target ->
            ChatEditMessageDialog(
                originalText = target.text,
                value = editMessageText,
                onValueChange = { editMessageText = it },
                onDismiss = { editingMessage = null },
                onSave = { updatedText ->
                    viewModel.editGroupChatMessage(target, updatedText) { success ->
                        if (success) editingMessage = null
                        else Toast.makeText(context, R.string.chat_action_failed, Toast.LENGTH_SHORT).show()
                    }
                }
            )
        }

        editHistoryText?.let { history ->
            AlertDialog(
                onDismissRequest = { editHistoryText = null },
                title = { Text(stringResource(R.string.chat_edit_history_title)) },
                text = {
                    Text(
                        history,
                        color = TextSecondary,
                        fontSize = tanweerTextSize(11f),
                        softWrap = true
                    )
                },
                confirmButton = {
                    TextButton(onClick = { editHistoryText = null }) {
                        Text(stringResource(R.string.chat_group_close))
                    }
                }
            )
        }
        if (showGroupPollsDialog && !activeChatGroupId.isNullOrBlank()) {
            GroupChatPollsDialog(
                groupId = activeChatGroupId,
                viewModel = viewModel,
                currentUserId = currentUser?.id,
                canManage = activeChatCanPin,
                onDismiss = { showGroupPollsDialog = false }
            )
        }
        if (showGroupTopicsDialog && !activeChatGroupId.isNullOrBlank()) {
            GroupChatTopicsDialog(
                groupId = activeChatGroupId,
                viewModel = viewModel,
                onSelectTopic = { topic ->
                    showGroupTopicsDialog = false
                    activeGroupTopic = topic
                    viewModel.loadGroupChatTopicMessages(activeChatGroupId, topic.id)
                },
                onDismiss = { showGroupTopicsDialog = false }
            )
        }
        val pendingTopicRoot = topicRootMessage
        if (pendingTopicRoot != null && !activeChatGroupId.isNullOrBlank()) {
            GroupChatCreateTopicDialog(
                groupId = activeChatGroupId,
                rootMessage = pendingTopicRoot,
                viewModel = viewModel,
                onCreated = { topic ->
                    topicRootMessage = null
                    activeGroupTopic = topic
                    viewModel.loadGroupChatTopicMessages(activeChatGroupId, topic.id)
                },
                onDismiss = { topicRootMessage = null }
            )
        }
        val selectedTopic = activeGroupTopic
        if (selectedTopic != null && !activeChatGroupId.isNullOrBlank()) {
            GroupChatTopicThreadDialog(
                groupId = activeChatGroupId,
                topic = selectedTopic,
                viewModel = viewModel,
                currentUserId = currentUser?.id,
                canManage = activeChatCanPin,
                onDismiss = { activeGroupTopic = null }
            )
        }
        if (showGroupInformation) {
            val group = activeChatGroup
            if (group != null) {
                AlertDialog(
                    onDismissRequest = { showGroupInformation = false },
                    title = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(group.icon ?: "💬", fontSize = tanweerTextSize(22f))
                            Spacer(Modifier.width(8.dp))
                            Text(group.name, fontWeight = FontWeight.Bold)
                        }
                    },
                    text = {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            group.description?.takeIf { it.isNotBlank() }?.let {
                                Text(it, color = TextSecondary)
                            }
                            Text(stringResource(R.string.chat_group_type) + ": " + group.type)
                            Text(stringResource(R.string.chat_group_members, group.memberCount))
                            Text(stringResource(R.string.chat_group_visibility) + ": " + group.visibility)
                            Text(stringResource(R.string.chat_group_policy) + ": " + group.chatPolicy)
                            Text(stringResource(R.string.chat_group_info) + ": " + group.role)
                            Spacer(Modifier.height(8.dp))
                            Text(
                                stringResource(R.string.chat_read_receipts_title),
                                color = CyanAccent,
                                fontWeight = FontWeight.Bold,
                                fontSize = tanweerTextSize(12f)
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    stringResource(R.string.chat_read_receipts_description),
                                    color = TextSecondary,
                                    fontSize = tanweerTextSize(10f),
                                    modifier = Modifier.weight(1f)
                                )
                                androidx.compose.material3.Switch(
                                    checked = chatReadReceiptsEnabled,
                                    enabled = !chatSettingsSaving,
                                    onCheckedChange = { enabled ->
                                        chatSettingsSaving = true
                                        viewModel.updateChatReadReceiptsPreference(enabled) { success ->
                                            chatSettingsSaving = false
                                            if (success) chatReadReceiptsEnabled = enabled
                                            else Toast.makeText(context, R.string.chat_action_failed, Toast.LENGTH_SHORT).show()
                                        }
                                    }
                                )
                            }
                        }
                    },
                    dismissButton = {
                        TextButton(
                            onClick = {
                                showGroupInformation = false
                                managingGroup = group
                                viewModel.loadGroupMembers(group.id)
                            }
                        ) {
                            Text(stringResource(R.string.group_info_members_button))
                        }
                    },
                    confirmButton = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (userRole == Role.ADMIN || currentUser?.role == "SYSTEM_OWNER") {
                                TextButton(
                                    onClick = {
                                        groupMetadataName = group.name
                                        groupMetadataDescription = group.description.orEmpty()
                                        groupMetadataIcon = group.icon.orEmpty()
                                        editingMetadataGroup = group
                                        showGroupInformation = false
                                    }
                                ) {
                                    Text(stringResource(R.string.group_info_edit_button), color = CyanAccent)
                                }
                            }
                            TextButton(onClick = { showGroupInformation = false }) {
                                Text(stringResource(R.string.chat_group_close))
                            }
                        }
                    }
                )
            }
        }

        if (showGroupChatSearch) {
            val targetGroupId = activeChatGroup?.id.orEmpty()
            val selectedSenderName = activeGroupSearchMembers.firstOrNull {
                it.userId == groupChatSearchSenderId
            }?.fullName ?: stringResource(R.string.group_chat_search_sender_all)
            AlertDialog(
                onDismissRequest = {
                    showGroupChatSearch = false
                    viewModel.clearGroupChatSearch()
                },
                title = {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(Icons.Default.Search, contentDescription = null, tint = CyanAccent)
                        Text(stringResource(R.string.group_chat_search), color = TextPrimary, fontWeight = FontWeight.Bold)
                    }
                },
                text = {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(9.dp)
                    ) {
                        OutlinedTextField(
                            value = groupChatSearchQuery,
                            onValueChange = { groupChatSearchQuery = it.take(80) },
                            modifier = Modifier.fillMaxWidth().testTag("group_chat_search_query"),
                            singleLine = true,
                            placeholder = { Text(stringResource(R.string.group_chat_search_hint)) },
                            leadingIcon = {
                                Icon(Icons.Default.Search, contentDescription = null, tint = CyanAccent)
                            },
                            trailingIcon = {
                                if (groupChatSearchQuery.isNotEmpty()) {
                                    IconButton(onClick = { groupChatSearchQuery = "" }) {
                                        Icon(Icons.Default.Close, contentDescription = null, tint = TextSecondary)
                                    }
                                }
                            },
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = CyanAccent,
                                unfocusedBorderColor = GlassBorderSubtle,
                                focusedTextColor = TextPrimary,
                                unfocusedTextColor = TextPrimary,
                                cursorColor = CyanAccent
                            ),
                            shape = RoundedCornerShape(12.dp)
                        )

                        Box {
                            OutlinedButton(
                                onClick = { showGroupChatSearchSenderMenu = true },
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(10.dp),
                                border = BorderStroke(1.dp, GlassBorderSubtle),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp)
                            ) {
                                Icon(Icons.Default.Person, contentDescription = null, tint = CyanAccent)
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    selectedSenderName,
                                    modifier = Modifier.weight(1f),
                                    textAlign = TextAlign.Start,
                                    color = TextPrimary,
                                    maxLines = 1
                                )
                                Icon(Icons.Default.ArrowDropDown, contentDescription = null, tint = TextSecondary)
                            }
                            DropdownMenu(
                                expanded = showGroupChatSearchSenderMenu,
                                onDismissRequest = { showGroupChatSearchSenderMenu = false }
                            ) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.group_chat_search_sender_all)) },
                                    onClick = {
                                        groupChatSearchSenderId = null
                                        showGroupChatSearchSenderMenu = false
                                    }
                                )
                                activeGroupSearchMembers.forEach { member ->
                                    DropdownMenuItem(
                                        text = { Text(member.fullName, maxLines = 1) },
                                        onClick = {
                                            groupChatSearchSenderId = member.userId
                                            showGroupChatSearchSenderMenu = false
                                        }
                                    )
                                }
                            }
                        }

                        Text(
                            stringResource(R.string.group_chat_search_date),
                            color = TextSecondary,
                            fontSize = tanweerTextSize(11f)
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            FilterChip(
                                selected = groupChatSearchDays == null,
                                onClick = { groupChatSearchDays = null },
                                label = { Text(stringResource(R.string.group_chat_search_all_time)) }
                            )
                            FilterChip(
                                selected = groupChatSearchDays == 7,
                                onClick = { groupChatSearchDays = 7 },
                                label = { Text(stringResource(R.string.group_chat_search_7_days)) }
                            )
                            FilterChip(
                                selected = groupChatSearchDays == 30,
                                onClick = { groupChatSearchDays = 30 },
                                label = { Text(stringResource(R.string.group_chat_search_30_days)) }
                            )
                        }

                        Button(
                            onClick = {
                                val from = groupChatSearchDays?.let { days ->
                                    System.currentTimeMillis() - days.toLong() * 24L * 60L * 60L * 1000L
                                }
                                viewModel.searchGroupChatMessages(
                                    groupId = targetGroupId,
                                    query = groupChatSearchQuery,
                                    senderId = groupChatSearchSenderId,
                                    fromTimestamp = from
                                )
                            },
                            enabled = targetGroupId.isNotBlank() &&
                                groupChatSearchQuery.trim().length >= 2 &&
                                !groupChatSearchState.isLoading,
                            modifier = Modifier.fillMaxWidth().testTag("group_chat_search_submit"),
                            colors = ButtonDefaults.buttonColors(containerColor = CyanAccent),
                            shape = RoundedCornerShape(10.dp)
                        ) {
                            if (groupChatSearchState.isLoading) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(17.dp),
                                    color = TextOnAccent,
                                    strokeWidth = 2.dp
                                )
                                Spacer(Modifier.width(8.dp))
                            }
                            Text(stringResource(R.string.group_chat_search_action), color = TextOnAccent)
                        }

                        if (groupChatSearchState.error != null) {
                            Text(
                                groupChatSearchState.error.orEmpty(),
                                color = RubyRed,
                                fontSize = tanweerTextSize(11f)
                            )
                        }
                        if (groupChatSearchState.cachedOnly) {
                            Text(
                                stringResource(R.string.group_chat_search_local_notice),
                                color = WarmAmber,
                                fontSize = tanweerTextSize(10f)
                            )
                        }
                        if (!groupChatSearchState.isLoading &&
                            groupChatSearchState.query.isNotBlank() &&
                            groupChatSearchState.messages.isEmpty() &&
                            groupChatSearchState.error == null
                        ) {
                            Text(
                                stringResource(R.string.group_chat_search_no_results),
                                color = TextSecondary,
                                modifier = Modifier.fillMaxWidth(),
                                textAlign = TextAlign.Center
                            )
                        }
                        if (groupChatSearchState.messages.isNotEmpty()) {
                            Text(
                                stringResource(
                                    R.string.group_chat_search_result_count,
                                    groupChatSearchState.messages.size
                                ),
                                color = CyanAccent,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = tanweerTextSize(11f)
                            )
                            LazyColumn(
                                modifier = Modifier.fillMaxWidth().heightIn(max = 300.dp),
                                verticalArrangement = Arrangement.spacedBy(7.dp)
                            ) {
                                items(
                                    groupChatSearchState.messages,
                                    key = { "group-search-" + it.id }
                                ) { result ->
                                    Card(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable {
                                                showGroupChatSearch = false
                                                viewModel.navigateToGroupChatMessage(targetGroupId, result.id)
                                            }
                                            .testTag("group_chat_search_result_" + result.id),
                                        colors = CardDefaults.cardColors(containerColor = MidnightBackground),
                                        border = BorderStroke(1.dp, GlassBorderSubtle),
                                        shape = RoundedCornerShape(11.dp)
                                    ) {
                                        Column(
                                            modifier = Modifier.padding(10.dp),
                                            verticalArrangement = Arrangement.spacedBy(4.dp)
                                        ) {
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Text(
                                                    result.senderName,
                                                    color = CyanAccent,
                                                    fontWeight = FontWeight.Bold,
                                                    fontSize = tanweerTextSize(11f),
                                                    modifier = Modifier.weight(1f),
                                                    maxLines = 1
                                                )
                                                Text(
                                                    android.text.format.DateFormat.getMediumDateFormat(context)
                                                        .format(java.util.Date(result.timestamp)),
                                                    color = TextMuted,
                                                    fontSize = tanweerTextSize(9f)
                                                )
                                            }
                                            val preview = result.text.ifBlank {
                                                result.attachmentFileName.orEmpty()
                                            }
                                            Text(
                                                preview.ifBlank { stringResource(R.string.group_chat_search_attachment_match) },
                                                color = TextPrimary,
                                                fontSize = tanweerTextSize(12f),
                                                maxLines = 3
                                            )
                                            result.attachmentFileName?.takeIf { it.isNotBlank() }?.let { name ->
                                                Text(
                                                    name,
                                                    color = TextSecondary,
                                                    fontSize = tanweerTextSize(10f)
                                                )
                                            }
                                        }
                                    }
                                }
                                if (groupChatSearchState.nextCursor != null && !groupChatSearchState.cachedOnly) {
                                    item(key = "group-chat-search-more") {
                                        OutlinedButton(
                                            onClick = viewModel::loadMoreGroupChatSearchMessages,
                                            enabled = !groupChatSearchState.isLoadingMore,
                                            modifier = Modifier.fillMaxWidth(),
                                            shape = RoundedCornerShape(9.dp)
                                        ) {
                                            if (groupChatSearchState.isLoadingMore) {
                                                CircularProgressIndicator(
                                                    modifier = Modifier.size(15.dp),
                                                    strokeWidth = 2.dp,
                                                    color = CyanAccent
                                                )
                                                Spacer(Modifier.width(7.dp))
                                            }
                                            Text(stringResource(R.string.group_chat_search_load_more))
                                        }
                                    }
                                }
                            }
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = {
                        showGroupChatSearch = false
                        viewModel.clearGroupChatSearch()
                    }) {
                        Text(stringResource(R.string.chat_group_close), color = CyanAccent)
                    }
                },
                containerColor = MidnightSurface,
                shape = RoundedCornerShape(18.dp)
            )
        }
        return
    }

    // -------------------------------------------------------------
    // MAIN GROUPS LIST (Tabs: مجموعاتي vs اكتشف)
    // -------------------------------------------------------------
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MidnightBackground)
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 16.dp),
            contentPadding = PaddingValues(top = 16.dp, bottom = 96.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Hero Banner with Canvas Community Wave
            item {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(22.dp))
                        .border(1.dp, CyanAccent.copy(alpha = 0.42f), RoundedCornerShape(22.dp))
                ) {
                    CanvasCommunityWaveBackdrop(
                        primaryColor = ElectricBlue,
                        secondaryColor = EmeraldGreen,
                        accentColor = WarmAmber,
                        modifier = Modifier.matchParentSize()
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        CanvasHexMedallion(color = CyanAccent, modifier = Modifier.size(46.dp)) {
                            Icon(Icons.Default.Groups, contentDescription = null, tint = CyanAccent, modifier = Modifier.size(22.dp))
                        }
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                text = stringResource(R.string.groups_header_title),
                                fontSize = tanweerTextSize(20f),
                                fontWeight = FontWeight.Black,
                                color = TextPrimary
                            )
                            Text(
                                text = stringResource(R.string.groups_header_subtitle),
                                fontSize = tanweerTextSize(12f),
                                color = TextSecondary
                            )
                        }
                    }
                }
            }

            // Separate private one-to-one inbox (fixed icons replacing mojibake).
            item {
                ColorfulGlassCard(
                    accentColor = PurpleAccent,
                    secondaryColor = WarmAmber,
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("groups_private_chats_card"),
                    onClick = { showPrivateChats = true },
                    contentPadding = 14.dp
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        CanvasHexMedallion(color = PurpleAccent, modifier = Modifier.size(42.dp)) {
                            Icon(Icons.Default.MarkChatUnread, contentDescription = null, tint = PurpleAccent, modifier = Modifier.size(20.dp))
                        }
                        Spacer(Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                stringResource(R.string.private_chat_title),
                                color = TextPrimary,
                                fontWeight = FontWeight.Bold,
                                fontSize = tanweerTextSize(14f)
                            )
                            Text(
                                stringResource(R.string.private_chat_subtitle),
                                color = TextSecondary,
                                fontSize = tanweerTextSize(11f)
                            )
                        }
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowForward,
                            contentDescription = stringResource(R.string.private_chat_title),
                            tint = WarmAmber
                        )
                    }
                }
            }

            // Tabs Selector
            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(MidnightSurface)
                        .border(1.dp, GlassBorderSubtle, RoundedCornerShape(16.dp))
                        .padding(4.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    GroupsTab.values().forEach { tab ->
                        val isSelected = activeTab == tab
                        val tabColor = if (tab == GroupsTab.MY_GROUPS) ElectricBlue else EmeraldGreen
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = 42.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(if (isSelected) tabColor else Color.Transparent)
                                .clickable { activeTab = tab }
                                .padding(vertical = 9.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = stringResource(tab.labelRes),
                                fontSize = tanweerTextSize(12f),
                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                color = if (isSelected) Color.White else TextSecondary
                            )
                        }
                    }
                }
            }

            // Search applies to both joined clubs and discoverable groups.
            item(key = "groups-search") {
                OutlinedTextField(
                    value = groupSearchQuery,
                    onValueChange = { groupSearchQuery = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    leadingIcon = {
                        Icon(Icons.Default.Search, contentDescription = null, tint = CyanAccent)
                    },
                    trailingIcon = {
                        if (groupSearchQuery.isNotEmpty()) {
                            IconButton(onClick = { groupSearchQuery = "" }) {
                                Icon(Icons.Default.Close, contentDescription = stringResource(R.string.groups_search_clear), tint = TextSecondary)
                            }
                        }
                    },
                    placeholder = {
                        Text(
                            stringResource(
                                if (activeTab == GroupsTab.MY_GROUPS) R.string.groups_search_my_placeholder
                                else R.string.groups_search_discover_placeholder
                            ),
                            fontSize = tanweerTextSize(11f),
                            color = TextMuted
                        )
                    },
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedContainerColor = MidnightSurface,
                        unfocusedContainerColor = GlassSurfaceLight,
                        focusedBorderColor = CyanAccent,
                        unfocusedBorderColor = GlassBorderSubtle,
                        focusedTextColor = TextPrimary,
                        unfocusedTextColor = TextPrimary,
                        cursorColor = CyanAccent
                    ),
                    shape = RoundedCornerShape(15.dp)
                )
            }

            if (activeTab == GroupsTab.MY_GROUPS) {
                val officialClassGroup = visibleMyGroups.find {
                    it.type == "CLASS" || it.id.startsWith("class_") || it.role == "OFFICIAL"
                }
                val sharedGroups = visibleMyGroups.filter { it.id != officialClassGroup?.id }

                if (officialClassGroup != null) {
                    item {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                modifier = Modifier.padding(bottom = 8.dp)
                            ) {
                                Text("👑", fontSize = tanweerTextSize(16f))
                                Text(
                                    text = stringResource(R.string.groups_official_badge_title),
                                    fontSize = tanweerTextSize(13f),
                                    fontWeight = FontWeight.Black,
                                    color = WarmAmber
                                )
                            }

                            ColorfulGlassCard(
                                accentColor = WarmAmber,
                                secondaryColor = EmeraldGreen,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(modifier = Modifier.fillMaxWidth()) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                                            CanvasHexMedallion(color = WarmAmber, modifier = Modifier.size(46.dp)) {
                                                Text(text = officialClassGroup.icon ?: "🏫", fontSize = tanweerTextSize(22f))
                                            }
                                            Spacer(modifier = Modifier.width(12.dp))
                                            Column {
                                                Text(
                                                    text = officialClassGroup.name,
                                                    fontSize = tanweerTextSize(16f),
                                                    fontWeight = FontWeight.Black,
                                                    color = TextPrimary
                                                )
                                                Text(
                                                    text = stringResource(R.string.groups_official_members_line, officialClassGroup.memberCount),
                                                    fontSize = tanweerTextSize(12f),
                                                    color = WarmAmber
                                                )
                                            }
                                        }
                                        GlassPill(
                                            text = stringResource(R.string.groups_official_active_pill),
                                            color = EmeraldGreen,
                                            bgColor = EmeraldGreen.copy(alpha = 0.16f)
                                        )
                                    }

                                    Text(
                                        text = officialClassGroup.description ?: stringResource(R.string.groups_official_default_desc),
                                        fontSize = tanweerTextSize(12f),
                                        color = TextSecondary,
                                        modifier = Modifier.padding(top = 8.dp)
                                    )

                                    Spacer(modifier = Modifier.height(12.dp))

                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        GlassButton(
                                            text = stringResource(R.string.groups_open_section_chat),
                                            icon = Icons.Default.Chat,
                                            onClick = { activeChatGroup = officialClassGroup },
                                            modifier = Modifier.weight(1f)
                                        )
                                        if (canManageGroupMembers(officialClassGroup)) {
                                            GlassOutlinedButton(
                                                text = stringResource(R.string.groups_manage_members),
                                                onClick = {
                                                    managingGroup = officialClassGroup
                                                    viewModel.loadGroupMembers(officialClassGroup.id)
                                                },
                                                modifier = Modifier.weight(1f)
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                item {
                    Text(
                        text = stringResource(R.string.groups_shared_heading, sharedGroups.size),
                        fontSize = tanweerTextSize(14f),
                        fontWeight = FontWeight.Bold,
                        color = TextSecondary,
                        modifier = Modifier.padding(top = 6.dp)
                    )
                }

                if (sharedGroups.isEmpty() && !hasAuthoritativeSnapshot(groupsSyncState)) {
                    item {
                        PendingSyncEmptyState(dataLabel = stringResource(R.string.groups_shared_label), syncState = groupsSyncState)
                    }
                } else if (sharedGroups.isEmpty()) {
                    item {
                        EmptyStateGlass(
                            title = stringResource(
                                if (groupSearchQuery.isBlank()) R.string.groups_empty_shared_title
                                else R.string.groups_empty_search_title
                            ),
                            subtitle = stringResource(
                                if (groupSearchQuery.isBlank()) R.string.groups_empty_shared_subtitle
                                else R.string.groups_empty_search_subtitle
                            ),
                            icon = "👥"
                        )
                    }
                } else {
                    items(sharedGroups, key = { it.id }) { group ->
                        val cardAccent = when {
                            group.chatPolicy == "STAFF_ONLY" -> PurpleAccent
                            group.visibility == "PRIVATE" -> WarmAmber
                            else -> EmeraldGreen
                        }
                        ColorfulGlassCard(
                            accentColor = cardAccent,
                            secondaryColor = ElectricBlue,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.fillMaxWidth()) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                                        CanvasHexMedallion(color = cardAccent, modifier = Modifier.size(42.dp)) {
                                            Text(text = group.icon ?: "👥", fontSize = tanweerTextSize(18f))
                                        }
                                        Spacer(modifier = Modifier.width(10.dp))
                                        Column {
                                            Text(
                                                text = group.name,
                                                fontSize = tanweerTextSize(14f),
                                                fontWeight = FontWeight.Bold,
                                                color = TextPrimary
                                            )
                                            Text(
                                                text = stringResource(
                                                    if (group.visibility == "PRIVATE") R.string.groups_member_line_private
                                                    else R.string.groups_member_line_public,
                                                    group.memberCount
                                                ),
                                                fontSize = tanweerTextSize(11f),
                                                color = TextSecondary
                                            )
                                            Text(
                                                text = stringResource(
                                                    if (group.chatPolicy == "STAFF_ONLY") R.string.groups_policy_staff_only
                                                    else R.string.groups_policy_members
                                                ),
                                                fontSize = tanweerTextSize(10f),
                                                color = TextMuted
                                            )
                                        }
                                    }
                                    GlassPill(
                                        text = stringResource(R.string.groups_active_member_pill),
                                        color = EmeraldGreen,
                                        bgColor = EmeraldGreen.copy(alpha = 0.16f)
                                    )
                                }

                                if (!group.description.isNullOrBlank()) {
                                    Text(
                                        text = group.description,
                                        fontSize = tanweerTextSize(12f),
                                        color = TextMuted,
                                        modifier = Modifier.padding(top = 6.dp)
                                    )
                                }

                                Spacer(modifier = Modifier.height(10.dp))

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    GlassButton(
                                        text = stringResource(R.string.groups_open_chat),
                                        icon = Icons.Default.Chat,
                                        color = cardAccent,
                                        onClick = { activeChatGroup = group },
                                        modifier = Modifier.weight(1f)
                                    )
                                    if (canManageGroupMembers(group)) {
                                        GlassOutlinedButton(
                                            text = stringResource(R.string.groups_manage_members),
                                            onClick = {
                                                managingGroup = group
                                                viewModel.loadGroupMembers(group.id)
                                            },
                                            modifier = Modifier.weight(1f)
                                        )
                                    }
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.End
                                ) {
                                    TextButton(
                                        onClick = {
                                            viewModel.leaveGroup(group.id) { success, message ->
                                                Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
                                                if (success) {
                                                    if (activeChatGroup?.id == group.id) activeChatGroup = null
                                                    if (selectedGroupId == group.id) activeTab = GroupsTab.MY_GROUPS
                                                }
                                            }
                                        },
                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                                    ) {
                                        Text(
                                            text = stringResource(R.string.groups_leave),
                                            fontSize = tanweerTextSize(10f),
                                            color = RubyRed
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            } else {
                if (canManageMembers) {
                    item {
                        GlassButton(
                            text = stringResource(R.string.groups_create_cta),
                            icon = Icons.Default.Add,
                            color = EmeraldGreen,
                            onClick = { showCreateGroupDialog = true },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }

                if (visibleDiscoverGroups.isEmpty() && !hasAuthoritativeSnapshot(groupsSyncState)) {
                    item {
                        PendingSyncEmptyState(dataLabel = stringResource(R.string.groups_discover_label), syncState = groupsSyncState)
                    }
                } else if (visibleDiscoverGroups.isEmpty()) {
                    item {
                        EmptyStateGlass(
                            title = stringResource(
                                if (groupSearchQuery.isBlank()) R.string.groups_empty_discover_title
                                else R.string.groups_empty_discover_search_title
                            ),
                            subtitle = stringResource(
                                if (groupSearchQuery.isBlank()) R.string.groups_empty_discover_subtitle
                                else R.string.groups_empty_discover_search_subtitle
                            ),
                            icon = "🔍"
                        )
                    }
                } else {
                    items(visibleDiscoverGroups, key = { it.id }) { group ->
                        val hasPendingRequest = group.membershipStatus == "PENDING"
                        val discoverAccent = when {
                            hasPendingRequest -> WarmAmber
                            group.visibility == "PRIVATE" -> PurpleAccent
                            else -> ElectricBlue
                        }
                        ColorfulGlassCard(
                            accentColor = discoverAccent,
                            secondaryColor = CyanAccent,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.fillMaxWidth()) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                                        CanvasHexMedallion(color = discoverAccent, modifier = Modifier.size(44.dp)) {
                                            Text(text = group.icon ?: "🌐", fontSize = tanweerTextSize(20f))
                                        }
                                        Spacer(modifier = Modifier.width(12.dp))
                                        Column {
                                            Text(
                                                text = group.name,
                                                fontSize = tanweerTextSize(15f),
                                                fontWeight = FontWeight.Bold,
                                                color = TextPrimary
                                            )
                                            val groupTypeLabel = when (group.visibility) {
                                                "PRIVATE" -> stringResource(R.string.groups_discover_private_desc)
                                                else -> if (group.chatPolicy == "STAFF_ONLY") {
                                                    stringResource(R.string.groups_discover_staff_desc)
                                                } else {
                                                    stringResource(R.string.groups_discover_public_desc)
                                                }
                                            }
                                            Text(
                                                text = stringResource(R.string.groups_discover_members_format, group.memberCount, groupTypeLabel),
                                                fontSize = tanweerTextSize(12f),
                                                color = discoverAccent
                                            )
                                            Text(
                                                text = stringResource(
                                                    if (group.chatPolicy == "STAFF_ONLY") R.string.groups_policy_staff_only
                                                    else R.string.groups_policy_members
                                                ),
                                                fontSize = tanweerTextSize(10f),
                                                color = TextSecondary
                                            )
                                        }
                                    }

                                    GlassPill(
                                        text = when {
                                            hasPendingRequest -> stringResource(R.string.groups_pill_pending)
                                            group.visibility == "PRIVATE" -> stringResource(R.string.groups_pill_private)
                                            else -> stringResource(R.string.groups_pill_public)
                                        },
                                        color = if (hasPendingRequest || group.visibility == "PRIVATE") WarmAmber else EmeraldGreen,
                                        bgColor = if (hasPendingRequest || group.visibility == "PRIVATE") AmberGlow else EmeraldGreen.copy(alpha = 0.16f)
                                    )
                                }

                                if (!group.description.isNullOrBlank()) {
                                    Text(
                                        text = group.description,
                                        fontSize = tanweerTextSize(12f),
                                        color = TextSecondary,
                                        modifier = Modifier.padding(top = 8.dp)
                                    )
                                }

                                Spacer(modifier = Modifier.height(10.dp))

                                val requiresApproval = group.visibility == "PRIVATE" || group.type == "CLASS"
                                val rejectedRequest = group.membershipStatus == "REJECTED"
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    GlassButton(
                                        text = when {
                                            hasPendingRequest -> stringResource(R.string.groups_join_pending)
                                            rejectedRequest -> stringResource(R.string.groups_join_retry)
                                            requiresApproval -> stringResource(R.string.groups_join_request)
                                            else -> stringResource(R.string.groups_join_direct)
                                        },
                                        icon = Icons.Default.GroupAdd,
                                        color = discoverAccent,
                                        enabled = !hasPendingRequest,
                                        onClick = {
                                            if (requiresApproval) {
                                                joinRequestGroup = group
                                                joinReasonText = ""
                                            } else {
                                                viewModel.joinGroup(
                                                    groupId = group.id,
                                                    onResult = { isSuccess, status, message ->
                                                        if (isSuccess) {
                                                            if (status == "ACTIVE") {
                                                                Toast.makeText(
                                                                    context,
                                                                    context.getString(R.string.groups_joined_toast, group.name),
                                                                    Toast.LENGTH_SHORT
                                                                ).show()
                                                                activeTab = GroupsTab.MY_GROUPS
                                                            } else {
                                                                Toast.makeText(
                                                                    context,
                                                                    context.getString(R.string.groups_request_sent_toast, group.name),
                                                                    Toast.LENGTH_LONG
                                                                ).show()
                                                            }
                                                        } else {
                                                            Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
                                                        }
                                                    }
                                                )
                                            }
                                        },
                                        modifier = Modifier.weight(1f)
                                    )
                                    if (canManageGroupMembers(group)) {
                                        GlassOutlinedButton(
                                            text = stringResource(R.string.groups_manage_requests),
                                            onClick = {
                                                managingGroup = group
                                                viewModel.loadGroupMembers(group.id)
                                            },
                                            modifier = Modifier.weight(1f)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // Join Reason Dialog for CLASS groups
        joinRequestGroup?.let { targetGroup ->
            AlertDialog(
                onDismissRequest = { if (!isSubmittingJoin) joinRequestGroup = null },
                title = {
                    Text(
                        stringResource(R.string.groups_join_dialog_title, targetGroup.name),
                        color = CyanAccent,
                        fontWeight = FontWeight.Bold,
                        fontSize = tanweerTextSize(16f)
                    )
                },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            stringResource(R.string.groups_join_dialog_subtitle),
                            fontSize = tanweerTextSize(12f),
                            color = TextSecondary
                        )
                        OutlinedTextField(
                            value = joinReasonText,
                            onValueChange = { value ->
                                if (value.length <= 500) joinReasonText = value
                            },
                            label = { Text(stringResource(R.string.groups_join_reason_label), fontSize = tanweerTextSize(11f)) },
                            supportingText = {
                                Text(
                                    text = "${joinReasonText.length}/500",
                                    fontSize = tanweerTextSize(9f),
                                    color = if (joinReasonText.length >= 500) WarmAmber else TextMuted
                                )
                            },
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(12.dp),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = CyanAccent,
                                unfocusedBorderColor = GlassBorder,
                                focusedTextColor = TextPrimary,
                                unfocusedTextColor = TextPrimary
                            ),
                            maxLines = 3
                        )
                    }
                },
                confirmButton = {
                    Button(
                        onClick = {
                            if (joinReasonText.isBlank()) {
                                Toast.makeText(context, context.getString(R.string.groups_join_reason_required), Toast.LENGTH_SHORT).show()
                                return@Button
                            }
                            isSubmittingJoin = true
                            viewModel.joinGroup(
                                groupId = targetGroup.id,
                                reason = joinReasonText.trim(),
                                onResult = { isSuccess, status, message ->
                                    isSubmittingJoin = false
                                    if (isSuccess) {
                                        joinRequestGroup = null
                                        if (status == "ACTIVE") {
                                            Toast.makeText(context, context.getString(R.string.groups_join_reason_success), Toast.LENGTH_SHORT).show()
                                            activeTab = GroupsTab.MY_GROUPS
                                        } else {
                                            Toast.makeText(context, context.getString(R.string.groups_join_reason_pending), Toast.LENGTH_LONG).show()
                                        }
                                    } else {
                                        Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
                                    }
                                }
                            )
                        },
                        enabled = !isSubmittingJoin &&
                            joinReasonText.isNotBlank() &&
                            joinReasonText.trim().isNotEmpty() &&
                            joinReasonText.length <= 500,
                        colors = ButtonDefaults.buttonColors(containerColor = CyanAccent)
                    ) {
                        if (isSubmittingJoin) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), color = TextOnAccent, strokeWidth = 2.dp)
                        } else {
                            Text(stringResource(R.string.groups_join_send_cta), color = TextOnAccent, fontWeight = FontWeight.Bold)
                        }
                    }
                },
                dismissButton = {
                    OutlinedButton(
                        onClick = { joinRequestGroup = null },
                        enabled = !isSubmittingJoin
                    ) {
                        Text(stringResource(R.string.groups_cancel), color = TextSecondary)
                    }
                },
                containerColor = MidnightSurface,
                shape = RoundedCornerShape(16.dp)
            )
        }

        // Create Public Group Dialog
        if (showCreateGroupDialog) {
            var newGroupName by remember { mutableStateOf("") }
            var newGroupDesc by remember { mutableStateOf("") }
            var newGroupIcon by remember { mutableStateOf("👥") }
            var newGroupVisibility by remember { mutableStateOf("PUBLIC") }
            var newGroupChatPolicy by remember { mutableStateOf("MEMBERS") }
            var isCreating by remember { mutableStateOf(false) }
            val iconsList = listOf("👥", "🔬", "📖", "🎨", "⚽", "💻", "💡", "🌐")

            AlertDialog(
                onDismissRequest = { if (!isCreating) showCreateGroupDialog = false },
                title = {
                    Text(stringResource(R.string.groups_create_title), color = CyanAccent, fontWeight = FontWeight.Bold, fontSize = tanweerTextSize(16f))
                },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(stringResource(R.string.groups_create_pick_icon), fontSize = tanweerTextSize(12f), color = TextSecondary)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            iconsList.forEach { ic ->
                                Box(
                                    modifier = Modifier
                                        .size(36.dp)
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(if (newGroupIcon == ic) CyanGlow else MidnightBackground)
                                        .border(1.dp, if (newGroupIcon == ic) CyanAccent else GlassBorderSubtle, RoundedCornerShape(8.dp))
                                        .clickable { newGroupIcon = ic },
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(ic, fontSize = tanweerTextSize(18f))
                                }
                            }
                        }

                        OutlinedTextField(
                            value = newGroupName,
                            onValueChange = { newGroupName = it },
                            label = { Text(stringResource(R.string.groups_create_name_label), fontSize = tanweerTextSize(11f)) },
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(12.dp),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = CyanAccent,
                                unfocusedBorderColor = GlassBorder,
                                focusedTextColor = TextPrimary,
                                unfocusedTextColor = TextPrimary
                            ),
                            singleLine = true
                        )

                        Text(stringResource(R.string.groups_create_type_label), fontSize = tanweerTextSize(12f), color = TextSecondary)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                            listOf(
                                "PUBLIC" to stringResource(R.string.groups_create_visibility_public),
                                "PRIVATE" to stringResource(R.string.groups_create_visibility_private)
                            ).forEach { (value, label) ->
                                Row(
                                    modifier = Modifier.weight(1f).clip(RoundedCornerShape(10.dp))
                                        .background(if (newGroupVisibility == value) CyanGlow else MidnightBackground)
                                        .border(1.dp, if (newGroupVisibility == value) CyanAccent else GlassBorderSubtle, RoundedCornerShape(10.dp))
                                        .clickable { newGroupVisibility = value }.padding(8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    RadioButton(
                                        selected = newGroupVisibility == value,
                                        onClick = { newGroupVisibility = value },
                                        colors = RadioButtonDefaults.colors(selectedColor = CyanAccent)
                                    )
                                    Text(label, fontSize = tanweerTextSize(10f), color = TextPrimary)
                                }
                            }
                        }

                        Text(stringResource(R.string.groups_create_policy_label), fontSize = tanweerTextSize(12f), color = TextSecondary)
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            listOf(
                                "MEMBERS" to stringResource(R.string.groups_create_policy_members),
                                "STAFF_ONLY" to stringResource(R.string.groups_create_policy_staff)
                            ).forEach { (value, label) ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(if (newGroupChatPolicy == value) CyanGlow else MidnightBackground)
                                        .border(
                                            1.dp,
                                            if (newGroupChatPolicy == value) CyanAccent else GlassBorderSubtle,
                                            RoundedCornerShape(10.dp)
                                        )
                                        .clickable { newGroupChatPolicy = value }
                                        .padding(horizontal = 9.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    RadioButton(
                                        selected = newGroupChatPolicy == value,
                                        onClick = { newGroupChatPolicy = value },
                                        colors = RadioButtonDefaults.colors(selectedColor = CyanAccent)
                                    )
                                    Text(
                                        text = label,
                                        fontSize = tanweerTextSize(11f),
                                        color = TextPrimary
                                    )
                                }
                            }
                        }

                        OutlinedTextField(
                            value = newGroupDesc,
                            onValueChange = { newGroupDesc = it },
                            label = { Text(stringResource(R.string.groups_create_desc_label), fontSize = tanweerTextSize(11f)) },
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(12.dp),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = CyanAccent,
                                unfocusedBorderColor = GlassBorder,
                                focusedTextColor = TextPrimary,
                                unfocusedTextColor = TextPrimary
                            ),
                            maxLines = 3
                        )
                    }
                },
                confirmButton = {
                    Button(
                        onClick = {
                            if (newGroupName.isBlank()) {
                                Toast.makeText(context, context.getString(R.string.groups_create_name_required), Toast.LENGTH_SHORT).show()
                                return@Button
                            }
                            isCreating = true
                            viewModel.createPublicGroup(
                                name = newGroupName.trim(),
                                description = newGroupDesc.trim().ifEmpty { null },
                                icon = newGroupIcon,
                                visibility = newGroupVisibility,
                                chatPolicy = newGroupChatPolicy
                            ) { success, msg ->
                                isCreating = false
                                if (success) {
                                    showCreateGroupDialog = false
                                    activeTab = GroupsTab.MY_GROUPS
                                    groupSearchQuery = ""
                                    Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                                } else {
                                    Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                                }
                            }
                        },
                        enabled = !isCreating,
                        colors = ButtonDefaults.buttonColors(containerColor = CyanAccent)
                    ) {
                        if (isCreating) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), color = TextOnAccent, strokeWidth = 2.dp)
                        } else {
                            Text(
                                stringResource(
                                    if (newGroupVisibility == "PRIVATE") R.string.groups_create_submit_private
                                    else R.string.groups_create_submit_public
                                ),
                                color = TextOnAccent,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                },
                dismissButton = {
                    OutlinedButton(
                        onClick = { showCreateGroupDialog = false },
                        enabled = !isCreating
                    ) {
                        Text(stringResource(R.string.groups_cancel), color = TextSecondary)
                    }
                },
                containerColor = MidnightSurface,
                shape = RoundedCornerShape(16.dp)
            )
        }

        editingMetadataGroup?.let { group ->
            AlertDialog(
                onDismissRequest = { if (!isSavingGroupMetadata) editingMetadataGroup = null },
                title = { Text(stringResource(R.string.group_info_update_title), color = TextPrimary) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        OutlinedTextField(
                            value = groupMetadataName,
                            onValueChange = { value ->
                                if (value.codePointCount(0, value.length) <= 60) groupMetadataName = value
                            },
                            label = { Text(stringResource(R.string.group_info_name)) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = groupMetadataDescription,
                            onValueChange = { value ->
                                if (value.codePointCount(0, value.length) <= 300) groupMetadataDescription = value
                            },
                            label = { Text(stringResource(R.string.group_info_description)) },
                            minLines = 2,
                            maxLines = 4,
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = groupMetadataIcon,
                            onValueChange = { value ->
                                if (value.codePointCount(0, value.length) <= 8) groupMetadataIcon = value
                            },
                            label = { Text(stringResource(R.string.group_info_icon)) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Text(
                            stringResource(R.string.group_info_invalid),
                            color = TextMuted,
                            fontSize = tanweerTextSize(10f)
                        )
                    }
                },
                confirmButton = {
                    TextButton(
                        enabled = !isSavingGroupMetadata &&
                            groupMetadataName.trim().codePointCount(0, groupMetadataName.trim().length) in 2..60 &&
                            groupMetadataDescription.codePointCount(0, groupMetadataDescription.length) <= 300 &&
                            groupMetadataIcon.codePointCount(0, groupMetadataIcon.length) <= 8,
                        onClick = {
                            isSavingGroupMetadata = true
                            viewModel.updateGroupMetadata(
                                groupId = group.id,
                                name = groupMetadataName,
                                description = groupMetadataDescription,
                                icon = groupMetadataIcon
                            ) { success, message ->
                                isSavingGroupMetadata = false
                                if (success) {
                                    activeChatGroup = group.copy(
                                        name = groupMetadataName.trim(),
                                        description = groupMetadataDescription.trim(),
                                        icon = groupMetadataIcon.trim()
                                    )
                                    editingMetadataGroup = null
                                    Toast.makeText(context, R.string.group_info_saved, Toast.LENGTH_SHORT).show()
                                } else {
                                    Toast.makeText(
                                        context,
                                        message.ifBlank { context.getString(R.string.group_info_save_failed) },
                                        Toast.LENGTH_SHORT
                                    ).show()
                                }
                            }
                        }
                    ) {
                        if (isSavingGroupMetadata) {
                            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                        } else {
                            Text(stringResource(R.string.group_info_save), color = CyanAccent)
                        }
                    }
                },
                dismissButton = {
                    TextButton(
                        enabled = !isSavingGroupMetadata,
                        onClick = { editingMetadataGroup = null }
                    ) {
                        Text(stringResource(R.string.chat_group_close))
                    }
                }
            )
        }

        // Group Members Management Dialog
        managingGroup?.let { grp ->
            GroupMembersManagementDialog(
                group = grp,
                membersResponse = groupMembersState.takeIf { groupMembersSnapshotGroupId == grp.id },
                isLoading = isGroupMembersLoading || groupMembersSnapshotGroupId != grp.id,
                viewOnly = !canManageGroupMembers(grp),
                errorMessage = groupMembersError,
                onRetry = { viewModel.loadGroupMembers(grp.id) },
                onDismiss = { managingGroup = null },
                onUpdateRole = { userId, newRole ->
                    viewModel.updateGroupMemberRole(userId, newRole, grp.id) { success, msg ->
                        Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                    }
                },
                onRemove = { userId, isBan ->
                    viewModel.removeGroupMember(userId, isBan, grp.id) { success, msg ->
                        Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                    }
                },
                onApproveJoin = { userId ->
                    viewModel.approveGroupJoinRequest(userId, grp.id) { success, msg ->
                        Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                    }
                },
                onRejectJoin = { userId ->
                    viewModel.rejectGroupJoinRequest(userId, grp.id) { success, msg ->
                        Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                    }
                }
            )
        }
    }
}

// -------------------------------------------------------------
// GROUP MEMBERS MANAGEMENT DIALOG
// -------------------------------------------------------------
@Composable
fun GroupMembersManagementDialog(
    group: GroupItem,
    membersResponse: com.magd.tanweer.data.model.GroupMembersResponse?,
    isLoading: Boolean = membersResponse == null,
    errorMessage: String? = null,
    onRetry: () -> Unit = {},
    onDismiss: () -> Unit,
    onUpdateRole: (userId: String, newRole: String) -> Unit,
    onRemove: (userId: String, isBan: Boolean) -> Unit,
    onApproveJoin: (userId: String) -> Unit,
    onRejectJoin: (userId: String) -> Unit = {},
    viewOnly: Boolean = false
) {
    val members = membersResponse?.members.orEmpty()
    val canManage = membersResponse?.canManageMembers == true && !viewOnly
    val pendingMembers = members.filter { it.status == "PENDING" }
    val activeMembers = members.filter { it.status == "ACTIVE" }
    val bannedMembers = members.filter { it.status == "BANNED" }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(group.icon ?: "👥", fontSize = tanweerTextSize(22f))
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = stringResource(
                            if (canManage) R.string.group_members_manage_title else R.string.group_members_view_title,
                            group.name
                        ),
                        color = CyanAccent,
                        fontWeight = FontWeight.Bold,
                        fontSize = tanweerTextSize(17f)
                    )
                    Text(
                        text = if (canManage) {
                            stringResource(R.string.group_members_active_count, activeMembers.size) + " | " +
                                stringResource(R.string.group_members_pending_count, pendingMembers.size)
                        } else {
                            stringResource(R.string.group_members_active_count, activeMembers.size)
                        },
                        color = TextSecondary,
                        fontSize = tanweerTextSize(11f)
                    )
                }
            }
        },
        text = {
            when {
                isLoading -> {
                    Box(
                        modifier = Modifier.fillMaxWidth().padding(24.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(24.dp),
                            color = CyanAccent,
                            strokeWidth = 2.dp
                        )
                    }
                }
                errorMessage != null -> {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(18.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(9.dp)
                    ) {
                        Text(errorMessage, color = RubyRed, fontSize = tanweerTextSize(12f))
                        GlassButton(text = stringResource(R.string.group_members_retry), onClick = onRetry)
                    }
                }
                membersResponse == null -> {
                    Text(
                        stringResource(R.string.group_members_not_loaded),
                        color = TextSecondary,
                        fontSize = tanweerTextSize(12f),
                        modifier = Modifier.padding(18.dp)
                    )
                }
                members.isEmpty() -> {
                    Box(
                        modifier = Modifier.fillMaxWidth().padding(24.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            stringResource(R.string.group_members_empty),
                            fontSize = tanweerTextSize(12f),
                            color = TextSecondary
                        )
                    }
                }
                else -> {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        if (members.size > 3) {
                            Text(
                                text = stringResource(R.string.group_members_scroll_hint),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("group_members_scroll_hint"),
                                color = TextMuted,
                                fontSize = tanweerTextSize(10f),
                                textAlign = androidx.compose.ui.text.style.TextAlign.End
                            )
                        }
                        LazyColumn(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 430.dp)
                                .testTag("group_members_list"),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        if (canManage && pendingMembers.isNotEmpty()) {
                            item(key = "pending-requests-heading") {
                                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            stringResource(R.string.group_members_pending_heading),
                                            color = WarmAmber,
                                            fontSize = tanweerTextSize(13f),
                                            fontWeight = FontWeight.Bold
                                        )
                                        GlassPill(
                                            text = stringResource(R.string.group_members_pending_badge, pendingMembers.size),
                                            color = WarmAmber,
                                            bgColor = AmberGlow
                                        )
                                    }
                                    Text(
                                        stringResource(R.string.group_members_pending_hint),
                                        color = TextSecondary,
                                        fontSize = tanweerTextSize(10f)
                                    )
                                }
                            }
                            items(pendingMembers, key = { "pending-${it.userId}" }) { member ->
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(11.dp))
                                        .background(AmberGlow.copy(alpha = 0.42f))
                                        .border(1.dp, WarmAmber.copy(alpha = 0.55f), RoundedCornerShape(11.dp))
                                        .padding(10.dp),
                                    verticalArrangement = Arrangement.spacedBy(7.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                member.fullName,
                                                fontSize = tanweerTextSize(13f),
                                                color = TextPrimary,
                                                fontWeight = FontWeight.Bold
                                            )
                                            member.phoneNumber?.let {
                                                Text(it, fontSize = tanweerTextSize(10f), color = TextMuted)
                                            }
                                            Text(
                                                stringResource(
                                                    R.string.group_members_grade_section,
                                                    member.gradeId,
                                                    member.sectionId
                                                ),
                                                fontSize = tanweerTextSize(10f),
                                                color = TextSecondary
                                            )
                                        }
                                        GlassPill(
                                            text = stringResource(R.string.group_members_waiting_pill),
                                            color = WarmAmber,
                                            bgColor = AmberGlow
                                        )
                                    }
                                    if (!member.requestReason.isNullOrBlank()) {
                                        Text(
                                            text = stringResource(R.string.group_members_request_reason, member.requestReason),
                                            fontSize = tanweerTextSize(11f),
                                            color = WarmAmber,
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clip(RoundedCornerShape(7.dp))
                                                .background(MidnightBackground.copy(alpha = 0.6f))
                                                .padding(8.dp)
                                        )
                                    } else {
                                        Text(
                                            stringResource(R.string.group_members_no_reason),
                                            fontSize = tanweerTextSize(10f),
                                            color = TextMuted
                                        )
                                    }
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Button(
                                            onClick = { onApproveJoin(member.userId) },
                                            modifier = Modifier.weight(1f).height(34.dp),
                                            contentPadding = PaddingValues(horizontal = 8.dp),
                                            shape = RoundedCornerShape(8.dp),
                                            colors = ButtonDefaults.buttonColors(containerColor = EmeraldGreen)
                                        ) {
                                            Text(stringResource(R.string.group_members_approve), fontSize = tanweerTextSize(11f), color = Color.White)
                                        }
                                        OutlinedButton(
                                            onClick = { onRejectJoin(member.userId) },
                                            modifier = Modifier.weight(1f).height(34.dp),
                                            contentPadding = PaddingValues(horizontal = 8.dp),
                                            shape = RoundedCornerShape(8.dp),
                                            border = BorderStroke(1.dp, RubyRed.copy(alpha = 0.7f))
                                        ) {
                                            Text(stringResource(R.string.group_members_reject), fontSize = tanweerTextSize(11f), color = RubyRed)
                                        }
                                    }
                                }
                            }
                        }

                        if (activeMembers.isNotEmpty()) {
                            item(key = "active-members-heading") {
                                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                    HorizontalDivider(color = GlassBorderSubtle, thickness = 0.7.dp)
                                    Text(
                                        stringResource(R.string.group_members_active_heading, activeMembers.size),
                                        color = CyanAccent,
                                        fontSize = tanweerTextSize(13f),
                                        fontWeight = FontWeight.Bold,
                                        modifier = Modifier.padding(top = 5.dp)
                                    )
                                }
                            }
                            items(activeMembers, key = { "active-${it.userId}" }) { member ->
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(MidnightBackground)
                                        .border(1.dp, GlassBorderSubtle, RoundedCornerShape(10.dp))
                                        .padding(10.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                member.fullName,
                                                modifier = Modifier.testTag("group_member_name_${member.userId}"),
                                                fontSize = tanweerTextSize(13f),
                                                fontWeight = FontWeight.Bold,
                                                color = TextPrimary
                                            )
                                            member.phoneNumber?.let {
                                                Text(it, fontSize = tanweerTextSize(10f), color = TextMuted)
                                            }
                                        }
                                        val roleLabel = stringResource(
                                            when (member.memberRole) {
                                                "ADMIN" -> R.string.group_members_role_admin
                                                "TEACHER" -> R.string.group_members_role_teacher
                                                "MODERATOR" -> R.string.group_members_role_moderator
                                                else -> R.string.group_members_role_student
                                            }
                                        )
                                        GlassPill(
                                            text = roleLabel,
                                            color = CyanAccent,
                                            bgColor = CyanGlow
                                        )
                                    }
                                    if (canManage) {
                                        HorizontalDivider(color = GlassBorderSubtle, thickness = 0.5.dp)
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .testTag("group_member_actions_${member.userId}"),
                                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                                        ) {
                                            if (member.memberRole == "STUDENT") {
                                                OutlinedButton(
                                                    onClick = { onUpdateRole(member.userId, "MODERATOR") },
                                                    modifier = Modifier
                                                        .weight(1f)
                                                        .height(30.dp)
                                                        .testTag("group_member_promote_${member.userId}"),
                                                    contentPadding = PaddingValues(horizontal = 3.dp),
                                                    shape = RoundedCornerShape(7.dp)
                                                ) {
                                                    Text(stringResource(R.string.group_members_promote), fontSize = tanweerTextSize(9f), color = CyanAccent)
                                                }
                                            } else if (member.memberRole == "MODERATOR") {
                                                OutlinedButton(
                                                    onClick = { onUpdateRole(member.userId, "STUDENT") },
                                                    modifier = Modifier.weight(1f).height(30.dp),
                                                    contentPadding = PaddingValues(horizontal = 3.dp),
                                                    shape = RoundedCornerShape(7.dp)
                                                ) {
                                                    Text(stringResource(R.string.group_members_demote), fontSize = tanweerTextSize(9f), color = TextSecondary)
                                                }
                                            }
                                            OutlinedButton(
                                                onClick = { onRemove(member.userId, false) },
                                                modifier = Modifier
                                                    .weight(0.75f)
                                                    .height(30.dp)
                                                    .testTag("group_member_remove_${member.userId}"),
                                                contentPadding = PaddingValues(horizontal = 3.dp),
                                                shape = RoundedCornerShape(7.dp)
                                            ) {
                                                Text(stringResource(R.string.group_members_remove), fontSize = tanweerTextSize(9f), color = RubyRed)
                                            }
                                            OutlinedButton(
                                                onClick = { onRemove(member.userId, true) },
                                                modifier = Modifier
                                                    .weight(0.75f)
                                                    .height(30.dp)
                                                    .testTag("group_member_ban_${member.userId}"),
                                                contentPadding = PaddingValues(horizontal = 3.dp),
                                                shape = RoundedCornerShape(7.dp)
                                            ) {
                                                Text(stringResource(R.string.group_members_ban), fontSize = tanweerTextSize(9f), color = RubyRed)
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        if (canManage && bannedMembers.isNotEmpty()) {
                            item(key = "banned-members-heading") {
                                Text(
                                    stringResource(R.string.group_members_banned_heading, bannedMembers.size),
                                    color = RubyRed,
                                    fontSize = tanweerTextSize(12f),
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.padding(top = 7.dp)
                                )
                            }
                            items(bannedMembers, key = { "banned-${it.userId}" }) { member ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(9.dp))
                                        .background(RubyRed.copy(alpha = 0.08f))
                                        .border(1.dp, RubyRed.copy(alpha = 0.35f), RoundedCornerShape(9.dp))
                                        .padding(10.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(member.fullName, color = TextPrimary, fontSize = tanweerTextSize(12f), fontWeight = FontWeight.Bold)
                                        member.phoneNumber?.let { Text(it, color = TextMuted, fontSize = tanweerTextSize(10f)) }
                                    }
                                    GlassPill(text = stringResource(R.string.group_members_banned_pill), color = RubyRed, bgColor = RubyRed.copy(alpha = 0.12f))
                                }
                            }
                        }
                    }
                    }
                }
            }
        },
        confirmButton = {
            GlassButton(text = stringResource(R.string.group_members_close), onClick = onDismiss)
        },
        containerColor = MidnightSurface,
        shape = RoundedCornerShape(18.dp)
    )
}
