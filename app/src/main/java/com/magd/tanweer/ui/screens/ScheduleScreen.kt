package com.magd.tanweer.ui.screens

import android.widget.Toast
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.magd.tanweer.R
import com.magd.tanweer.data.model.Permission
import com.magd.tanweer.data.model.ScheduleSlot
import com.magd.tanweer.data.model.SyncState
import com.magd.tanweer.data.model.SchoolHierarchy
import com.magd.tanweer.data.model.SubjectItem
import com.magd.tanweer.data.model.getRoleEnum
import com.magd.tanweer.data.model.hasPermission
import com.magd.tanweer.ui.GroupSyncSource
import com.magd.tanweer.ui.TanweerViewModel
import com.magd.tanweer.ui.components.*
import com.magd.tanweer.ui.theme.*

val SCHEDULE_DAYS = listOf(
    0 to "الأحد",
    1 to "الإثنين",
    2 to "الثلاثاء",
    3 to "الأربعاء",
    4 to "الخميس"
)

val PERIOD_DEFAULT_TIMES = listOf(
    1 to ("08:00" to "08:45"),
    2 to ("08:50" to "09:35"),
    3 to ("09:40" to "10:25"),
    4 to ("10:45" to "11:30"),
    5 to ("11:35" to "12:20"),
    6 to ("12:25" to "01:10")
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ScheduleScreen(
    viewModel: TanweerViewModel
) {
    val context = LocalContext.current
    val currentUser by viewModel.currentUser.collectAsStateWithLifecycle()
    val selectedGroupId by viewModel.selectedGroupId.collectAsStateWithLifecycle()
    val activeGroupId = selectedGroupId.ifEmpty { currentUser?.defaultGroupId ?: "" }

    val allSlots by viewModel.repository.getAllScheduleSlots(activeGroupId)
        .collectAsStateWithLifecycle(initialValue = emptyList())

    val groupSyncScopeIds by viewModel.groupSyncScopeIds.collectAsStateWithLifecycle()
    val scheduleSyncState by viewModel.scheduleSyncState.collectAsStateWithLifecycle()
    val scopedScheduleSyncState = syncStateForScope(
        scheduleSyncState,
        groupSyncScopeIds[GroupSyncSource.SCHEDULE],
        activeGroupId
    )
    val hasScheduleSnapshot = allSlots.isNotEmpty() || hasAuthoritativeSnapshot(scopedScheduleSyncState)
    val scheduleProposals by viewModel.scheduleProposals.collectAsStateWithLifecycle()
    val scheduleProposalsGroupId by viewModel.scheduleProposalsGroupId.collectAsStateWithLifecycle()
    val scheduleProposalsSnapshotGroupId by viewModel.scheduleProposalsSnapshotGroupId.collectAsStateWithLifecycle()
    val scheduleProposalsSyncState by viewModel.scheduleProposalsSyncState.collectAsStateWithLifecycle()
    val scopedScheduleProposalsSyncState = syncStateForScope(scheduleProposalsSyncState, scheduleProposalsGroupId, activeGroupId)
    val hasScheduleProposalsSnapshot = isSnapshotForScope(scheduleProposalsSnapshotGroupId, activeGroupId)
    val activeScheduleProposals = if (hasScheduleProposalsSnapshot) scheduleProposals else emptyList()
    val scheduleVersion by viewModel.scheduleVersion.collectAsStateWithLifecycle()
    val scheduleMeta by viewModel.scheduleMeta.collectAsStateWithLifecycle()
    val scheduleMetaGroupId by viewModel.scheduleMetaGroupId.collectAsStateWithLifecycle()
    val scheduleMetaSnapshotGroupId by viewModel.scheduleMetaSnapshotGroupId.collectAsStateWithLifecycle()
    val scheduleMetaSyncState by viewModel.scheduleMetaSyncState.collectAsStateWithLifecycle()
    val scopedScheduleMetaSyncState = syncStateForScope(scheduleMetaSyncState, scheduleMetaGroupId, activeGroupId)
    val hasScheduleMetaSnapshot = isSnapshotForScope(scheduleMetaSnapshotGroupId, activeGroupId)
    val activeScheduleMeta = if (hasScheduleMetaSnapshot && scopedScheduleMetaSyncState !is SyncState.Error) scheduleMeta else null
    val activeScheduleVersion = if (hasScheduleMetaSnapshot) scheduleVersion else null

    val gradeSubjects = remember(currentUser?.gradeId) {
        viewModel.getScheduleSubjectsForCurrentGrade()
    }

    var selectedDayForList by remember {
        val todayIdx = TanweerViewModel.getDayOfWeekIndex()
        mutableIntStateOf(if (todayIdx < 0) 0 else todayIdx)
    }
    var isFullWeekView by remember { mutableStateOf(true) }

    // Selected cell for subject selection modal: (dayOfWeek, slotOrder)
    var activeEditingCell by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    var activeProposalCell by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    var isCopyDayDialogOpen by remember { mutableStateOf(false) }
    var isProposalsReviewDialogOpen by remember { mutableStateOf(false) }
    var sourceDayToCopy by remember { mutableIntStateOf(0) }

    val isStaffWithDirectEdit = remember(currentUser, activeScheduleMeta) {
        val role = currentUser?.getRoleEnum() ?: com.magd.tanweer.data.model.Role.STUDENT
        role == com.magd.tanweer.data.model.Role.TEACHER ||
        role == com.magd.tanweer.data.model.Role.ADMIN ||
        (currentUser?.hasPermission(Permission.MANAGE_SCHEDULE) == true) ||
        (activeScheduleMeta?.canEditDirectly == true)
    }

    val canFillEmptyScheduleSlots = shouldAllowEmptyScheduleSlotEditing(
        isStaffWithDirectEdit = isStaffWithDirectEdit,
        serverConfirmsInitialSetup = activeScheduleMeta?.isInitialSetup == true,
        hasScheduleSnapshot = hasScheduleSnapshot,
    )
    val canManageSchedule = isStaffWithDirectEdit ||
        (allSlots.isEmpty() && canFillEmptyScheduleSlots)

    val filledSlotsCount = allSlots.size
    val currentGradeName = SchoolHierarchy.getGradeName(currentUser?.gradeId ?: 10)
    val pendingProposalsCount = activeScheduleProposals.count { it.status == "PENDING" }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MidnightBackground)
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 14.dp),
            contentPadding = PaddingValues(top = 16.dp, bottom = 96.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Clean Header (Zero clutter, no squished pills)
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text(
                            text = "📅 جدول الحصص الأسبوعي",
                            fontSize = tanweerTextSize(20f),
                            fontWeight = FontWeight.Black,
                            color = CyanAccent
                        )
                        Text(
                            text = "$currentGradeName • $filledSlotsCount من 30 حصة",
                            fontSize = tanweerTextSize(12f),
                            color = TextSecondary
                        )
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        // Refresh/Sync from server
                        IconButton(
                            onClick = {
                                viewModel.syncSchedule(activeGroupId, isRefresh = true)
                                viewModel.loadScheduleData(activeGroupId)
                                Toast.makeText(context, "جاري مزامنة الجدول من الخادم 🔄", Toast.LENGTH_SHORT).show()
                            },
                            modifier = Modifier
                                .clip(RoundedCornerShape(12.dp))
                                .background(MidnightSurface)
                                .border(1.dp, GlassBorderSubtle, RoundedCornerShape(12.dp))
                                .size(38.dp)
                        ) {
                            Icon(Icons.Default.Refresh, contentDescription = "تحديث الجدول", tint = CyanAccent, modifier = Modifier.size(18.dp))
                        }

                        // View Mode Switcher
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(12.dp))
                                .background(MidnightSurface)
                                .border(1.dp, GlassBorderSubtle, RoundedCornerShape(12.dp))
                                .clickable { isFullWeekView = !isFullWeekView }
                                .padding(horizontal = 12.dp, vertical = 8.dp)
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(
                                    text = if (isFullWeekView) "عرض الجدول" else "عرض القائمة",
                                    fontSize = tanweerTextSize(12f),
                                    color = CyanAccent,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    softWrap = false
                                )
                                Icon(
                                    if (isFullWeekView) Icons.Default.GridView else Icons.Default.ViewAgenda,
                                    contentDescription = null,
                                    tint = CyanAccent,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        }
                    }
                }
            }

            // Sync Status Indicator for Schedule (Point 15)
            item {
                SyncStatusBar(
                    syncState = scopedScheduleSyncState,
                    onRefresh = {
                        viewModel.syncSchedule(activeGroupId, isRefresh = true)
                        viewModel.loadScheduleData(activeGroupId)
                    }
                )
            }
            if (scopedScheduleMetaSyncState is SyncState.Error) {
                item {
                    GlassCard(modifier = Modifier.fillMaxWidth(), backgroundColor = MidnightSurface, borderColor = WarmAmber.copy(alpha = 0.55f)) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("تعذر التحقق من صلاحيات الجدول", color = WarmAmber, fontWeight = FontWeight.Bold)
                            Text(scopedScheduleMetaSyncState.message, color = TextSecondary, fontSize = tanweerTextSize(11f))
                            GlassButton(text = "إعادة التحقق", color = CyanAccent, textColor = TextOnAccent, onClick = { viewModel.loadScheduleData(activeGroupId) })
                        }
                    }
                }
            }
            if (scopedScheduleProposalsSyncState is SyncState.Error) {
                item {
                    GlassCard(modifier = Modifier.fillMaxWidth(), backgroundColor = MidnightSurface, borderColor = WarmAmber.copy(alpha = 0.55f)) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("تعذر تحميل مقترحات الجدول", color = WarmAmber, fontWeight = FontWeight.Bold)
                            Text(scopedScheduleProposalsSyncState.message, color = TextSecondary, fontSize = tanweerTextSize(11f))
                            GlassButton(text = "إعادة تحميل المقترحات", color = CyanAccent, textColor = TextOnAccent, onClick = { viewModel.loadScheduleProposals(activeGroupId) })
                        }
                    }
                }
            }


            if (!canFillEmptyScheduleSlots) {
                item {
                    PendingSyncEmptyState(dataLabel = "الجدول الأسبوعي", syncState = scopedScheduleSyncState)
                }
            }

            // Permission & Mode Status Banner (Points 13 & 14 Policy)
            item {
                val userRole = currentUser?.getRoleEnum() ?: com.magd.tanweer.data.model.Role.STUDENT
                GlassCard(
                    modifier = Modifier.fillMaxWidth(),
                    backgroundColor = MidnightSurface,
                    borderColor = if (isStaffWithDirectEdit) CyanAccent else GlassBorderSubtle
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(
                                    text = if (allSlots.isEmpty() && !canFillEmptyScheduleSlots) "🔄 التحقق من الجدول"
                                           else if (allSlots.isEmpty()) "🌟 المساهمة في بناء الجدول"
                                           else if (isStaffWithDirectEdit) "🛠️ تحرير مباشر (معلم / إدارة)"
                                           else "👁️ جدول الشعبة التشاركي",
                                    fontSize = tanweerTextSize(13f),
                                    fontWeight = FontWeight.Bold,
                                    color = if (isStaffWithDirectEdit) CyanAccent else TextPrimary
                                )
                                GlassPill(
                                    text = "${userRole.badgeIcon} ${userRole.displayNameAr}",
                                    color = CyanAccent,
                                    bgColor = CyanGlow
                                )
                            }
                            Text(
                                text = if (allSlots.isEmpty() && !canFillEmptyScheduleSlots) "لا يمكن تفعيل إضافة الحصص قبل تأكيد حالة الجدول من الخادم."
                                       else if (allSlots.isEmpty()) "الجدول غير معبأ بعد: يمكن لجميع الطلاب والمعلمين إدخال الحصص الأولى مباشرة!"
                                       else if (isStaffWithDirectEdit) "بصفتك معلماً أو مديراً، يمكنك الضغط على أي حصة لتعديلها مباشرة؛ ويُحدّث الجدول من الخادم بعد الحفظ."
                                       else "قاعدة الجدول: الخانة الفارغة تُملأ مباشرة؛ والخانة المشغولة ينقلك الضغط عليها لتقديم مقترح تعديل مع سبب للتصويت 🗳️.",
                                fontSize = tanweerTextSize(11f),
                                color = TextSecondary,
                                lineHeight = tanweerLineHeight(15f)
                            )
                        }

                        if (isStaffWithDirectEdit && allSlots.isNotEmpty()) {
                            Spacer(modifier = Modifier.width(8.dp))
                            GlassPill(
                                text = "تحرير مباشر مفعل",
                                color = CyanAccent,
                                bgColor = CyanGlow
                            )
                        }
                    }
                }
            }

            // Proposals Banner if any pending proposals exist
            if (pendingProposalsCount > 0 || activeScheduleProposals.isNotEmpty()) {
                item {
                    GlassCard(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { isProposalsReviewDialogOpen = true },
                        borderColor = WarmAmber,
                        backgroundColor = WarmAmber.copy(alpha = 0.08f)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(8.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("🗳️", fontSize = tanweerTextSize(18f))
                                Column {
                                    Text(
                                        text = "مقترحات تعديل الجدول المطروحة للزملاء",
                                        fontSize = tanweerTextSize(12f),
                                        fontWeight = FontWeight.Bold,
                                        color = TextPrimary
                                    )
                                    Text(
                                        text = "يوجد $pendingProposalsCount مقترح قيد التصويت والمراجعة",
                                        fontSize = tanweerTextSize(10f),
                                        color = WarmAmber
                                    )
                                }
                            }
                            GlassPill(text = "عرض وتصويت 👁️", color = WarmAmber, bgColor = WarmAmber.copy(alpha = 0.2f))
                        }
                    }
                }
            }

            // Timetable Content
            if (isFullWeekView) {
                item {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Text(
                            text = if (isStaffWithDirectEdit)
                                "اضغط على أي خانة لتعديل الحصة مباشرة وحفظها ومزامنتها دون تصويت:"
                            else
                                "قاعدة الحصص: الخانات الفارغة تُملأ مباشرة ＋، والحصص القائمة يُطرح عليها مقترح تصويت 💡:",
                            fontSize = tanweerTextSize(12f),
                            color = TextMuted,
                            modifier = Modifier.padding(bottom = 6.dp)
                        )

                        // The Main Canvas Timetable Board
                        CanvasSchoolTimetableBoard(
                            allSlots = allSlots,
                            onCellClick = { dayIndex, slotOrder ->
                                val slot = allSlots.find { it.dayOfWeek == dayIndex && it.slotOrder == slotOrder }
                                when {
                                    isStaffWithDirectEdit -> activeEditingCell = Pair(dayIndex, slotOrder)
                                    slot == null && canFillEmptyScheduleSlots -> activeEditingCell = Pair(dayIndex, slotOrder)
                                    slot != null -> activeProposalCell = Pair(dayIndex, slotOrder)
                                    // Unknown first-snapshot state exposes no edit action.
                                }
                            }
                        )
                    }
                }
            } else {
                // Day Tabs Selector
                item {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(MidnightSurface)
                            .border(1.dp, GlassBorderSubtle, RoundedCornerShape(14.dp))
                            .padding(4.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        SCHEDULE_DAYS.forEach { (dayIndex, dayName) ->
                            val isSelected = selectedDayForList == dayIndex
                            val daySlotsCount = allSlots.count { it.dayOfWeek == dayIndex }
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(if (isSelected) CyanAccent else Color.Transparent)
                                    .clickable { selectedDayForList = dayIndex }
                                    .padding(vertical = 8.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    Text(
                                        text = dayName,
                                        fontSize = tanweerTextSize(11f),
                                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                                        color = if (isSelected) TextOnAccent else TextSecondary,
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                    Text(
                                        text = "$daySlotsCount/6",
                                        fontSize = tanweerTextSize(9f),
                                        color = if (isSelected) TextOnAccent.copy(alpha = 0.8f) else TextMuted
                                    )
                                }
                            }
                        }
                    }
                }

                // Day Periods Header
                item {
                    val dayName = SCHEDULE_DAYS.find { it.first == selectedDayForList }?.second ?: "اليوم"
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "حصص يوم $dayName:",
                            fontSize = tanweerTextSize(13f),
                            fontWeight = FontWeight.Bold,
                            color = CyanAccent
                        )
                        if (canManageSchedule) {
                            TextButton(
                                onClick = {
                                    sourceDayToCopy = selectedDayForList
                                    isCopyDayDialogOpen = true
                                },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                            ) {
                                Icon(Icons.Default.ContentCopy, contentDescription = null, tint = WarmAmber, modifier = Modifier.size(14.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("نسخ اليوم", fontSize = tanweerTextSize(11f), color = WarmAmber)
                            }
                        }
                    }
                }

                // 6 Periods Cards for the selected day
                items((1..6).toList()) { periodOrder ->
                    val slot = allSlots.find { it.dayOfWeek == selectedDayForList && it.slotOrder == periodOrder }
                    val defaultTime = com.magd.tanweer.util.AcademicTimeEngine.getDefaultPeriodTime(periodOrder)
                    val isStaffDirect = isStaffWithDirectEdit

                    SinglePeriodSlotCard(
                        dayOfWeek = selectedDayForList,
                        periodOrder = periodOrder,
                        slot = slot,
                        defaultTime = defaultTime,
                        canDirectEdit = isStaffDirect || (slot == null && canFillEmptyScheduleSlots),
                        onClick = {
                            when {
                                isStaffDirect -> activeEditingCell = Pair(selectedDayForList, periodOrder)
                                slot == null && canFillEmptyScheduleSlots -> activeEditingCell = Pair(selectedDayForList, periodOrder)
                                slot != null -> activeProposalCell = Pair(selectedDayForList, periodOrder)
                            }
                        }
                    )
                }
            }
        }

        // -------------------------------------------------------------
        // SUBJECT SELECTION BOTTOM SHEET ("اختيار مادة")
        // -------------------------------------------------------------
        activeEditingCell?.let { (dayIndex, slotOrder) ->
            val existingSlot = allSlots.find { it.dayOfWeek == dayIndex && it.slotOrder == slotOrder }
            val dayName = SCHEDULE_DAYS.find { it.first == dayIndex }?.second ?: "اليوم"
            val defaultTime = com.magd.tanweer.util.AcademicTimeEngine.getDefaultPeriodTime(slotOrder)

            SubjectPickerSheet(
                dayName = dayName,
                dayIndex = dayIndex,
                slotOrder = slotOrder,
                existingSlot = existingSlot,
                defaultTime = defaultTime,
                gradeSubjects = gradeSubjects,
                onDismiss = { activeEditingCell = null },
                onSave = { subjId, subjName, subjIcon, color, startTime, endTime ->
                    viewModel.addScheduleSlot(
                        dayOfWeek = dayIndex,
                        slotOrder = slotOrder,
                        subjectId = subjId,
                        subjectName = subjName,
                        subjectIcon = subjIcon,
                        colorHex = color,
                        startTime = startTime,
                        endTime = endTime
                    ) { result ->
                        result.fold(
                            onSuccess = { mutationResult ->
                                Toast.makeText(context, mutationResult.message, Toast.LENGTH_LONG).show()
                            },
                            onFailure = { error ->
                                Toast.makeText(context, error.localizedMessage ?: "تعذر حفظ الحصة في الجدول", Toast.LENGTH_LONG).show()
                            }
                        )
                    }
                    activeEditingCell = null
                },
                onDelete = {
                    viewModel.deleteScheduleSlot(dayOfWeek = dayIndex, slotOrder = slotOrder) { result ->
                        result.fold(
                            onSuccess = { res ->
                                Toast.makeText(context, res.message, Toast.LENGTH_LONG).show()
                            },
                            onFailure = { error ->
                                Toast.makeText(context, error.localizedMessage ?: "تعذر تفريغ الخانة في الخادم", Toast.LENGTH_LONG).show()
                            }
                        )
                    }
                    activeEditingCell = null
                }
            )
        }

        // -------------------------------------------------------------
        // SCHEDULE PROPOSAL DIALOG ("اقتراح تعديل حصة")
        // -------------------------------------------------------------
        activeProposalCell?.let { (dayIndex, slotOrder) ->
            val existingSlot = allSlots.find { it.dayOfWeek == dayIndex && it.slotOrder == slotOrder }
            ScheduleProposalDialog(
                dayIndex = dayIndex,
                slotOrder = slotOrder,
                existingSlot = existingSlot,
                gradeSubjects = gradeSubjects,
                onDismiss = { activeProposalCell = null },
                onSubmit = { oldSubjectId, newSubjectId, reason ->
                    viewModel.proposeScheduleSlotChange(
                        dayOfWeek = dayIndex,
                        slotOrder = slotOrder,
                        oldSubjectId = oldSubjectId,
                        newSubjectId = newSubjectId,
                        reason = reason
                    ) { success, msg ->
                        if (success) {
                            activeProposalCell = null
                        } else {
                            Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                        }
                    }
                }
            )
        }

        // Copy Day Dialog
        if (isCopyDayDialogOpen) {
            CopyScheduleDayDialog(
                sourceDay = sourceDayToCopy,
                allSlots = allSlots,
                onDismiss = { isCopyDayDialogOpen = false },
                onCopy = { targetDay ->
                    val sourceSlots = allSlots.filter { it.dayOfWeek == sourceDayToCopy }
                    sourceSlots.forEach { s ->
                        viewModel.addScheduleSlot(
                            dayOfWeek = targetDay,
                            slotOrder = s.slotOrder,
                            subjectId = s.subjectId,
                            subjectName = s.subjectName,
                            subjectIcon = s.subjectIcon,
                            colorHex = s.colorHex,
                            startTime = s.startTime,
                            endTime = s.endTime
                        )
                    }
                    Toast.makeText(context, "تم نسخ الحصص بنجاح", Toast.LENGTH_SHORT).show()
                    isCopyDayDialogOpen = false
                }
            )
        }

        // Proposals Review Dialog
        if (isProposalsReviewDialogOpen) {
            ScheduleProposalsReviewDialog(
                proposals = activeScheduleProposals,
                canManageSchedule = canManageSchedule,
                hasSnapshot = hasScheduleProposalsSnapshot,
                syncState = scopedScheduleProposalsSyncState,
                onRefresh = { viewModel.loadScheduleProposals(activeGroupId) },
                onDismiss = { isProposalsReviewDialogOpen = false },
                onVote = { proposalId, voteType ->
                    viewModel.voteScheduleProposal(proposalId, voteType) { success, msg ->
                        Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                    }
                }
            )
        }
    }
}

