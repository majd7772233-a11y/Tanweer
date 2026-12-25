package com.magd.tanweer.ui.screens.tanboard

import android.widget.Toast
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.OpenInBrowser
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.StopCircle
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.magd.tanweer.R
import com.magd.tanweer.data.local.TanBoardEntity
import com.magd.tanweer.data.model.Role
import com.magd.tanweer.data.model.TeacherAssignmentItem
import com.magd.tanweer.data.tanboard.TanBoardRepository
import com.magd.tanweer.data.tanboard.TanBoardShareSessionDto
import com.magd.tanweer.data.tanboard.TanBoardShareStage
import com.magd.tanweer.ui.components.GlassCard
import com.magd.tanweer.ui.theme.*
import kotlinx.coroutines.launch

/**
 * TanBoard classroom sharing sheet strictly backed by the official external Spahboard origin.
 *
 * - NEVER creates a fake internal sharing session when no real external room exists.
 * - Does NOT display or enforce Tanweer-side sharing modes; Spahboard UI is the sole authority
 *   for VIEW_ONLY / INTERACTIVE / COLLABORATIVE modes and external room lifecycle.
 * - Honestly communicates that:
 *   1. Local TanBoard Room snapshots are independent of external Spahboard rooms.
 *   2. The 4-hour TTL applies to Tanweer student-list visibility only.
 *   3. Closing/removing a link from Tanweer hides it only and does NOT close Spahboard.
 * - Preserves [capturedExternalRoomCode] across failures/restarts with explicit retry & discard.
 * - Reports `registrationCount` strictly as recorded join requests in Tanweer (never live presence).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TanBoardShareSheet(
    activeBoard: TanBoardEntity?,
    userRole: Role,
    repository: TanBoardRepository,
    assignments: List<TeacherAssignmentItem>,
    assignmentsLoading: Boolean = false,
    assignmentsError: String? = null,
    capturedExternalRoomCode: String? = null,
    capturedExternalShareUrl: String? = null,
    registrationError: String? = null,
    shareStage: TanBoardShareStage = TanBoardShareStage.IDLE,
    onRetryAssignments: () -> Unit = {},
    onDiscardPendingRoom: () -> Unit = {},
    onRequestCreateOfficialRoom: () -> Unit = {},
    onOpenExternalShareUrl: (String, String?) -> Unit = { _, _ -> },
    onSessionChanged: (TanBoardShareSessionDto?) -> Unit,
    onRegistrationErrorChanged: (String?) -> Unit = {},
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val canHost = userRole == Role.TEACHER || userRole == Role.ADMIN

    var selectedAssignment by remember(assignments) {
        mutableStateOf(assignments.firstOrNull())
    }
    var activeSession by remember { mutableStateOf<TanBoardShareSessionDto?>(null) }
    var registrationCount by remember { mutableStateOf<Int?>(null) }
    var isBusy by remember { mutableStateOf(false) }
    var errorMsg by remember(registrationError) { mutableStateOf(registrationError) }

    LaunchedEffect(activeBoard?.id, activeBoard?.activeSessionId) {
        val sid = activeBoard?.activeSessionId
        if (!sid.isNullOrBlank()) {
            repository.getSessionDetail(sid).onSuccess { detail ->
                activeSession = detail.session
                registrationCount = detail.registrationCount
                    ?: detail.participants.count { it.userId != detail.session?.hostUserId }
            }
        }
    }

    val hasActiveSession = activeSession != null && activeSession?.status == "ACTIVE"
    val hasCapturedRoom = !capturedExternalRoomCode.isNullOrBlank()

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MidnightSurface,
        contentColor = TextPrimary
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                stringResource(R.string.tanboard_share_title),
                fontSize = tanweerTextSize(17f),
                fontWeight = FontWeight.Bold,
                color = CyanAccent
            )

            if (!canHost) {
                GlassCard(modifier = Modifier.fillMaxWidth(), borderColor = WarmAmber) {
                    Text(
                        stringResource(R.string.tanboard_share_teacher_only),
                        color = TextPrimary,
                        fontSize = tanweerTextSize(13f)
                    )
                }
                return@Column
            }

            // Honest authority & boundary notes (no Tanweer-side mode pill/enforcement)
            GlassCard(modifier = Modifier.fillMaxWidth(), borderColor = GlassBorder) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        stringResource(R.string.tanboard_share_external_note),
                        fontSize = tanweerTextSize(11f),
                        color = TextSecondary
                    )
                    Text(
                        stringResource(R.string.tanboard_share_mode_authority_note),
                        fontSize = tanweerTextSize(11f),
                        color = TextSecondary
                    )
                    Text(
                        stringResource(R.string.tanboard_share_snapshot_independent_note),
                        fontSize = tanweerTextSize(11f),
                        color = WarmAmber
                    )
                    Text(
                        stringResource(R.string.tanboard_share_ttl_note),
                        fontSize = tanweerTextSize(11f),
                        color = TextSecondary
                    )
                }
            }

            when {
                hasActiveSession -> {
                    val roomCode = activeSession?.externalRoomCode ?: capturedExternalRoomCode
                    GlassCard(modifier = Modifier.fillMaxWidth(), borderColor = EmeraldGreen) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                stringResource(R.string.tanboard_share_active_code, roomCode.orEmpty()),
                                fontSize = tanweerTextSize(16f),
                                fontWeight = FontWeight.Black,
                                color = EmeraldGreen
                            )
                            registrationCount?.let { count ->
                                Text(
                                    stringResource(R.string.tanboard_share_reg_requests_count, count),
                                    fontSize = tanweerTextSize(12f),
                                    color = TextSecondary
                                )
                            }
                            Text(
                                stringResource(R.string.tanboard_share_close_does_not_close_ext_note),
                                fontSize = tanweerTextSize(11f),
                                color = TextSecondary
                            )
                            val openUrl = activeSession?.externalShareUrl ?: capturedExternalShareUrl
                            if (!openUrl.isNullOrBlank()) {
                                OutlinedButton(
                                    onClick = { onOpenExternalShareUrl(openUrl, roomCode) },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 48.dp)
                                        .testTag("tanboard_open_live_room_btn")
                                ) {
                                    Icon(Icons.Default.OpenInBrowser, contentDescription = null)
                                    Spacer(Modifier.width(6.dp))
                                    Text(stringResource(R.string.tanboard_share_open_live_btn))
                                }
                            }
                        }
                    }

                    Button(
                        onClick = {
                            val sid = activeSession?.id ?: return@Button
                            val bid = activeBoard?.id ?: return@Button
                            scope.launch {
                                isBusy = true
                                repository.closeShareSession(sid, bid)
                                    .onSuccess {
                                        activeSession = null
                                        registrationCount = null
                                        onSessionChanged(null)
                                        Toast.makeText(
                                            context,
                                            context.getString(R.string.tanboard_share_stopped_toast),
                                            Toast.LENGTH_SHORT
                                        ).show()
                                    }
                                    .onFailure {
                                        errorMsg = it.message
                                        onRegistrationErrorChanged(it.message)
                                    }
                                isBusy = false
                            }
                        },
                        enabled = !isBusy,
                        colors = ButtonDefaults.buttonColors(containerColor = RubyRed, contentColor = TextPrimary),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("tanboard_stop_share_btn")
                    ) {
                        Icon(Icons.Default.StopCircle, contentDescription = null)
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.tanboard_share_end_registration_btn))
                    }
                }

                hasCapturedRoom -> {
                    val code = capturedExternalRoomCode.orEmpty()
                    GlassCard(
                        modifier = Modifier.fillMaxWidth(),
                        borderColor = if (!errorMsg.isNullOrBlank()) WarmAmber else CyanAccent
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(
                                if (!errorMsg.isNullOrBlank()) {
                                    stringResource(R.string.tanboard_share_reg_failed_note, code)
                                } else {
                                    stringResource(R.string.tanboard_share_auto_captured, code)
                                },
                                fontSize = tanweerTextSize(12f),
                                fontWeight = FontWeight.SemiBold,
                                color = if (!errorMsg.isNullOrBlank()) WarmAmber else CyanAccent
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                if (!capturedExternalShareUrl.isNullOrBlank()) {
                                    TextButton(
                                        onClick = { onOpenExternalShareUrl(capturedExternalShareUrl, code) },
                                        modifier = Modifier
                                            .heightIn(min = 48.dp)
                                            .testTag("tanboard_open_captured_room_btn")
                                    ) {
                                        Icon(Icons.Default.OpenInBrowser, contentDescription = null)
                                        Spacer(Modifier.width(6.dp))
                                        Text(stringResource(R.string.tanboard_share_open_live_btn), color = CyanAccent)
                                    }
                                }
                                TextButton(
                                    onClick = {
                                        errorMsg = null
                                        onDiscardPendingRoom()
                                    },
                                    modifier = Modifier
                                        .heightIn(min = 48.dp)
                                        .testTag("tanboard_discard_pending_room_btn")
                                ) {
                                    Icon(Icons.Default.Close, contentDescription = null, tint = RubyRed)
                                    Spacer(Modifier.width(4.dp))
                                    Text(stringResource(R.string.tanboard_share_discard_pending_btn), color = RubyRed)
                                }
                            }
                        }
                    }

                    when {
                        assignmentsLoading -> {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = CyanAccent)
                                Text(
                                    stringResource(R.string.tanboard_share_assignments_loading),
                                    fontSize = tanweerTextSize(12f),
                                    color = TextSecondary
                                )
                            }
                        }
                        !assignmentsError.isNullOrBlank() -> {
                            GlassCard(modifier = Modifier.fillMaxWidth(), borderColor = WarmAmber) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        stringResource(R.string.tanboard_share_assignments_error),
                                        fontSize = tanweerTextSize(12f),
                                        color = WarmAmber,
                                        modifier = Modifier.weight(1f)
                                    )
                                    TextButton(
                                        onClick = onRetryAssignments,
                                        modifier = Modifier.heightIn(min = 48.dp).testTag("tanboard_retry_assignments_btn")
                                    ) {
                                        Text(stringResource(R.string.tanboard_retry_btn), color = CyanAccent)
                                    }
                                }
                            }
                        }
                        assignments.isEmpty() -> {
                            Text(
                                stringResource(R.string.tanboard_share_no_assignment),
                                fontSize = tanweerTextSize(12f),
                                color = WarmAmber
                            )
                        }
                        else -> {
                            assignments.forEach { item ->
                                val isSelected = selectedAssignment?.groupId == item.groupId &&
                                    selectedAssignment?.subjectId == item.subjectId
                                GlassCard(
                                    modifier = Modifier.fillMaxWidth(),
                                    borderColor = if (isSelected) CyanAccent else GlassBorder,
                                    onClick = { selectedAssignment = item }
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        RadioButton(selected = isSelected, onClick = { selectedAssignment = item })
                                        Column {
                                            Text(
                                                item.groupName,
                                                fontWeight = FontWeight.Bold,
                                                color = TextPrimary,
                                                fontSize = tanweerTextSize(13f)
                                            )
                                            Text(
                                                item.subjectName,
                                                color = TextSecondary,
                                                fontSize = tanweerTextSize(11f)
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    if (!errorMsg.isNullOrBlank()) {
                        Text(
                            stringResource(R.string.tanboard_share_js_failed_msg),
                            color = RubyRed,
                            fontSize = tanweerTextSize(12f)
                        )
                    }

                    Button(
                        onClick = {
                            val board = activeBoard ?: return@Button
                            val assignment = selectedAssignment ?: return@Button
                            scope.launch {
                                isBusy = true
                                errorMsg = null
                                onRegistrationErrorChanged(null)
                                repository.registerGatewayRoom(
                                    boardId = board.id,
                                    groupId = assignment.groupId,
                                    subjectId = assignment.subjectId,
                                    externalRoomCode = code,
                                    externalShareUrl = capturedExternalShareUrl
                                )
                                    .onSuccess {
                                        activeSession = it
                                        registrationCount = 0
                                        onSessionChanged(it)
                                        onRegistrationErrorChanged(null)
                                        Toast.makeText(
                                            context,
                                            context.getString(R.string.tanboard_share_started_toast),
                                            Toast.LENGTH_SHORT
                                        ).show()
                                    }
                                    .onFailure {
                                        errorMsg = it.message
                                        onRegistrationErrorChanged(it.message)
                                    }
                                isBusy = false
                            }
                        },
                        enabled = !isBusy && selectedAssignment != null && activeBoard != null,
                        colors = ButtonDefaults.buttonColors(containerColor = CyanAccent, contentColor = MidnightBackground),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("tanboard_retry_register_btn")
                    ) {
                        Icon(if (!errorMsg.isNullOrBlank()) Icons.Default.Refresh else Icons.Default.Share, contentDescription = null)
                        Spacer(Modifier.width(6.dp))
                        Text(
                            stringResource(
                                if (!errorMsg.isNullOrBlank()) R.string.tanboard_share_retry_register_btn
                                else R.string.tanboard_share_register_btn
                            ),
                            fontWeight = FontWeight.Bold
                        )
                    }
                }

                else -> {
                    GlassCard(modifier = Modifier.fillMaxWidth(), borderColor = GlassBorder) {
                        Text(
                            stringResource(R.string.tanboard_share_awaiting_room_note),
                            fontSize = tanweerTextSize(12f),
                            color = TextSecondary
                        )
                    }

                    if (!errorMsg.isNullOrBlank()) {
                        Text(
                            stringResource(R.string.tanboard_share_js_failed_msg),
                            color = RubyRed,
                            fontSize = tanweerTextSize(12f)
                        )
                    }

                    Button(
                        onClick = onRequestCreateOfficialRoom,
                        enabled = !isBusy && activeBoard != null && shareStage != TanBoardShareStage.GENERATING_ROOM,
                        colors = ButtonDefaults.buttonColors(containerColor = CyanAccent, contentColor = MidnightBackground),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("tanboard_create_official_room_btn")
                    ) {
                        Icon(Icons.Default.Share, contentDescription = null)
                        Spacer(Modifier.width(6.dp))
                        Text(
                            stringResource(R.string.tanboard_share_create_official_btn),
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        }
    }
}
