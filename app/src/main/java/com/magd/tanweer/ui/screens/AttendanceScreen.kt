package com.magd.tanweer.ui.screens

import android.content.Context
import android.app.ActivityManager
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.automirrored.filled.ArrowForwardIos
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.magd.tanweer.R
import com.magd.tanweer.data.model.AttendanceGroup
import com.magd.tanweer.data.model.AttendanceRosterResponse
import com.magd.tanweer.data.model.AttendanceStudentRow
import com.magd.tanweer.ui.TanweerViewModel
import com.magd.tanweer.ui.components.AttendanceOpenGlAuraView
import com.magd.tanweer.ui.components.GlassCard
import com.magd.tanweer.ui.components.GlassPill
import com.magd.tanweer.ui.theme.*
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import kotlin.math.roundToInt

private val AttendanceCyan = Color(0xFF45E5F2)
private val AttendanceMint = Color(0xFF4DF2B1)
private val AttendanceAmber = Color(0xFFFFC86A)
private val AttendanceRose = Color(0xFFFF6F8D)
private val AttendanceBlue = Color(0xFF6A91FF)
private val AttendanceCellWidth = 48.dp
private val AttendanceNameWidth = 116.dp

@Composable
fun AttendanceScreen(viewModel: TanweerViewModel) {
    val context = LocalContext.current
    val user by viewModel.currentUser.collectAsStateWithLifecycle()
    val groups by viewModel.attendanceGroups.collectAsStateWithLifecycle()
    val groupsLoading by viewModel.attendanceGroupsLoading.collectAsStateWithLifecycle()
    val groupsError by viewModel.attendanceGroupsError.collectAsStateWithLifecycle()
    val selectedGroupId by viewModel.attendanceSelectedGroupId.collectAsStateWithLifecycle()
    val roster by viewModel.attendanceRoster.collectAsStateWithLifecycle()
    val rosterLoading by viewModel.attendanceRosterLoading.collectAsStateWithLifecycle()
    val rosterError by viewModel.attendanceRosterError.collectAsStateWithLifecycle()
    val mutationLoading by viewModel.attendanceMutationLoading.collectAsStateWithLifecycle()
    val enabledSettingMessage = stringResource(R.string.attendance_group_enabled)
    val disabledSettingMessage = stringResource(R.string.attendance_group_disabled)
    val correctionSavedMessage = stringResource(R.string.attendance_record_updated)
    val genericAttendanceError = stringResource(R.string.attendance_load_error)

    val isAdmin = user?.role.equals("ADMIN", true)
    val isTeacher = user?.role.equals("TEACHER", true)
    var period by rememberSaveable { mutableStateOf("WEEK") }
    var monthOffset by rememberSaveable { mutableIntStateOf(0) }
    var studentSearch by rememberSaveable { mutableStateOf("") }
    var correctionTarget by remember { mutableStateOf<AttendanceCorrectionTarget?>(null) }

    val dateRange = remember(period, monthOffset) {
        attendanceDateRange(period, monthOffset)
    }

    LaunchedEffect(user?.id) {
        viewModel.loadAttendanceScreen()
    }
    LaunchedEffect(selectedGroupId, dateRange.first, dateRange.second, groups) {
        val groupId = selectedGroupId
        if (!groupId.isNullOrBlank() && groups.any { it.groupId == groupId }) {
            viewModel.loadAttendanceRoster(groupId, dateRange.first, dateRange.second)
        }
    }

    val selectedGroup = groups.firstOrNull { it.groupId == selectedGroupId }
    val visibleRoster = remember(roster, selectedGroupId, dateRange) {
        roster?.takeIf {
            it.group?.groupId == selectedGroupId &&
                it.fromDate == dateRange.first &&
                it.toDate == dateRange.second
        }
    }
    val visibleStudents = remember(visibleRoster?.students, studentSearch) {
        val query = studentSearch.trim()
        visibleRoster?.students.orEmpty().filter { query.isBlank() || it.fullName.contains(query, ignoreCase = true) }
    }
    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(MidnightBackground)
            .padding(horizontal = 14.dp),
        verticalArrangement = Arrangement.spacedBy(13.dp),
        contentPadding = PaddingValues(top = 10.dp, bottom = 84.dp)
    ) {
        item {
            AttendanceHero(
                rate = visibleRoster?.summary?.attendanceRate,
                present = visibleRoster?.summary?.presentCount ?: 0,
                absent = visibleRoster?.summary?.absentCount ?: 0,
                studentCount = visibleRoster?.summary?.studentCount ?: 0
            )
        }

        if (groupsError != null) {
            item { AttendanceInlineError(groupsError.orEmpty()) { viewModel.loadAttendanceGroups() } }
        }

        if (isAdmin) {
            item {
                AttendanceSectionHeading(
                    title = stringResource(R.string.attendance_settings),
                    subtitle = stringResource(R.string.attendance_admin_class_settings_hint)
                )
            }
            if (groupsLoading && groups.isEmpty()) {
                item { AttendanceLoadingCard() }
            } else if (groups.isEmpty()) {
                item {
                    AttendanceEmptyCard(
                        title = stringResource(R.string.attendance_no_groups),
                        icon = Icons.Default.School
                    )
                }
            } else {
                items(groups, key = { "setting-" + it.groupId }) { group ->
                    AttendanceAdminGroupCard(
                        group = group,
                        selected = group.groupId == selectedGroupId,
                        loading = mutationLoading,
                        onSelect = {
                            viewModel.selectAttendanceGroup(group.groupId)
                        },
                        onToggle = { enabled ->
                            viewModel.updateAttendanceSetting(group.groupId, enabled) { _, message ->
                                Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
                            }
                        }
                    )
                }
            }
        } else if (isTeacher) {
            item {
                AttendanceSectionHeading(
                    title = stringResource(R.string.attendance_teacher_assigned_classes_title),
                    subtitle = stringResource(R.string.attendance_teacher_assigned_classes_subtitle)
                )
            }
            if (groupsLoading && groups.isEmpty()) {
                item { AttendanceLoadingCard() }
            } else if (groups.isEmpty()) {
                item {
                    AttendanceEmptyCard(
                        title = stringResource(R.string.attendance_no_groups),
                        icon = Icons.Default.Groups
                    )
                }
            } else {
                item {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        groups.forEach { group ->
                            AttendanceGroupChip(
                                group = group,
                                selected = group.groupId == selectedGroupId,
                                onClick = {
                                    viewModel.selectAttendanceGroup(group.groupId)
                                }
                            )
                        }
                    }
                }
            }
        }

        if (selectedGroup != null) {
            item {
                AttendanceSectionHeading(
                    title = selectedGroup.groupName,
                    subtitle = stringResource(R.string.attendance_class_grade_section, selectedGroup.gradeId, selectedGroup.sectionId)
                )
            }

            if (!selectedGroup.enabled) {
                item { AttendancePausedBanner(isAdmin = isAdmin) }
            }

            item {
                AttendancePeriodControls(
                    period = period,
                    monthLabel = attendancePeriodLabel(period, monthOffset),
                    canGoForward = monthOffset < 0,
                    onPeriodChange = {
                        period = it
                        monthOffset = 0
                    },
                    onPrevious = { monthOffset -= 1 },
                    onNext = { if (monthOffset < 0) monthOffset += 1 }
                )
            }

            item {
                AttendanceSummaryStrip(
                    present = visibleRoster?.summary?.presentCount ?: 0,
                    absent = visibleRoster?.summary?.absentCount ?: 0,
                    excused = visibleRoster?.summary?.excusedCount ?: 0,
                    pending = visibleRoster?.summary?.notRecordedCount ?: 0,
                    notEnabled = visibleRoster?.summary?.notEnabledCount ?: 0
                )
            }

            item {
                AttendanceSearchField(
                    value = studentSearch,
                    onValueChange = { studentSearch = it }
                )
            }

            if (rosterError != null) {
                item {
                    AttendanceInlineError(rosterError.orEmpty().ifBlank { genericAttendanceError }) {
                        viewModel.loadAttendanceRoster(selectedGroup.groupId, dateRange.first, dateRange.second)
                    }
                }
            }
            if (rosterLoading && visibleRoster == null) {
                item { AttendanceLoadingCard() }
            } else if (visibleRoster != null) {
                item {
                    AttendanceRosterMatrix(
                        roster = visibleRoster,
                        students = visibleStudents,
                        onCellClick = { student, cell ->
                            correctionTarget = AttendanceCorrectionTarget(student, cell.date, cell.status)
                        }
                    )
                }
                item {
                    Text(
                        text = stringResource(R.string.attendance_matrix_swipe_tip),
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 6.dp),
                        color = TextMuted,
                        fontSize = tanweerTextSize(10f),
                        textAlign = TextAlign.Center
                    )
                }
            }
        } else if (!groupsLoading && !isAdmin && !isTeacher) {
            item {
                AttendanceEmptyCard(
                    title = stringResource(R.string.attendance_role_restricted),
                    icon = Icons.Default.Lock
                )
            }
        }
    }

    correctionTarget?.let { target ->
        AttendanceCorrectionDialog(
            target = target,
            loading = mutationLoading,
            onDismiss = { correctionTarget = null },
            onSave = { status, reason ->
                val groupId = selectedGroupId
                if (!groupId.isNullOrBlank()) {
                    viewModel.correctAttendanceRecord(
                        groupId = groupId,
                        studentId = target.student.userId,
                        attendanceDate = target.date,
                        status = status,
                        reason = reason
                    ) { success, message ->
                        Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
                        if (success) correctionTarget = null
                    }
                }
            }
        )
    }
}