// -------------------------------------------------------------
// CANVAS SCHOOL TIMETABLE BOARD
// -------------------------------------------------------------
@Composable
fun CanvasSchoolTimetableBoard(
    allSlots: List<ScheduleSlot>,
    onCellClick: (dayIndex: Int, slotOrder: Int) -> Unit
) {
    val scrollState = rememberScrollState()

    GlassCard(
        modifier = Modifier.fillMaxWidth(),
        backgroundColor = MidnightSurface,
        borderColor = GlassBorderSubtle
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(scrollState)
                .padding(6.dp)
        ) {
            // Header Row: Days Header + 6 Periods
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                // Days Header Cell
                Box(
                    modifier = Modifier
                        .width(70.dp)
                        .height(36.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color(0x2200E5FF)),
                    contentAlignment = Alignment.Center
                ) {
                    Text(text = "اليوم", fontSize = tanweerTextSize(12f), fontWeight = FontWeight.Black, color = CyanAccent)
                }

                Spacer(modifier = Modifier.width(6.dp))

                // 6 Period Headers
                for (p in 1..6) {
                    val periodTitle = when (p) {
                        1 -> "الأولى ❶"
                        2 -> "الثانية ❷"
                        3 -> "الثالثة ❸"
                        4 -> "الرابعة ❹"
                        5 -> "الخامسة ❺"
                        6 -> "السادسة ❻"
                        else -> "حصة $p"
                    }
                    val timeHint = PERIOD_DEFAULT_TIMES.find { it.first == p }?.second?.first ?: ""

                    Box(
                        modifier = Modifier
                            .width(96.dp)
                            .height(36.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(GlassSurfaceLight),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(text = periodTitle, fontSize = tanweerTextSize(11f), fontWeight = FontWeight.Bold, color = TextPrimary)
                            Text(text = timeHint, fontSize = tanweerTextSize(9f), color = TextMuted)
                        }
                    }

                    if (p == 3) {
                        // Break Separator Column
                        Box(
                            modifier = Modifier
                                .width(16.dp)
                                .height(36.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(text = "🥪", fontSize = tanweerTextSize(9f))
                        }
                    } else if (p < 6) {
                        Spacer(modifier = Modifier.width(6.dp))
                    }
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            // 5 Day Rows (Sunday to Thursday)
            SCHEDULE_DAYS.forEach { (dayIndex, dayName) ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    // Day Badge
                    Box(
                        modifier = Modifier
                            .width(70.dp)
                            .height(64.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(GlassSurface)
                            .border(1.dp, CyanGlow, RoundedCornerShape(10.dp)),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(text = dayName, fontSize = tanweerTextSize(12f), fontWeight = FontWeight.Bold, color = TextPrimary)
                            val dayCount = allSlots.count { it.dayOfWeek == dayIndex }
                            Text(text = "$dayCount/6", fontSize = tanweerTextSize(9f), color = if (dayCount == 6) EmeraldGreen else TextSecondary)
                        }
                    }

                    Spacer(modifier = Modifier.width(6.dp))

                    // 6 Period Cells for this Day
                    for (p in 1..6) {
                        val slot = allSlots.find { it.dayOfWeek == dayIndex && it.slotOrder == p }

                        CanvasTimetableCell(
                            slot = slot,
                            dayIndex = dayIndex,
                            slotOrder = p,
                            onClick = { onCellClick(dayIndex, p) },
                            modifier = Modifier
                                .width(96.dp)
                                .height(64.dp)
                        )

                        if (p == 3) {
                            // Break Separator Vertical Line
                            Box(
                                modifier = Modifier
                                    .width(16.dp)
                                    .height(64.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Canvas(modifier = Modifier.fillMaxSize()) {
                                    drawLine(
                                        color = WarmAmber.copy(alpha = 0.4f),
                                        start = Offset(size.width / 2f, 0f),
                                        end = Offset(size.width / 2f, size.height),
                                        strokeWidth = 1.5f,
                                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 6f), 0f)
                                    )
                                }
                            }
                        } else if (p < 6) {
                            Spacer(modifier = Modifier.width(6.dp))
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun CanvasTimetableCell(
    slot: ScheduleSlot?,
    dayIndex: Int,
    slotOrder: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val isOccupied = slot != null
    val cellColor = if (isOccupied) {
        val rawHex = slot!!.colorHex ?: "#00E5FF"
        try {
            Color(android.graphics.Color.parseColor(rawHex))
        } catch (_: Exception) {
            CyanAccent
        }
    } else {
        Color.Transparent
    }

    Box(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .clickable { onClick() },
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height

            if (isOccupied) {
                drawRoundRect(
                    brush = Brush.verticalGradient(
                        colors = listOf(cellColor.copy(alpha = 0.28f), cellColor.copy(alpha = 0.12f))
                    ),
                    cornerRadius = CornerRadius(10.dp.toPx(), 10.dp.toPx())
                )
                drawRoundRect(
                    color = cellColor.copy(alpha = 0.7f),
                    size = Size(w, h),
                    cornerRadius = CornerRadius(10.dp.toPx(), 10.dp.toPx()),
                    style = Stroke(width = 1.2f.dp.toPx())
                )
            } else {
                drawRoundRect(
                    color = Color(0x3300E5FF),
                    size = Size(w, h),
                    cornerRadius = CornerRadius(10.dp.toPx(), 10.dp.toPx()),
                    style = Stroke(
                        width = 1.dp.toPx(),
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 8f), 0f)
                    )
                )
            }
        }

        if (isOccupied) {
            Box(modifier = Modifier.fillMaxSize()) {
                if (slot?.syncStatus == "PENDING" || slot?.syncStatus == "FAILED") {
                    Text(
                        text = if (slot?.syncStatus == "PENDING") "⏳" else "⚠️",
                        fontSize = tanweerTextSize(9f),
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(2.dp)
                    )
                }
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(4.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    Text(text = slot!!.subjectIcon, fontSize = tanweerTextSize(16f))
                    Text(
                        text = slot.subjectName,
                        fontSize = tanweerTextSize(11f),
                        fontWeight = FontWeight.Bold,
                        color = TextPrimary,
                        maxLines = 2,
                        softWrap = true,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center
                    )
                    Text(
                        text = "${slot.startTime ?: ""} - ${slot.endTime ?: ""}",
                        fontSize = tanweerTextSize(8f),
                        color = TextSecondary,
                        maxLines = 1
                    )
                }
            }
        } else {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Text(text = "＋", fontSize = tanweerTextSize(15f), color = CyanAccent.copy(alpha = 0.7f), fontWeight = FontWeight.Bold)
                Text(text = "فارغة", fontSize = tanweerTextSize(9f), color = TextMuted)
            }
        }
    }
}

@Composable
fun SinglePeriodSlotCard(
    dayOfWeek: Int,
    periodOrder: Int,
    slot: ScheduleSlot?,
    defaultTime: Pair<String, String>,
    canDirectEdit: Boolean = false,
    onClick: () -> Unit
) {
    val isOccupied = slot != null
    val periodTitle = when (periodOrder) {
        1 -> "الحصة الأولى"
        2 -> "الحصة الثانية"
        3 -> "الحصة الثالثة"
        4 -> "الحصة الرابعة"
        5 -> "الحصة الخامسة"
        6 -> "الحصة السادسة"
        else -> "الحصة $periodOrder"
    }

    val cellColor = if (isOccupied) {
        val rawHex = slot!!.colorHex ?: "#00E5FF"
        try { Color(android.graphics.Color.parseColor(rawHex)) } catch (_: Exception) { CyanAccent }
    } else {
        CyanAccent
    }

    GlassCard(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onClick() },
        borderColor = if (isOccupied) cellColor.copy(alpha = 0.5f) else GlassBorderSubtle,
        backgroundColor = if (isOccupied) GlassSurface else MidnightSurface
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(if (isOccupied) cellColor.copy(alpha = 0.25f) else GlassSurfaceLight)
                        .border(1.dp, if (isOccupied) cellColor else GlassBorderSubtle, RoundedCornerShape(10.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    Text(text = slot?.subjectIcon ?: "＋", fontSize = tanweerTextSize(18f))
                }

                Spacer(modifier = Modifier.width(10.dp))

                Column {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = periodTitle,
                            fontSize = tanweerTextSize(11f),
                            color = TextMuted
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "${slot?.startTime ?: defaultTime.first} - ${slot?.endTime ?: defaultTime.second}",
                            fontSize = tanweerTextSize(11f),
                            color = CyanAccent
                        )
                    }
                    Text(
                        text = slot?.subjectName ?: if (canDirectEdit) "خانة فارغة (اضغط لإضافة مادة)" else "خانة غير مسجلة (اضغط لاقتراح مادة)",
                        fontSize = tanweerTextSize(14f),
                        fontWeight = if (isOccupied) FontWeight.Bold else FontWeight.Normal,
                        color = if (isOccupied) TextPrimary else TextMuted
                    )
                }
            }

            if (slot?.syncStatus == "PENDING") {
                GlassPill(text = "قيد المزامنة ⏳", color = WarmAmber, bgColor = WarmAmber.copy(alpha = 0.2f))
            } else if (slot?.syncStatus == "FAILED") {
                GlassPill(text = "فشل الحفظ ⚠️", color = RubyRed, bgColor = RubyRed.copy(alpha = 0.2f))
            } else if (canDirectEdit) {
                if (isOccupied) {
                    GlassPill(text = "تعديل ✏️", color = CyanAccent, bgColor = CyanGlow)
                } else {
                    GlassPill(text = "إضافة ＋", color = CyanAccent, bgColor = CyanGlow)
                }
            } else {
                if (isOccupied) {
                    GlassPill(text = "اقتراح تعديل 💡", color = WarmAmber, bgColor = WarmAmber.copy(alpha = 0.2f))
                } else {
                    GlassPill(text = "إضافة ＋", color = CyanAccent, bgColor = CyanGlow)
                }
            }
        }
    }
}

