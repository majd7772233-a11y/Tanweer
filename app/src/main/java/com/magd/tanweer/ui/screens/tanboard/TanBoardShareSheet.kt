package com.magd.tanweer.ui.screens.tanboard

import android.widget.Toast
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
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
import com.magd.tanweer.data.remote.NetworkModule
import com.magd.tanweer.data.tanboard.TanBoardRepository
import com.magd.tanweer.data.tanboard.TanBoardShareMode
import com.magd.tanweer.data.tanboard.TanBoardShareSessionDto
import com.magd.tanweer.ui.components.GlassCard
import com.magd.tanweer.ui.theme.*
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TanBoardShareSheet(
    activeBoard: TanBoardEntity?,
    userRole: Role,
    repository: TanBoardRepository,
    capturedExternalRoomCode: String? = null,
    capturedExternalShareUrl: String? = null,
    onOpenExternalShareUrl: (String) -> Unit = {},
    onSessionChanged: (TanBoardShareSessionDto?) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val canHost = userRole == Role.TEACHER || userRole == Role.ADMIN

    var assignments by remember { mutableStateOf<List<TeacherAssignmentItem>>(emptyList()) }
    var selectedAssignment by remember { mutableStateOf<TeacherAssignmentItem?>(null) }
    var selectedMode by remember { mutableStateOf(TanBoardShareMode.fromApi(activeBoard?.shareMode)) }
    var activeSession by remember { mutableStateOf<TanBoardShareSessionDto?>(null) }
    var participantCount by remember { mutableIntStateOf(0) }
    var isBusy by remember { mutableStateOf(false) }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(activeBoard?.id, activeBoard?.activeSessionId, canHost) {
        if (canHost) {
            runCatching {
                val res = NetworkModule.apiService.getMyTeacherAssignments()
                if (res.isSuccessful) {
                    assignments = res.body()?.assignments.orEmpty()
                    if (selectedAssignment == null) selectedAssignment = assignments.firstOrNull()
                }
            }
        }
        val sid = activeBoard?.activeSessionId
        if (!sid.isNullOrBlank()) {
            repository.getSessionDetail(sid).onSuccess { detail ->
                activeSession = detail.session
                participantCount = detail.participants.size
                detail.session?.let { selectedMode = TanBoardShareMode.fromApi(it.mode) }
            }
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MidnightSurface,
        contentColor = TextPrimary
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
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

            Text(
                stringResource(R.string.tanboard_share_external_note),
                fontSize = tanweerTextSize(11f),
                color = TextSecondary
            )

            if (!capturedExternalRoomCode.isNullOrBlank()) {
                GlassCard(modifier = Modifier.fillMaxWidth(), borderColor = CyanAccent) {
                    Text(
                        stringResource(R.string.tanboard_share_auto_captured, capturedExternalRoomCode),
                        fontSize = tanweerTextSize(12f),
                        fontWeight = FontWeight.SemiBold,
                        color = CyanAccent
                    )
                }
            }

            if (activeSession != null && activeSession?.status == "ACTIVE") {
                GlassCard(modifier = Modifier.fillMaxWidth(), borderColor = EmeraldGreen) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            stringResource(R.string.tanboard_share_active_code, activeSession?.externalRoomCode ?: activeSession?.joinCode.orEmpty()),
                            fontSize = tanweerTextSize(16f),
                            fontWeight = FontWeight.Black,
                            color = EmeraldGreen
                        )
                        Text(
                            stringResource(R.string.tanboard_share_participants, participantCount),
                            fontSize = tanweerTextSize(12f),
                            color = TextSecondary
                        )
                        val openUrl = activeSession?.externalShareUrl ?: capturedExternalShareUrl
                        if (!openUrl.isNullOrBlank()) {
                            OutlinedButton(
                                onClick = { onOpenExternalShareUrl(openUrl) },
                                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("tanboard_open_live_room_btn")
                            ) {
                                Text(stringResource(R.string.tanboard_share_open_live_btn))
                            }
                        }
                    }
                }
            }

            // Mode selector
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val modes = listOf(
                    TanBoardShareMode.VIEW_ONLY to R.string.tanboard_share_mode_view,
                    TanBoardShareMode.INTERACTIVE to R.string.tanboard_share_mode_interactive,
                    TanBoardShareMode.COLLABORATIVE to R.string.tanboard_share_mode_collab
                )
                modes.forEach { (mode, labelRes) ->
                    FilterChip(
                        selected = selectedMode == mode,
                        onClick = {
                            selectedMode = mode
                            val sid = activeSession?.id
                            val bid = activeBoard?.id
                            if (sid != null && bid != null && activeSession?.status == "ACTIVE") {
                                scope.launch {
                                    isBusy = true
                                    repository.updateShareMode(sid, bid, mode)
                                        .onSuccess {
                                            activeSession = it
                                            onSessionChanged(it)
                                        }
                                        .onFailure { errorMsg = it.message }
                                    isBusy = false
                                }
                            }
                        },
                        label = { Text(stringResource(labelRes), fontSize = tanweerTextSize(11f)) },
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("tanboard_mode_${mode.apiValue.lowercase()}")
                    )
                }
            }

            if (activeSession == null || activeSession?.status != "ACTIVE") {
                if (assignments.isEmpty()) {
                    Text(
                        stringResource(R.string.tanboard_share_no_assignment),
                        fontSize = tanweerTextSize(12f),
                        color = WarmAmber
                    )
                } else {
                    assignments.forEach { item ->
                        val isSelected = selectedAssignment?.groupId == item.groupId && selectedAssignment?.subjectId == item.subjectId
                        GlassCard(
                            modifier = Modifier.fillMaxWidth(),
                            borderColor = if (isSelected) CyanAccent else GlassBorder,
                            onClick = { selectedAssignment = item }
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                RadioButton(selected = isSelected, onClick = { selectedAssignment = item })
                                Column {
                                    Text(item.groupName, fontWeight = FontWeight.Bold, color = TextPrimary, fontSize = tanweerTextSize(13f))
                                    Text(item.subjectName, color = TextSecondary, fontSize = tanweerTextSize(11f))
                                }
                            }
                        }
                    }
                }
            }

            if (!errorMsg.isNullOrBlank()) {
                Text(errorMsg.orEmpty(), color = RubyRed, fontSize = tanweerTextSize(12f))
            }

            if (activeSession != null && activeSession?.status == "ACTIVE") {
                Button(
                    onClick = {
                        val sid = activeSession?.id ?: return@Button
                        val bid = activeBoard?.id ?: return@Button
                        scope.launch {
                            isBusy = true
                            repository.closeShareSession(sid, bid)
                                .onSuccess {
                                    activeSession = null
                                    onSessionChanged(null)
                                    Toast.makeText(context, context.getString(R.string.tanboard_share_stopped_toast), Toast.LENGTH_SHORT).show()
                                }
                                .onFailure { errorMsg = it.message }
                            isBusy = false
                        }
                    },
                    enabled = !isBusy,
                    colors = ButtonDefaults.buttonColors(containerColor = RubyRed, contentColor = TextPrimary),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("tanboard_stop_share_btn")
                ) {
                    Icon(Icons.Default.StopCircle, contentDescription = null)
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.tanboard_share_stop_btn))
                }
            } else {
                Button(
                    onClick = {
                        val board = activeBoard ?: return@Button
                        val assignment = selectedAssignment ?: return@Button
                        scope.launch {
                            isBusy = true
                            errorMsg = null
                            val result = if (!capturedExternalRoomCode.isNullOrBlank()) {
                                repository.registerGatewayRoom(
                                    boardId = board.id,
                                    groupId = assignment.groupId,
                                    subjectId = assignment.subjectId,
                                    mode = selectedMode,
                                    externalRoomCode = capturedExternalRoomCode,
                                    externalShareUrl = capturedExternalShareUrl
                                )
                            } else {
                                repository.createShareSession(
                                    boardId = board.id,
                                    groupId = assignment.groupId,
                                    subjectId = assignment.subjectId,
                                    mode = selectedMode
                                )
                            }
                            result
                                .onSuccess {
                                    activeSession = it
                                    participantCount = 1
                                    onSessionChanged(it)
                                    Toast.makeText(context, context.getString(R.string.tanboard_share_started_toast), Toast.LENGTH_SHORT).show()
                                }
                                .onFailure { errorMsg = it.message }
                            isBusy = false
                        }
                    },
                    enabled = !isBusy && selectedAssignment != null && activeBoard != null,
                    colors = ButtonDefaults.buttonColors(containerColor = CyanAccent, contentColor = MidnightBackground),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("tanboard_start_share_btn")
                ) {
                    Icon(Icons.Default.Share, contentDescription = null)
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.tanboard_share_start_btn), fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}