@Composable
private fun AttendanceHero(rate: Int?, present: Int, absent: Int, studentCount: Int) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val supportsGl = remember(context) {
        val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val glVersion = manager?.deviceConfigurationInfo?.reqGlEsVersion ?: 0
        val lowRam = manager?.isLowRamDevice == true
        val animationsEnabled = runCatching {
            Settings.Global.getFloat(
                context.contentResolver,
                Settings.Global.ANIMATOR_DURATION_SCALE,
                1f
            ) > 0f
        }.getOrDefault(true)
        glVersion >= 0x20000 && !lowRam && animationsEnabled
    }
    var glView by remember { mutableStateOf<AttendanceOpenGlAuraView?>(null) }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> glView?.onResume()
                Lifecycle.Event.ON_PAUSE -> glView?.onPause()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            glView?.onPause()
            glView = null
        }
    }

    GlassCard(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 192.dp),
        backgroundColor = MidnightSurface,
        borderColor = AttendanceCyan.copy(alpha = 0.46f)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 166.dp)
        ) {
            Canvas(Modifier.fillMaxSize()) {
                val short = minOf(size.width, size.height)
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            AttendanceCyan.copy(alpha = 0.19f),
                            AttendanceBlue.copy(alpha = 0.08f),
                            Color.Transparent
                        ),
                        center = androidx.compose.ui.geometry.Offset(size.width * 0.83f, size.height * 0.24f),
                        radius = short * 0.85f
                    ),
                    radius = short * 0.85f,
                    center = androidx.compose.ui.geometry.Offset(size.width * 0.83f, size.height * 0.24f)
                )
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(AttendanceMint.copy(alpha = 0.08f), Color.Transparent),
                        center = androidx.compose.ui.geometry.Offset(size.width * 0.1f, size.height),
                        radius = short * 0.72f
                    ),
                    radius = short * 0.72f,
                    center = androidx.compose.ui.geometry.Offset(size.width * 0.1f, size.height)
                )
                val gridStep = 22.dp.toPx()
                for (x in 0..(size.width / gridStep).toInt()) {
                    val px = x * gridStep
                    drawLine(
                        color = AttendanceCyan.copy(alpha = 0.035f),
                        start = androidx.compose.ui.geometry.Offset(px, 0f),
                        end = androidx.compose.ui.geometry.Offset(px, size.height),
                        strokeWidth = 1.dp.toPx()
                    )
                }
                for (y in 0..(size.height / gridStep).toInt()) {
                    val py = y * gridStep
                    drawLine(
                        color = AttendanceCyan.copy(alpha = 0.035f),
                        start = androidx.compose.ui.geometry.Offset(0f, py),
                        end = androidx.compose.ui.geometry.Offset(size.width, py),
                        strokeWidth = 1.dp.toPx()
                    )
                }
            }

            if (supportsGl) {
                AndroidView(
                    factory = { viewContext ->
                        AttendanceOpenGlAuraView(viewContext).also {
                            glView = it
                            it.onResume()
                        }
                    },
                    modifier = Modifier
                        .size(194.dp)
                        .align(Alignment.TopEnd)
                )
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(17.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(AttendanceMint)
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = stringResource(R.string.attendance_hero_title),
                        color = AttendanceCyan,
                        fontSize = tanweerTextSize(16f),
                        fontWeight = FontWeight.Black
                    )
                    Spacer(Modifier.weight(1f))
                    GlassPill(
                        text = "LIVE · ASIA/ADEN",
                        color = AttendanceMint,
                        bgColor = AttendanceMint.copy(alpha = 0.10f)
                    )
                }
                Text(
                    text = stringResource(R.string.attendance_hero_subtitle),
                    color = TextSecondary,
                    fontSize = tanweerTextSize(11f),
                    modifier = Modifier.padding(top = 4.dp)
                )
                Spacer(Modifier.height(17.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = rate?.let { "$it%" } ?: "—",
                            color = TextPrimary,
                            fontSize = 32.sp,
                            fontWeight = FontWeight.Black
                        )
                        Text(
                            text = stringResource(R.string.attendance_rate),
                            color = TextSecondary,
                            fontSize = tanweerTextSize(11f)
                        )
                        Spacer(Modifier.height(9.dp))
                        Text(
                            text = stringResource(R.string.attendance_summary_present_absent, present, absent),
                            color = TextMuted,
                            fontSize = tanweerTextSize(10f)
                        )
                        Text(
                            text = stringResource(R.string.attendance_students_in_range, studentCount),
                            color = TextMuted,
                            fontSize = tanweerTextSize(10f)
                        )
                    }
                    AttendanceProgressGauge(rate ?: 0)
                }
            }
        }
    }
}