// -------------------------------------------------------------
// SUBJECT PICKER BOTTOM SHEET ("اختيار مادة")
// -------------------------------------------------------------
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SubjectPickerSheet(
    dayName: String,
    dayIndex: Int,
    slotOrder: Int,
    existingSlot: ScheduleSlot?,
    defaultTime: Pair<String, String>,
    gradeSubjects: List<SubjectItem>,
    onDismiss: () -> Unit,
    onSave: (subjId: String, subjName: String, subjIcon: String, color: String?, start: String, end: String) -> Unit,
    onDelete: () -> Unit
) {
    var selectedSubject by remember {
        mutableStateOf(
            if (existingSlot != null) {
                gradeSubjects.find { it.id == existingSlot.subjectId } ?: gradeSubjects.firstOrNull()
            } else {
                gradeSubjects.firstOrNull()
            }
        )
    }

    var startTime by remember { mutableStateOf(existingSlot?.startTime ?: defaultTime.first) }
    var endTime by remember { mutableStateOf(existingSlot?.endTime ?: defaultTime.second) }

    val periodTitle = when (slotOrder) {
        1 -> "الحصة الأولى"
        2 -> "الحصة الثانية"
        3 -> "الحصة الثالثة"
        4 -> "الحصة الرابعة"
        5 -> "الحصة الخامسة"
        6 -> "الحصة السادسة"
        else -> "الحصة $slotOrder"
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = MidnightSurface,
        dragHandle = { BottomSheetDefaults.DragHandle(color = CyanAccent) }
    ) {
        StickyActionSheetLayout(
            maxHeightFraction = 0.9f,
            bodyContent = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 18.dp, vertical = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column {
                            Text(
                                text = "?????? ???? ??",
                                fontSize = tanweerTextSize(18f),
                                fontWeight = FontWeight.Black,
                                color = CyanAccent
                            )
                            Text(
                                text = "$dayName ? $periodTitle ($startTime - $endTime)",
                                fontSize = tanweerTextSize(12f),
                                color = TextSecondary
                            )
                        }
                    }

                    LazyVerticalGrid(
                        columns = GridCells.Fixed(2),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 260.dp)
                            .testTag("schedule_subject_grid")
                    ) {
                        items(gradeSubjects, key = { it.id }) { subj ->
                            val isSelected = selectedSubject?.id == subj.id
                            val color = try {
                                Color(android.graphics.Color.parseColor(subj.colorHex))
                            } catch (_: Exception) {
                                CyanAccent
                            }

                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(if (isSelected) color.copy(alpha = 0.25f) else GlassSurface)
                                    .border(1.2.dp, if (isSelected) color else GlassBorderSubtle, RoundedCornerShape(12.dp))
                                    .clickable { selectedSubject = subj }
                                    .padding(10.dp)
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Text(text = subj.icon, fontSize = tanweerTextSize(18f))
                                    Text(
                                        text = subj.name,
                                        fontSize = tanweerTextSize(12f),
                                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                        color = if (isSelected) color else TextPrimary,
                                        maxLines = 2,
                                        softWrap = true,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                    )
                                    if (isSelected) {
                                        Icon(Icons.Default.CheckCircle, contentDescription = null, tint = color, modifier = Modifier.size(16.dp))
                                    }
                                }
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        GlassTextField(
                            value = startTime,
                            onValueChange = { startTime = it },
                            label = "??? ?????",
                            placeholder = "08:00",
                            modifier = Modifier.weight(1f)
                        )
                        GlassTextField(
                            value = endTime,
                            onValueChange = { endTime = it },
                            label = "??? ????????",
                            placeholder = "08:45",
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            },
            footerContent = {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("schedule_subject_action_footer"),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (existingSlot != null) {
                        GlassOutlinedButton(
                            text = "????? ???",
                            onClick = onDelete,
                            modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                        )
                    }

                    GlassButton(
                        text = if (existingSlot != null) "????? ?????" else "????? ?? ??????",
                        enabled = selectedSubject != null,
                        onClick = {
                            selectedSubject?.let { subject ->
                                onSave(subject.id, subject.name, subject.icon, subject.colorHex, startTime, endTime)
                            }
                        },
                        modifier = Modifier
                            .weight(if (existingSlot != null) 2f else 1f)
                            .heightIn(min = 48.dp)
                            .testTag("schedule_subject_save_action")
                    )
                }
            }
        )
    }
}

