package com.magd.tanweer.ui.screens.tanboard

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.magd.tanweer.R
import com.magd.tanweer.data.local.TanBoardEntity
import com.magd.tanweer.data.tanboard.TanBoardActiveRoomDto
import com.magd.tanweer.ui.components.GlassCard
import com.magd.tanweer.ui.components.GlassPill
import com.magd.tanweer.ui.theme.*

/**
 * Displays the user's local TanBoard boards and registered external Spahboard rooms.
 *
 * - No legacy `sharedSessions` fallback is rendered.
 * - Only rooms with `hasExternalRoom == true` are shown as joinable.
 * - Never displays a Tanweer-side `mode`; Spahboard UI is the sole authority for modes.
 * - Displays explicit loading, empty, and error+retry states while keeping the last
 *   successful room list visible if polling temporarily fails.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TanBoardBoardsSheet(
    boards: List<TanBoardEntity>,
    activeRooms: List<TanBoardActiveRoomDto> = emptyList(),
    activeRoomsLoading: Boolean = false,
    activeRoomsError: String? = null,
    activeBoardId: String,
    onSelectBoard: (TanBoardEntity) -> Unit,
    onCreateBoard: (title: String) -> Unit,
    onDeleteBoard: (TanBoardEntity) -> Unit,
    onJoinActiveRoom: (TanBoardActiveRoomDto) -> Unit = {},
    onRetryActiveRooms: () -> Unit = {},
    onDismiss: () -> Unit
) {
    val defaultTitle = stringResource(R.string.tanboard_new_board_default)
    var showCreateDialog by remember { mutableStateOf(false) }
    var newTitle by remember { mutableStateOf(defaultTitle) }

    val externalRooms = remember(activeRooms) {
        activeRooms.filter { it.hasExternalRoom }
    }

    if (showCreateDialog) {
        AlertDialog(
            onDismissRequest = { showCreateDialog = false },
            containerColor = MidnightSurface,
            title = { Text(stringResource(R.string.tanboard_new_board_btn), color = TextPrimary) },
            text = {
                OutlinedTextField(
                    value = newTitle,
                    onValueChange = { newTitle = it },
                    label = { Text(stringResource(R.string.tanboard_new_board_hint)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("tanboard_new_board_title_input")
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showCreateDialog = false
                        onCreateBoard(newTitle.ifBlank { defaultTitle })
                    },
                    modifier = Modifier.testTag("tanboard_create_board_confirm_btn")
                ) {
                    Text(stringResource(R.string.tanboard_create_btn))
                }
            },
            dismissButton = {
                TextButton(onClick = { showCreateDialog = false }) {
                    Text(stringResource(R.string.tanboard_cancel_btn), color = TextSecondary)
                }
            }
        )
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MidnightSurface,
        contentColor = TextPrimary
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 560.dp)
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        stringResource(R.string.tanboard_boards_title),
                        fontSize = tanweerTextSize(17f),
                        fontWeight = FontWeight.Bold,
                        color = CyanAccent
                    )
                    Button(
                        onClick = {
                            newTitle = defaultTitle
                            showCreateDialog = true
                        },
                        modifier = Modifier.heightIn(min = 48.dp).testTag("tanboard_new_board_btn"),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = CyanAccent, contentColor = MidnightBackground)
                    ) {
                        Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(stringResource(R.string.tanboard_new_board_btn), fontSize = tanweerTextSize(12f))
                    }
                }
            }

            item {
                Text(
                    stringResource(R.string.tanboard_shared_sessions_title),
                    fontSize = tanweerTextSize(13f),
                    fontWeight = FontWeight.Bold,
                    color = EmeraldGreen
                )
            }

            if (activeRoomsLoading && externalRooms.isEmpty()) {
                item {
                    GlassCard(modifier = Modifier.fillMaxWidth(), borderColor = GlassBorder) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                                color = CyanAccent
                            )
                            Text(
                                stringResource(R.string.tanboard_rooms_loading),
                                fontSize = tanweerTextSize(12f),
                                color = TextSecondary
                            )
                        }
                    }
                }
            }

            if (!activeRoomsError.isNullOrBlank()) {
                item {
                    GlassCard(
                        modifier = Modifier.fillMaxWidth().testTag("tanboard_rooms_error_card"),
                        borderColor = WarmAmber.copy(alpha = 0.7f)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                stringResource(R.string.tanboard_rooms_error, activeRoomsError),
                                fontSize = tanweerTextSize(11f),
                                color = WarmAmber,
                                modifier = Modifier.weight(1f).padding(end = 8.dp)
                            )
                            TextButton(
                                onClick = onRetryActiveRooms,
                                modifier = Modifier.heightIn(min = 48.dp).testTag("tanboard_rooms_retry_btn")
                            ) {
                                Text(stringResource(R.string.tanboard_retry_btn), color = CyanAccent)
                            }
                        }
                    }
                }
            }

            if (externalRooms.isNotEmpty()) {
                items(externalRooms, key = { "room_${it.sessionId}" }) { room ->
                    GlassCard(modifier = Modifier.fillMaxWidth(), borderColor = EmeraldGreen.copy(alpha = 0.6f)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(room.boardTitle, fontSize = tanweerTextSize(14f), fontWeight = FontWeight.Bold, color = TextPrimary)
                                val metaLeft = room.teacherName.ifBlank { room.subjectId }
                                val metaRight = room.groupName.ifBlank { room.groupId }
                                Text(
                                    stringResource(R.string.tanboard_share_room_meta, metaLeft, metaRight),
                                    fontSize = tanweerTextSize(11f),
                                    color = TextSecondary
                                )
                                GlassPill(
                                    text = stringResource(R.string.tanboard_room_registered_badge),
                                    color = EmeraldGreen,
                                    bgColor = EmeraldGreen.copy(alpha = 0.14f)
                                )
                            }
                            Button(
                                onClick = { onJoinActiveRoom(room) },
                                modifier = Modifier.heightIn(min = 48.dp).testTag("tanboard_join_room_${room.sessionId}")
                            ) {
                                Text(stringResource(R.string.tanboard_join_one_tap_btn))
                            }
                        }
                    }
                }
            } else if (!activeRoomsLoading && activeRoomsError.isNullOrBlank()) {
                item {
                    Text(
                        stringResource(R.string.tanboard_rooms_empty),
                        fontSize = tanweerTextSize(12f),
                        color = TextSecondary,
                        modifier = Modifier.padding(vertical = 4.dp)
                    )
                }
            }

            if (boards.isEmpty()) {
                item {
                    Text(
                        stringResource(R.string.tanboard_no_boards_empty),
                        fontSize = tanweerTextSize(13f),
                        color = TextSecondary,
                        modifier = Modifier.padding(vertical = 24.dp)
                    )
                }
            } else {
                items(boards, key = { it.id }) { board ->
                    val isSelected = board.id == activeBoardId
                    GlassCard(
                        modifier = Modifier.fillMaxWidth().testTag("tanboard_board_item_${board.id}"),
                        borderColor = if (isSelected) CyanAccent else GlassBorder,
                        onClick = { onSelectBoard(board) }
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(
                                    board.title,
                                    fontSize = tanweerTextSize(14f),
                                    fontWeight = FontWeight.Bold,
                                    color = if (isSelected) CyanAccent else TextPrimary
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        stringResource(R.string.tanboard_board_pages_meta, board.pageCount, board.version),
                                        fontSize = tanweerTextSize(11f),
                                        color = TextSecondary
                                    )
                                    val pillColor = when {
                                        board.hasConflict -> RubyRed
                                        board.isSynced -> EmeraldGreen
                                        else -> WarmAmber
                                    }
                                    val pillText = when {
                                        board.hasConflict -> stringResource(R.string.tanboard_status_conflict)
                                        board.isSynced -> stringResource(R.string.tanboard_board_synced)
                                        else -> stringResource(R.string.tanboard_board_local_only)
                                    }
                                    GlassPill(text = pillText, color = pillColor, bgColor = pillColor.copy(alpha = 0.14f))
                                }
                            }
                            IconButton(
                                onClick = { onDeleteBoard(board) },
                                modifier = Modifier.testTag("tanboard_delete_board_${board.id}")
                            ) {
                                Icon(
                                    Icons.Default.DeleteOutline,
                                    contentDescription = stringResource(R.string.tanboard_delete_btn),
                                    tint = RubyRed
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