@Composable
private fun AttendanceProgressGauge(rate: Int) {
    Box(
        modifier = Modifier.size(92.dp),
        contentAlignment = Alignment.Center
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val stroke = 7.dp.toPx()
            drawArc(
                color = Color.White.copy(alpha = 0.09f),
                startAngle = -90f,
                sweepAngle = 360f,
                useCenter = false,
                style = Stroke(width = stroke, cap = StrokeCap.Round)
            )
            drawArc(
                brush = Brush.sweepGradient(
                    listOf(AttendanceCyan, AttendanceMint, AttendanceBlue, AttendanceCyan)
                ),
                startAngle = -90f,
                sweepAngle = 360f * rate.coerceIn(0, 100) / 100f,
                useCenter = false,
                style = Stroke(width = stroke, cap = StrokeCap.Round)
            )
            drawCircle(
                color = AttendanceCyan.copy(alpha = 0.08f),
                radius = size.minDimension * 0.33f
            )
        }
        Icon(
            imageVector = Icons.Default.Insights,
            contentDescription = stringResource(R.string.attendance_gauge_description),
            tint = AttendanceCyan,
            modifier = Modifier.size(30.dp)
        )
    }
}

@Composable
private fun AttendanceSectionHeading(title: String, subtitle: String) {
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(
            text = title,
            color = TextPrimary,
            fontSize = tanweerTextSize(15f),
            fontWeight = FontWeight.Bold
        )
        Text(
            text = subtitle,
            color = TextMuted,
            fontSize = tanweerTextSize(10f),
            lineHeight = tanweerLineHeight(11f)
        )
    }
}