// -------------------------------------------------------------
// SCHEDULE PROPOSAL DIALOG ("اقتراح تعديل حصة")
// -------------------------------------------------------------
@Composable
fun ScheduleProposalDialog(
    dayIndex: Int,
    slotOrder: Int,
    existingSlot: ScheduleSlot?,
    gradeSubjects: List<SubjectItem>,
    onDismiss: () -> Unit,
    onSubmit: (oldSubjectId: String?, newSubjectId: String, reason: String) -> Unit
) {
    val dayName = SCHEDULE_DAYS.find { it.first == dayIndex }?.second ?: "اليوم"
    var selectedSubject by remember { mutableStateOf<SubjectItem?>(null) }
    var reason by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("💡", fontSize = tanweerTextSize(20f))
                Column {
                    Text(
                        text = if (existingSlot == null) "اقتراح ملء خانة فارغة في الجدول" else "اقتراح تعديل حصة",
                        color = CyanAccent,
                        fontWeight = FontWeight.Bold,
                        fontSize = tanweerTextSize(17f)
                    )
                    Text(
                        text = "$dayName — الحصة $slotOrder",
                        color = TextSecondary,
                        fontSize = tanweerTextSize(12f)
                    )
                }
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                // Current slot info
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(MidnightBackground)
                        .border(1.dp, GlassBorderSubtle, RoundedCornerShape(10.dp))
                        .padding(10.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("الحصة الحالية:", fontSize = tanweerTextSize(11f), color = TextMuted)
                        Text(
                            text = existingSlot?.let { "${it.subjectIcon} ${it.subjectName}" } ?: "فارغة (غير محددة)",
                            fontSize = tanweerTextSize(12f),
                            fontWeight = FontWeight.Bold,
                            color = TextPrimary
                        )
                    }
                }

                // New Subject selection
                Text("المادة المقترحة:", fontSize = tanweerTextSize(12f), fontWeight = FontWeight.Bold, color = CyanAccent)
                LazyVerticalGrid(
                    columns = GridCells.Fixed(3),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(130.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    items(gradeSubjects) { subj ->
                        val isSelected = selectedSubject?.id == subj.id
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (isSelected) CyanGlow else MidnightBackground)
                                .border(1.dp, if (isSelected) CyanAccent else GlassBorderSubtle, RoundedCornerShape(8.dp))
                                .clickable { selectedSubject = subj }
                                .padding(vertical = 6.dp, horizontal = 4.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Text(subj.icon, fontSize = tanweerTextSize(16f))
                                Text(
                                    subj.name,
                                    fontSize = tanweerTextSize(10f),
                                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                                    color = if (isSelected) CyanAccent else TextPrimary,
                                    maxLines = 2,
                                    softWrap = true,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }

                // Reason input: لماذا؟
                Text("لماذا؟ (سبب الاقتراح):", fontSize = tanweerTextSize(12f), fontWeight = FontWeight.Bold, color = CyanAccent)
                OutlinedTextField(
                    value = reason,
                    onValueChange = { reason = it },
                    placeholder = { Text(if (existingSlot == null) "مثلاً: إضافة حصة الرياضيات في هذه الخانة..." else "مثلاً: تغيير المدرس أو تبديل الحصة...", fontSize = tanweerTextSize(11f), color = TextMuted) },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(10.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = CyanAccent,
                        unfocusedBorderColor = GlassBorderSubtle,
                        focusedTextColor = TextPrimary,
                        unfocusedTextColor = TextPrimary
                    ),
                    maxLines = 3
                )

                Text(
                    text = "ℹ️ سيُطرح الاقتراح لتصويت الشعبة ويُعتمد رسمياً بعد الموافقة.",
                    fontSize = tanweerTextSize(10f),
                    color = TextSecondary
                )
            }
        },
        confirmButton = {
            GlassButton(
                text = "إرسال الاقتراح",
                enabled = selectedSubject != null && reason.isNotBlank(),
                onClick = {
                    selectedSubject?.let { subj ->
                        onSubmit(existingSlot?.subjectId, subj.id, reason.trim())
                    }
                }
            )
        },
        dismissButton = {
            GlassOutlinedButton(text = "إلغاء", onClick = onDismiss)
        },
        containerColor = MidnightSurface,
        shape = RoundedCornerShape(18.dp)
    )
}