@Composable
private fun AttendanceAdminGroupCard(
    group: AttendanceGroup,
    selected: Boolean,
    loading: Boolean,
    onSelect: () -> Unit,
    onToggle: (Boolean) -> Unit
) {
    GlassCard(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onSelect),
        backgroundColor = if (selected) Color(0xFF142C40) else MidnightSurface,
        borderColor = if (selected) AttendanceCyan.copy(alpha = 0.65f) else GlassBorderSubtle
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(RoundedCornerShape(13.dp))
                    .background(AttendanceCyan.copy(alpha = 0.11f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Default.School, null, tint = AttendanceCyan)
            }
            Spacer(Modifier.width(11.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = group.groupName,
                    color = TextPrimary,
                    fontSize = tanweerTextSize(12f),
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = stringResource(R.string.attendance_class_grade_section, group.gradeId, group.sectionId),
                    color = TextMuted,
                    fontSize = tanweerTextSize(10f)
                )
            }
            if (loading) {
                CircularProgressIndicator(
                    modifier = Modifier.size(20.dp),
                    color = AttendanceCyan,
                    strokeWidth = 2.dp
                )
            } else {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Switch(
                        checked = group.enabled,
                        onCheckedChange = onToggle,
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = Color.White,
                            checkedTrackColor = AttendanceMint.copy(alpha = 0.58f),
                            uncheckedThumbColor = TextMuted,
                            uncheckedTrackColor = GlassSurface
                        )
                    )
                    Text(
                        text = if (group.enabled) stringResource(R.string.attendance_enabled)
                        else stringResource(R.string.attendance_disabled),
                        color = if (group.enabled) AttendanceMint else TextMuted,
                        fontSize = tanweerTextSize(9f)
                    )
                }
            }
        }
    }
}

@Composable
private fun AttendanceGroupChip(
    group: AttendanceGroup,
    selected: Boolean,
    onClick: () -> Unit
) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(group.groupName, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.width(5.dp))
                Box(
                    Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(if (group.enabled) AttendanceMint else TextMuted)
                )
            }
        },
        colors = FilterChipDefaults.filterChipColors(
            selectedContainerColor = AttendanceCyan.copy(alpha = 0.15f),
            selectedLabelColor = AttendanceCyan,
            labelColor = TextSecondary
        )
    )
}

@Composable
private fun AttendancePausedBanner(isAdmin: Boolean) {
    GlassCard(
        modifier = Modifier.fillMaxWidth(),
        backgroundColor = Color(0xFF29202A),
        borderColor = AttendanceAmber.copy(alpha = 0.35f)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.PauseCircle, null, tint = AttendanceAmber, modifier = Modifier.size(24.dp))
            Spacer(Modifier.width(10.dp))
            Column {
                Text(
                    text = stringResource(R.string.attendance_disabled),
                    color = AttendanceAmber,
                    fontSize = tanweerTextSize(12f),
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = if (isAdmin) stringResource(R.string.attendance_paused_admin_body)
                    else stringResource(R.string.attendance_paused_teacher_body),
                    color = TextSecondary,
                    fontSize = tanweerTextSize(10f)
                )
            }
        }
    }
}

@Composable
private fun AttendancePeriodControls(
    period: String,
    monthLabel: String,
    canGoForward: Boolean,
    onPeriodChange: (String) -> Unit,
    onPrevious: () -> Unit,
    onNext: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            FilterChip(
                selected = period == "WEEK",
                onClick = { onPeriodChange("WEEK") },
                label = { Text(stringResource(R.string.attendance_week), fontSize = tanweerTextSize(10f)) }
            )
            FilterChip(
                selected = period == "MONTH",
                onClick = { onPeriodChange("MONTH") },
                label = { Text(stringResource(R.string.attendance_month), fontSize = tanweerTextSize(10f)) }
            )
        }
        Spacer(Modifier.weight(1f))
        if (period == "MONTH" || period == "WEEK") {
            IconButton(onClick = onPrevious, modifier = Modifier.size(30.dp)) {
                Icon(Icons.Default.ChevronLeft, null, tint = AttendanceCyan)
            }
            Text(
                text = monthLabel,
                color = TextPrimary,
                fontSize = tanweerTextSize(10f),
                fontWeight = FontWeight.Bold
            )
            IconButton(
                onClick = onNext,
                enabled = canGoForward,
                modifier = Modifier.size(30.dp)
            ) {
                Icon(
                    Icons.Default.ChevronRight,
                    null,
                    tint = if (canGoForward) AttendanceCyan else TextMuted
                )
            }
        }
    }
}

@Composable
private fun AttendanceSummaryStrip(
    present: Int,
    absent: Int,
    excused: Int,
    pending: Int,
    notEnabled: Int
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        AttendanceMetricPill(stringResource(R.string.attendance_present_count), present, AttendanceMint)
        AttendanceMetricPill(stringResource(R.string.attendance_absent_count), absent, AttendanceRose)
        AttendanceMetricPill(stringResource(R.string.attendance_excused_count), excused, AttendanceAmber)
        AttendanceMetricPill(stringResource(R.string.attendance_pending_count), pending, AttendanceBlue)
        if (notEnabled > 0) AttendanceMetricPill(stringResource(R.string.attendance_not_enabled), notEnabled, TextMuted)
    }
}

@Composable
private fun AttendanceMetricPill(label: String, count: Int, color: Color) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(13.dp))
            .background(color.copy(alpha = 0.09f))
            .border(1.dp, color.copy(alpha = 0.18f), RoundedCornerShape(13.dp))
            .padding(horizontal = 11.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(count.toString(), color = color, fontSize = tanweerTextSize(13f), fontWeight = FontWeight.Black)
        Spacer(Modifier.width(6.dp))
        Text(label, color = TextSecondary, fontSize = tanweerTextSize(9f))
    }
}

@Composable
private fun AttendanceSearchField(value: String, onValueChange: (String) -> Unit) {
    GlassCard(
        modifier = Modifier.fillMaxWidth(),
        backgroundColor = MidnightSurface,
        borderColor = GlassBorderSubtle
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.Search, null, tint = AttendanceCyan)
            Spacer(Modifier.width(9.dp))
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = true,
                textStyle = androidx.compose.ui.text.TextStyle(
                    color = TextPrimary,
                    fontSize = tanweerTextSize(12f)
                ),
                cursorBrush = Brush.linearGradient(listOf(AttendanceCyan, AttendanceMint)),
                decorationBox = { inner ->
                    Box {
                        if (value.isEmpty()) {
                            Text(
                                stringResource(R.string.attendance_search_students),
                                color = TextMuted,
                                fontSize = tanweerTextSize(11f)
                            )
                        }
                        inner()
                    }
                },
                modifier = Modifier.weight(1f)
            )
            if (value.isNotEmpty()) {
                IconButton(onClick = { onValueChange("") }, modifier = Modifier.size(28.dp)) {
                    Icon(Icons.Default.Close, null, tint = TextMuted, modifier = Modifier.size(16.dp))
                }
            }
        }
    }
}


@Composable
private fun AttendanceRosterMatrix(
    roster: AttendanceRosterResponse,
    students: List<AttendanceStudentRow>,
    onCellClick: (AttendanceStudentRow, com.magd.tanweer.data.model.AttendanceCell) -> Unit
) {
    val dates = roster.dates
    val matrixDescription = stringResource(R.string.attendance_matrix_accessibility)
    var horizontalOffset by remember(roster.group?.groupId, dates) { mutableFloatStateOf(0f) }

    if (students.isEmpty()) {
        AttendanceEmptyCard(
            title = stringResource(R.string.attendance_no_students),
            icon = Icons.Default.People
        )
        return
    }

    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        val nameWidth = AttendanceNameWidth
        val gridViewportWidth = (maxWidth - nameWidth).coerceAtLeast(96.dp)
        val gridContentWidth = AttendanceCellWidth * dates.size
        val density = androidx.compose.ui.platform.LocalDensity.current
        val gridViewportPx = with(density) { gridViewportWidth.toPx() }
        val gridContentPx = with(density) { gridContentWidth.toPx() }
        val maxOffset = (gridContentPx - gridViewportPx).coerceAtLeast(0f)

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(Color(0xFF0B1423))
                .border(1.dp, AttendanceCyan.copy(alpha = 0.18f), RoundedCornerShape(16.dp))
                .pointerInput(maxOffset) {
                    detectHorizontalDragGestures { change, dragAmount ->
                        change.consume()
                        horizontalOffset = (horizontalOffset - dragAmount).coerceIn(0f, maxOffset)
                    }
                }
                .semantics {
                    contentDescription = matrixDescription
                }
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(54.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .width(nameWidth)
                        .fillMaxHeight()
                        .background(Color(0xFF15283A))
                        .padding(horizontal = 10.dp),
                    contentAlignment = Alignment.CenterStart
                ) {
                    Text(
                        text = stringResource(R.string.attendance_students),
                        color = AttendanceCyan,
                        fontSize = tanweerTextSize(11f),
                        fontWeight = FontWeight.Bold
                    )
                }
                Box(
                    modifier = Modifier
                        .width(gridViewportWidth)
                        .fillMaxHeight()
                        .clipToBounds()
                ) {
                    Row(
                        modifier = Modifier
                            .width(gridContentWidth)
                            .offset { IntOffset(-horizontalOffset.roundToInt(), 0) }
                    ) {
                        dates.forEach { date ->
                            AttendanceDayHeaderCell(date)
                        }
                    }
                }
            }

            HorizontalDivider(color = Color.White.copy(alpha = 0.08f), thickness = 1.dp)

            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 180.dp, max = 560.dp)
            ) {
                items(students, key = { it.userId }) { student ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(58.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        AttendanceStudentNameCell(student)
                        Box(
                            modifier = Modifier
                                .width(gridViewportWidth)
                                .fillMaxHeight()
                                .clipToBounds()
                        ) {
                            Row(
                                modifier = Modifier
                                    .width(gridContentWidth)
                                    .offset { IntOffset(-horizontalOffset.roundToInt(), 0) }
                            ) {
                                val cellsByDate = remember(student.records) {
                                    student.records.associateBy { it.date }
                                }
                                dates.forEach { date ->
                                    val cell = cellsByDate[date]
                                        ?: com.magd.tanweer.data.model.AttendanceCell(date, "NOT_RECORDED")
                                    AttendanceStatusCell(
                                        status = cell.status,
                                        date = date,
                                        studentName = student.fullName,
                                        onClick = { onCellClick(student, cell) }
                                    )
                                }
                            }
                        }
                    }
                    HorizontalDivider(
                        modifier = Modifier.padding(start = nameWidth),
                        color = Color.White.copy(alpha = 0.055f),
                        thickness = 1.dp
                    )
                }
            }
        }

        if (maxOffset > 1f) {
            Row(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 7.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.50f))
                    .padding(horizontal = 10.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Default.Swipe, null, tint = AttendanceCyan, modifier = Modifier.size(13.dp))
                Spacer(Modifier.width(5.dp))
                Text(
                    text = stringResource(R.string.attendance_matrix_horizontal_hint),
                    color = TextSecondary,
                    fontSize = 9.sp
                )
            }
        }
    }
}

@Composable
private fun AttendanceDayHeaderCell(date: String) {
    val day = date.takeLast(2)
    val weekday = attendanceShortDay(date)
    Box(
        modifier = Modifier
            .width(AttendanceCellWidth)
            .fillMaxHeight()
            .background(Color(0xFF15283A))
            .border(0.35.dp, Color.White.copy(alpha = 0.045f)),
        contentAlignment = Alignment.Center
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Text(day, color = TextPrimary, fontSize = 11.sp, fontWeight = FontWeight.Black)
            Text(weekday, color = TextMuted, fontSize = 8.sp)
        }
    }
}