// -------------------------------------------------------------
// COPY SCHEDULE DAY DIALOG
// -------------------------------------------------------------
@Composable
fun CopyScheduleDayDialog(
    sourceDay: Int,
    allSlots: List<ScheduleSlot>,
    onDismiss: () -> Unit,
    onCopy: (targetDay: Int) -> Unit
) {
    val sourceDayName = SCHEDULE_DAYS.find { it.first == sourceDay }?.second ?: "اليوم"
    var targetDay by remember { mutableIntStateOf(if (sourceDay == 0) 1 else 0) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = "نسخ حصص $sourceDayName 📋",
                color = CyanAccent,
                fontWeight = FontWeight.Bold,
                fontSize = tanweerTextSize(17f)
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "اختر اليوم الهدف لنسخ الحصص إليه:",
                    fontSize = tanweerTextSize(12f),
                    color = TextSecondary
                )
                SCHEDULE_DAYS.filter { it.first != sourceDay }.forEach { (dIdx, dName) ->
                    val isSelected = targetDay == dIdx
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(if (isSelected) CyanGlow else MidnightSurface)
                            .border(1.dp, if (isSelected) CyanAccent else GlassBorderSubtle, RoundedCornerShape(10.dp))
                            .clickable { targetDay = dIdx }
                            .padding(10.dp)
                    ) {
                        Text(
                            text = "نسخ إلى يوم $dName",
                            fontSize = tanweerTextSize(13f),
                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                            color = if (isSelected) CyanAccent else TextPrimary
                        )
                    }
                }
            }
        },
        confirmButton = {
            GlassButton(text = "تأكيد النسخ", onClick = { onCopy(targetDay) })
        },
        dismissButton = {
            GlassOutlinedButton(text = "إلغاء", onClick = onDismiss)
        },
        containerColor = MidnightSurface,
        shape = RoundedCornerShape(18.dp)
    )
}