@Composable
private fun AttendanceStudentNameCell(student: AttendanceStudentRow) {
    Row(
        modifier = Modifier
            .width(AttendanceNameWidth)
            .fillMaxHeight()
            .background(Color(0xFF101D2D))
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(29.dp)
                .clip(CircleShape)
                .background(AttendanceBlue.copy(alpha = 0.16f))
                .border(1.dp, AttendanceBlue.copy(alpha = 0.26f), CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = student.fullName.trim().firstOrNull()?.toString().orEmpty(),
                color = AttendanceCyan,
                fontSize = 12.sp,
                fontWeight = FontWeight.Black
            )
        }
        Spacer(Modifier.width(7.dp))
        Text(
            text = student.fullName,
            color = TextPrimary,
            fontSize = tanweerTextSize(10f),
            fontWeight = FontWeight.SemiBold,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun AttendanceStatusCell(
    status: String,
    date: String,
    studentName: String,
    onClick: () -> Unit
) {
    val color = attendanceStatusColor(status)
    val label = when (status) {
        "PRESENT" -> stringResource(R.string.attendance_present)
        "ABSENT" -> stringResource(R.string.attendance_absent)
        "EXCUSED" -> stringResource(R.string.attendance_excused)
        "NOT_ENABLED" -> stringResource(R.string.attendance_not_enabled)
        else -> stringResource(R.string.attendance_not_recorded)
    }
    val cellDescription = stringResource(R.string.attendance_cell_accessibility, studentName, date, label)
    val glyph = when (status) {
        "PRESENT" -> "✓"
        "ABSENT" -> "×"
        "EXCUSED" -> stringResource(R.string.attendance_excused_symbol)
        "NOT_ENABLED" -> "—"
        else -> "·"
    }
    Box(
        modifier = Modifier
            .width(AttendanceCellWidth)
            .fillMaxHeight()
            .border(0.35.dp, Color.White.copy(alpha = 0.045f))
            .clickable(onClick = onClick)
            .semantics {
                contentDescription = cellDescription
            },
        contentAlignment = Alignment.Center
    ) {
        Canvas(Modifier.fillMaxSize().padding(4.dp)) {
            drawRoundRect(
                color = color.copy(alpha = when (status) {
                    "PRESENT", "ABSENT", "EXCUSED" -> 0.13f
                    "NOT_ENABLED" -> 0.035f
                    else -> 0.055f
                }),
                cornerRadius = androidx.compose.ui.geometry.CornerRadius(8.dp.toPx())
            )
            if (status == "PRESENT" || status == "ABSENT" || status == "EXCUSED") {
                drawCircle(
                    color = color.copy(alpha = 0.10f),
                    radius = size.minDimension * 0.30f
                )
            }
        }
        Text(
            text = glyph,
            color = color,
            fontSize = if (status == "NOT_RECORDED") 20.sp else 15.sp,
            fontWeight = FontWeight.Black
        )
    }
}

private fun attendanceStatusColor(status: String): Color = when (status) {
    "PRESENT" -> AttendanceMint
    "ABSENT" -> AttendanceRose
    "EXCUSED" -> AttendanceAmber
    "NOT_ENABLED" -> TextMuted
    else -> AttendanceBlue
}

private data class AttendanceCorrectionTarget(
    val student: AttendanceStudentRow,
    val date: String,
    val currentStatus: String
)

@Composable
private fun AttendanceCorrectionDialog(
    target: AttendanceCorrectionTarget,
    loading: Boolean,
    onDismiss: () -> Unit,
    onSave: (String, String) -> Unit
) {
    var selectedStatus by remember(target) {
        mutableStateOf(
            target.currentStatus.takeIf { it in listOf("PRESENT", "ABSENT", "EXCUSED") } ?: "PRESENT"
        )
    }
    var reason by rememberSaveable(target.student.userId, target.date) { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MidnightSurface,
        title = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    stringResource(R.string.attendance_correction),
                    color = AttendanceCyan,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    "${target.student.fullName} · ${target.date}",
                    color = TextSecondary,
                    fontSize = tanweerTextSize(11f)
                )
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.attendance_correction_status_title), color = TextPrimary, fontSize = tanweerTextSize(12f))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    listOf(
                        "PRESENT" to stringResource(R.string.attendance_present),
                        "ABSENT" to stringResource(R.string.attendance_absent),
                        "EXCUSED" to stringResource(R.string.attendance_excused)
                    ).forEach { (status, label) ->
                        FilterChip(
                            selected = selectedStatus == status,
                            onClick = { selectedStatus = status },
                            label = { Text(label, fontSize = tanweerTextSize(9f)) }
                        )
                    }
                }
                OutlinedTextField(
                    value = reason,
                    onValueChange = { if (it.length <= 500) reason = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.attendance_correction_reason)) },
                    placeholder = { Text(stringResource(R.string.attendance_correction_reason_hint)) },
                    minLines = 2,
                    maxLines = 4
                )
                Text(
                    text = stringResource(R.string.attendance_correction_audit_note),
                    color = TextMuted,
                    fontSize = tanweerTextSize(9f)
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { onSave(selectedStatus, reason.trim()) },
                enabled = reason.trim().length >= 5 && !loading,
                colors = ButtonDefaults.buttonColors(containerColor = AttendanceCyan, contentColor = MidnightBackground)
            ) {
                if (loading) {
                    CircularProgressIndicator(modifier = Modifier.size(17.dp), strokeWidth = 2.dp)
                } else {
                    Text(stringResource(R.string.attendance_save_correction), fontWeight = FontWeight.Bold)
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !loading) {
                Text(stringResource(R.string.common_cancel), color = TextSecondary)
            }
        }
    )
}



@Composable
fun StudentAttendanceHomeCard(viewModel: TanweerViewModel) {
    val context = LocalContext.current
    val user by viewModel.currentUser.collectAsStateWithLifecycle()
    val status by viewModel.myAttendanceStatus.collectAsStateWithLifecycle()
    val loading by viewModel.attendanceStatusLoading.collectAsStateWithLifecycle()
    val checkingIn by viewModel.attendanceCheckInLoading.collectAsStateWithLifecycle()

    LaunchedEffect(user?.id) {
        if (user?.role.equals("STUDENT", true) || user?.role.equals("MODERATOR", true)) {
            viewModel.loadMyAttendanceStatus()
        }
    }

    if (user?.role.equals("TEACHER", true) || user?.role.equals("ADMIN", true)) return
    if (status?.enabled != true) return

    val attendanceStatus = status?.status ?: "NOT_RECORDED"
    val present = attendanceStatus == "PRESENT"
    val absent = attendanceStatus == "ABSENT"
    val excused = attendanceStatus == "EXCUSED"
    val statusColor = when {
        present -> AttendanceMint
        absent -> AttendanceRose
        excused -> AttendanceAmber
        else -> AttendanceCyan
    }
    val statusLabel = when (attendanceStatus) {
        "PRESENT" -> stringResource(R.string.attendance_present_badge)
        "ABSENT" -> stringResource(R.string.attendance_absent)
        "EXCUSED" -> stringResource(R.string.attendance_excused)
        else -> stringResource(R.string.attendance_not_recorded)
    }
    val statusDescription = when (attendanceStatus) {
        "PRESENT" -> stringResource(R.string.attendance_student_checked_in_today, status?.attendanceDate.orEmpty())
        "ABSENT" -> stringResource(R.string.attendance_student_absent_today)
        "EXCUSED" -> stringResource(R.string.attendance_student_excused_today)
        else -> stringResource(R.string.attendance_student_window_open)
    }
    GlassCard(
        modifier = Modifier.fillMaxWidth(),
        backgroundColor = Color(0xFF112B33),
        borderColor = statusColor.copy(alpha = 0.48f)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier.size(58.dp),
                contentAlignment = Alignment.Center
            ) {
                Canvas(Modifier.fillMaxSize()) {
                    drawCircle(
                        brush = Brush.radialGradient(
                            listOf(AttendanceCyan.copy(alpha = 0.34f), Color.Transparent)
                        )
                    )
                    drawCircle(
                        color = statusColor.copy(alpha = 0.72f),
                        radius = size.minDimension * 0.30f,
                        style = Stroke(width = 2.dp.toPx())
                    )
                }
                Icon(
                    imageVector = if (present) Icons.Default.CheckCircle else Icons.Default.Fingerprint,
                    contentDescription = null,
                    tint = statusColor,
                    modifier = Modifier.size(30.dp)
                )
            }
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(
                    text = if (present) stringResource(R.string.attendance_checked_in)
                    else if (absent || excused) statusLabel
                    else stringResource(R.string.attendance_check_in),
                    color = statusColor,
                    fontWeight = FontWeight.Bold,
                    fontSize = tanweerTextSize(13f)
                )
                Text(
                    text = status?.groupName.orEmpty(),
                    color = TextSecondary,
                    fontSize = tanweerTextSize(10f)
                )
                Text(
                    text = if (present) {
                        stringResource(R.string.attendance_student_checked_in_today, status?.attendanceDate.orEmpty())
                    } else {
                        stringResource(R.string.attendance_student_window_open)
                    },
                    color = TextMuted,
                    fontSize = tanweerTextSize(9f)
                )
            }
            Spacer(Modifier.width(8.dp))
            if (present || absent || excused) {
                GlassPill(
                    text = statusLabel,
                    color = statusColor,
                    bgColor = statusColor.copy(alpha = 0.12f)
                )
            } else {
                Button(
                    onClick = {
                        viewModel.checkInAttendance { success, message ->
                            val toastMessage = when {
                                !success -> message
                                message == "ALREADY_RECORDED" -> context.getString(R.string.attendance_checkin_already)
                                else -> context.getString(R.string.attendance_checkin_success)
                            }
                            Toast.makeText(context, toastMessage, Toast.LENGTH_SHORT).show()
                        }
                    },
                    enabled = !checkingIn && !loading,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = AttendanceCyan,
                        contentColor = MidnightBackground,
                        disabledContainerColor = AttendanceCyan.copy(alpha = 0.25f)
                    ),
                    contentPadding = PaddingValues(horizontal = 13.dp, vertical = 10.dp),
                    shape = RoundedCornerShape(13.dp)
                ) {
                    if (checkingIn) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(17.dp),
                            strokeWidth = 2.dp,
                            color = MidnightBackground
                        )
                    } else {
                        Text(
                            stringResource(R.string.attendance_home_check_in_short),
                            fontSize = tanweerTextSize(11f),
                            fontWeight = FontWeight.Black
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun AttendanceDashboardEntryCard(
    isAdmin: Boolean,
    onClick: () -> Unit
) {
    GlassCard(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        backgroundColor = Color(0xFF102633),
        borderColor = AttendanceCyan.copy(alpha = 0.38f)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(RoundedCornerShape(15.dp))
                    .background(
                        Brush.linearGradient(
                            listOf(AttendanceCyan.copy(alpha = 0.24f), AttendanceBlue.copy(alpha = 0.12f))
                        )
                    ),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Default.CalendarMonth,
                    contentDescription = null,
                    tint = AttendanceCyan,
                    modifier = Modifier.size(25.dp)
                )
            }
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(
                    text = stringResource(
                        if (isAdmin) R.string.attendance_admin_entry else R.string.attendance_teacher_entry
                    ),
                    color = AttendanceCyan,
                    fontSize = tanweerTextSize(13f),
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = if (isAdmin) stringResource(R.string.attendance_admin_entry_subtitle)
                    else stringResource(R.string.attendance_teacher_entry_subtitle),
                    color = TextSecondary,
                    fontSize = tanweerTextSize(10f)
                )
            }
            Icon(Icons.AutoMirrored.Filled.ArrowForwardIos, null, tint = AttendanceCyan, modifier = Modifier.size(16.dp))
        }
    }
}