// -------------------------------------------------------------
// SCHEDULE PROPOSALS REVIEW & VOTING DIALOG
// -------------------------------------------------------------
@Composable
fun ScheduleProposalsReviewDialog(
    proposals: List<com.magd.tanweer.data.model.ScheduleProposalItem>,
    canManageSchedule: Boolean,
    hasSnapshot: Boolean,
    syncState: SyncState,
    onRefresh: () -> Unit,
    onDismiss: () -> Unit,
    onVote: (proposalId: String, voteType: String) -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("🗳️", fontSize = tanweerTextSize(22f))
                Column {
                    Text(
                        text = "مقترحات تعديل جدول الشعبة",
                        color = CyanAccent,
                        fontWeight = FontWeight.Bold,
                        fontSize = tanweerTextSize(17f)
                    )
                    Text(
                        text = when { !hasSnapshot -> stringResource(com.magd.tanweer.R.string.schedule_proposals_verifying); syncState is SyncState.Success -> "${proposals.size} مقترح متاح للمراجعة والتصويت"; else -> stringResource(com.magd.tanweer.R.string.schedule_proposals_last_snapshot, proposals.size) },
                        color = TextSecondary,
                        fontSize = tanweerTextSize(11f)
                    )
                }
            }
        },
        text = {
            if (hasSnapshot && syncState !is SyncState.Success) {
                SyncStatusBar(syncState = syncState, onRefresh = onRefresh)
            }
            if (!hasSnapshot) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    PendingSyncEmptyState(
                        dataLabel = stringResource(com.magd.tanweer.R.string.schedule_proposals_label),
                        syncState = syncState
                    )
                    SyncStatusBar(syncState = syncState, onRefresh = onRefresh)
                }
            } else if (proposals.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(24.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("✨", fontSize = tanweerTextSize(28f))
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = "لا توجد مقترحات معلقة حالياً",
                            fontSize = tanweerTextSize(13f),
                            fontWeight = FontWeight.Bold,
                            color = TextPrimary
                        )
                        Text(
                            text = "الجدول مستقر ومتفق عليه بين جميع أعضاء الشعبة.",
                            fontSize = tanweerTextSize(11f),
                            color = TextSecondary,
                            textAlign = TextAlign.Center
                        )
                    }
                }
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 380.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    items(proposals, key = { it.id }) { prop ->
                        val dayName = SCHEDULE_DAYS.find { it.first == prop.dayOfWeek }?.second ?: "اليوم"
                        val isPending = prop.status == "PENDING"

                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(MidnightBackground)
                                .border(1.dp, GlassBorderSubtle, RoundedCornerShape(12.dp))
                                .padding(10.dp)
                        ) {
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = "$dayName — الحصة ${prop.slotOrder}",
                                        fontSize = tanweerTextSize(12f),
                                        fontWeight = FontWeight.Bold,
                                        color = CyanAccent
                                    )
                                    val statusColor = when (prop.status) {
                                        "ACCEPTED", "APPLIED" -> EmeraldGreen
                                        "REJECTED" -> RubyRed
                                        "EXPIRED" -> TextMuted
                                        "CONFLICTED", "REVIEW_REQUIRED" -> WarmAmber
                                        else -> WarmAmber
                                    }
                                    val statusText = when (prop.status) {
                                        "ACCEPTED", "APPLIED" -> "مقبول ومطبق ✅"
                                        "REJECTED" -> "مرفوض ❌"
                                        "EXPIRED" -> "انتهت مهلة التصويت ⌛"
                                        "CONFLICTED" -> "تعارض مع نسخة الجدول ⚠️"
                                        "REVIEW_REQUIRED" -> stringResource(R.string.schedule_proposal_status_review_required)
                                        else -> "قيد التصويت ⏳"
                                    }
                                    GlassPill(text = statusText, color = statusColor, bgColor = statusColor.copy(alpha = 0.15f))
                                }
                                if (prop.status == "REVIEW_REQUIRED") {
                                    Text(
                                        text = stringResource(R.string.schedule_proposal_review_required_detail),
                                        fontSize = tanweerTextSize(10f),
                                        color = WarmAmber,
                                        lineHeight = tanweerLineHeight(14f)
                                    )
                                }

                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text("التعديل المقترح:", fontSize = tanweerTextSize(11f), color = TextMuted)
                                    Text(
                                        text = "${prop.oldSubjectName ?: "فارغة"} ➔ ${prop.newSubjectIcon} ${prop.newSubjectName ?: prop.newSubjectId}",
                                        fontSize = tanweerTextSize(12f),
                                        fontWeight = FontWeight.Bold,
                                        color = TextPrimary
                                    )
                                }

                                Text(
                                    text = "السبب: ${prop.reason}",
                                    fontSize = tanweerTextSize(11f),
                                    color = TextSecondary
                                )

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = "المقترح من: ${prop.proposerName}",
                                        fontSize = tanweerTextSize(10f),
                                        color = TextMuted
                                    )
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Text(
                                            stringResource(R.string.schedule_proposal_votes_for_progress, prop.votesFor, prop.requiredVotes),
                                            fontSize = tanweerTextSize(11f),
                                            color = EmeraldGreen,
                                            fontWeight = FontWeight.Bold
                                        )
                                        Text("👎 ${prop.votesAgainst}", fontSize = tanweerTextSize(11f), color = RubyRed, fontWeight = FontWeight.Bold)
                                    }
                                }

                                if (isPending) {
                                    HorizontalDivider(color = GlassBorderSubtle, thickness = 0.5.dp, modifier = Modifier.padding(vertical = 4.dp))
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        // Voting buttons for all members
                                        OutlinedButton(
                                            onClick = { onVote(prop.id, "FOR") },
                                            modifier = Modifier.weight(1f).height(32.dp),
                                            contentPadding = PaddingValues(0.dp),
                                            shape = RoundedCornerShape(8.dp),
                                            border = BorderStroke(1.dp, if (prop.myVote == "FOR") EmeraldGreen else GlassBorderSubtle)
                                        ) {
                                            Text(
                                                text = if (prop.myVote == "FOR") "موافق ✓" else "أوافق 👍",
                                                fontSize = tanweerTextSize(10f),
                                                color = if (prop.myVote == "FOR") EmeraldGreen else TextSecondary
                                            )
                                        }

                                        OutlinedButton(
                                            onClick = { onVote(prop.id, "AGAINST") },
                                            modifier = Modifier.weight(1f).height(32.dp),
                                            contentPadding = PaddingValues(0.dp),
                                            shape = RoundedCornerShape(8.dp),
                                            border = BorderStroke(1.dp, if (prop.myVote == "AGAINST") RubyRed else GlassBorderSubtle)
                                        ) {
                                            Text(
                                                text = if (prop.myVote == "AGAINST") "معارض ✕" else "أعارض 👎",
                                                fontSize = tanweerTextSize(10f),
                                                color = if (prop.myVote == "AGAINST") RubyRed else TextSecondary
                                            )
                                        }

                                    }
                                    if (canManageSchedule) {
                                        Text(
                                            text = "الحسم يتم عبر التصويت الجماعي الموحد؛ لا يوجد اعتماد إداري منفصل عن أصوات المجموعة.",
                                            fontSize = tanweerTextSize(9f),
                                            color = TextMuted,
                                            lineHeight = tanweerLineHeight(13f)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            GlassButton(text = "إغلاق", onClick = onDismiss)
        },
        containerColor = MidnightSurface,
        shape = RoundedCornerShape(18.dp)
    )
}