@Composable
private fun AttendanceLoadingCard() {
    GlassCard(
        modifier = Modifier.fillMaxWidth(),
        backgroundColor = MidnightSurface,
        borderColor = GlassBorderSubtle
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center
        ) {
            CircularProgressIndicator(
                modifier = Modifier.size(20.dp),
                strokeWidth = 2.dp,
                color = AttendanceCyan
            )
            Spacer(Modifier.width(10.dp))
            Text(stringResource(R.string.attendance_loading), color = TextSecondary, fontSize = tanweerTextSize(11f))
        }
    }
}

@Composable
private fun AttendanceEmptyCard(title: String, icon: androidx.compose.ui.graphics.vector.ImageVector) {
    GlassCard(
        modifier = Modifier.fillMaxWidth(),
        backgroundColor = MidnightSurface,
        borderColor = GlassBorderSubtle
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(vertical = 13.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(icon, null, tint = AttendanceCyan, modifier = Modifier.size(29.dp))
            Text(title, color = TextSecondary, fontSize = tanweerTextSize(11f), textAlign = TextAlign.Center)
        }
    }
}

@Composable
private fun AttendanceInlineError(message: String, onRetry: () -> Unit) {
    GlassCard(
        modifier = Modifier.fillMaxWidth(),
        backgroundColor = Color(0xFF2B1D2A),
        borderColor = AttendanceRose.copy(alpha = 0.38f)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(Icons.Default.ErrorOutline, null, tint = AttendanceRose)
            Spacer(Modifier.width(8.dp))
            Text(
                message,
                color = TextSecondary,
                fontSize = tanweerTextSize(10f),
                modifier = Modifier.weight(1f)
            )
            TextButton(onClick = onRetry) {
                Text(stringResource(R.string.attendance_retry), color = AttendanceCyan)
            }
        }
    }
}

private fun attendanceDateRange(period: String, monthOffset: Int): Pair<String, String> {
    val timezone = TimeZone.getTimeZone("Asia/Aden")
    val today = Calendar.getInstance(timezone)
    val formatter = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { timeZone = timezone }

    if (period == "MONTH") {
        val start = (today.clone() as Calendar).apply {
            add(Calendar.MONTH, monthOffset)
            set(Calendar.DAY_OF_MONTH, 1)
        }
        val end = (start.clone() as Calendar).apply {
            set(Calendar.DAY_OF_MONTH, getActualMaximum(Calendar.DAY_OF_MONTH))
        }
        if (monthOffset == 0) end.timeInMillis = today.timeInMillis
        return formatter.format(start.time) to formatter.format(end.time)
    }

    val start = (today.clone() as Calendar).apply {
        firstDayOfWeek = Calendar.SUNDAY
        set(Calendar.DAY_OF_WEEK, Calendar.SUNDAY)
        add(Calendar.WEEK_OF_YEAR, monthOffset)
    }
    val end = (start.clone() as Calendar).apply { add(Calendar.DAY_OF_YEAR, 6) }
    if (monthOffset == 0) end.timeInMillis = today.timeInMillis
    return formatter.format(start.time) to formatter.format(end.time)
}

private fun attendancePeriodLabel(period: String, offset: Int): String {
    val timezone = TimeZone.getTimeZone("Asia/Aden")
    val calendar = Calendar.getInstance(timezone).apply {
        if (period == "MONTH") {
            add(Calendar.MONTH, offset)
            set(Calendar.DAY_OF_MONTH, 1)
        } else {
            firstDayOfWeek = Calendar.SUNDAY
            set(Calendar.DAY_OF_WEEK, Calendar.SUNDAY)
            add(Calendar.WEEK_OF_YEAR, offset)
        }
    }
    return if (period == "MONTH") {
        SimpleDateFormat("MMMM yyyy", Locale.getDefault()).apply { timeZone = timezone }.format(calendar.time)
    } else {
        val end = (calendar.clone() as Calendar).apply { add(Calendar.DAY_OF_YEAR, 6) }
        val dayFormat = SimpleDateFormat("d MMM", Locale.getDefault()).apply { timeZone = timezone }
        dayFormat.format(calendar.time) + " – " + dayFormat.format(end.time)
    }
}
private fun attendanceShortDay(date: String): String {
    return runCatching {
        val timezone = TimeZone.getTimeZone("Asia/Aden")
        val parsed = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply {
            timeZone = timezone
            isLenient = false
        }.parse(date)
        SimpleDateFormat("EEE", Locale.getDefault()).apply { timeZone = timezone }.format(parsed!!)
    }.getOrDefault("—")
}
