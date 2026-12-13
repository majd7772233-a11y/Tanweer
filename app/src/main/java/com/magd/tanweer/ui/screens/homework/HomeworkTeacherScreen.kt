package com.magd.tanweer.ui.screens.homework

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.magd.tanweer.R
import com.magd.tanweer.data.model.HomeworkV2Kind
import com.magd.tanweer.data.model.HomeworkV2StatusLabels
import com.magd.tanweer.data.model.HomeworkVersionSummary
import com.magd.tanweer.data.model.TeacherHomeworksResponse
import com.magd.tanweer.data.model.TeacherHomeworkSummary
import com.magd.tanweer.ui.TanweerViewModel
import com.magd.tanweer.ui.components.*
import com.magd.tanweer.ui.theme.*
import kotlinx.coroutines.launch

@Composable
fun HomeworkTeacherScreen(
    viewModel: TanweerViewModel
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val currentUser by viewModel.currentUser.collectAsStateWithLifecycle()
    val teacherId = currentUser?.id.orEmpty()
    val isComposerOpen by viewModel.isHomeworkComposerOpen.collectAsStateWithLifecycle()
    val isReportsOpen by viewModel.isTeacherReportsOpen.collectAsStateWithLifecycle()

    val localDrafts by viewModel.homeworkV2Repository
        .observeComposerDrafts(teacherId)
        .collectAsStateWithLifecycle(initialValue = emptyList())

    var teacherData by remember { mutableStateOf<TeacherHomeworksResponse?>(null) }
    var isLoading by remember { mutableStateOf(true) }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    var selectedStatusFilter by rememberSaveable { mutableStateOf<String?>(null) }

    var activeReviewHomework by remember { mutableStateOf<TeacherHomeworkSummary?>(null) }
    var reportFocusHomeworkId by rememberSaveable { mutableStateOf<String?>(null) }
    var deleteCandidate by remember { mutableStateOf<TeacherHomeworkSummary?>(null) }
    var rescheduleCandidate by remember { mutableStateOf<TeacherHomeworkSummary?>(null) }
    var versionHistoryTitle by remember { mutableStateOf<String?>(null) }
    var versionHistoryList by remember { mutableStateOf<List<HomeworkVersionSummary>>(emptyList()) }

    fun reloadTeacherHomeworks() {
        scope.launch {
            isLoading = true
            errorMsg = null
            val res = viewModel.homeworkV2Repository.getTeacherHomeworks(status = selectedStatusFilter)
            isLoading = false
            res.onSuccess { teacherData = it }
                .onFailure { errorMsg = it.message ?: context.getString(R.string.hw_teacher_load_error) }
        }
    }

    LaunchedEffect(selectedStatusFilter, isComposerOpen) {
        if (!isComposerOpen) reloadTeacherHomeworks()
    }

    if (isReportsOpen || reportFocusHomeworkId != null) {
        HomeworkReportsScreen(
            viewModel = viewModel,
            initialHomeworkId = reportFocusHomeworkId,
            onClose = {
                reportFocusHomeworkId = null
                viewModel.closeTeacherReports()
            }
        )
        return
    }

    if (activeReviewHomework != null) {
        HomeworkSubmissionReviewScreen(
            viewModel = viewModel,
            homeworkId = activeReviewHomework!!.id,
            homeworkTitle = activeReviewHomework!!.title,
            onClose = {
                activeReviewHomework = null
                reloadTeacherHomeworks()
            }
        )
        return
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(MidnightBackground)
            .padding(horizontal = 16.dp)
            .testTag("teacher_homework_hub"),
        contentPadding = PaddingValues(top = 16.dp, bottom = 96.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(stringResource(R.string.hw_teacher_title), style = AppTypography.SectionHeader.copy(color = CyanAccent))
                        Text(
                            text = stringResource(R.string.hw_teacher_subtitle),
                            color = TextSecondary,
                            fontSize = tanweerTextSize(12f)
                        )
                    }
                    IconButton(onClick = { reloadTeacherHomeworks() }, modifier = Modifier.minimumInteractiveComponentSize()) {
                        Icon(Icons.Default.Refresh, contentDescription = stringResource(R.string.common_refresh), tint = CyanAccent)
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    GlassButton(
                        text = stringResource(R.string.hw_teacher_new_btn),
                        icon = Icons.Default.Add,
                        color = CyanAccent,
                        textColor = TextOnAccent,
                        onClick = { viewModel.openHomeworkComposer() },
                        modifier = Modifier.weight(1f).testTag("teacher_new_homework_btn")
                    )
                    GlassButton(
                        text = stringResource(R.string.hw_teacher_reports_btn),
                        color = WarmAmber,
                        textColor = TextOnAccent,
                        onClick = { viewModel.openTeacherReports() },
                        modifier = Modifier.weight(1f).testTag("teacher_open_reports_btn")
                    )
                }
            }
        }

        // Saved Local Composer Drafts Banner
        if (localDrafts.isNotEmpty()) {
            item {
                GlassCard(
                    modifier = Modifier.fillMaxWidth(),
                    backgroundColor = WarmAmber.copy(alpha = 0.12f),
                    borderColor = WarmAmber
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(stringResource(R.string.hw_teacher_local_drafts_header, localDrafts.size), color = WarmAmber, fontWeight = FontWeight.Bold, fontSize = tanweerTextSize(12f))
                        localDrafts.take(3).forEach { draft ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = stringResource(R.string.hw_teacher_local_draft_step, draft.stepIndex + 1),
                                    color = TextPrimary,
                                    fontSize = tanweerTextSize(12f),
                                    modifier = Modifier.weight(1f)
                                )
                                Row {
                                    TextButton(onClick = { viewModel.openHomeworkComposer(draftId = draft.draftId) }) {
                                        Text(stringResource(R.string.hw_teacher_resume_draft), color = CyanAccent)
                                    }
                                    TextButton(onClick = {
                                        scope.launch { viewModel.homeworkV2Repository.deleteComposerDraft(draft.draftId) }
                                    }) {
                                        Text(stringResource(R.string.common_delete), color = RubyRed)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // Status Filter Chips
        item {
            val allLabel = stringResource(R.string.common_all)
            val publishedLabel = stringResource(R.string.hw_teacher_filter_published)
            val scheduledLabel = stringResource(R.string.hw_teacher_filter_scheduled)
            val draftLabel = stringResource(R.string.hw_teacher_filter_draft)
            val closedLabel = stringResource(R.string.hw_teacher_filter_closed)
            val archivedLabel = stringResource(R.string.hw_teacher_filter_archived)
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                val statuses = listOf(
                    null to allLabel,
                    "PUBLISHED" to publishedLabel,
                    "SCHEDULED" to scheduledLabel,
                    "DRAFT" to draftLabel,
                    "CLOSED" to closedLabel,
                    "ARCHIVED" to archivedLabel
                )
                items(statuses) { (key, label) ->
                    FilterChip(
                        selected = selectedStatusFilter == key,
                        onClick = { selectedStatusFilter = key },
                        label = { Text(label) },
                        modifier = Modifier.testTag("hw_teacher_filter_${key?.lowercase() ?: "all"}")
                    )
                }
            }
        }

        if (errorMsg != null) {
            item {
                GlassCard(modifier = Modifier.fillMaxWidth(), backgroundColor = RubyRed.copy(alpha = 0.12f), borderColor = RubyRed) {
                    Text(errorMsg!!, color = RubyRed, fontSize = tanweerTextSize(12f))
                }
            }
        }

        val homeworks = teacherData?.homeworks.orEmpty()
        if (isLoading && teacherData == null) {
            item {
                Box(modifier = Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = CyanAccent)
                }
            }
        } else if (homeworks.isEmpty()) {
            item {
                EmptyStateGlass(
                    title = stringResource(R.string.hw_teacher_empty_title),
                    subtitle = stringResource(R.string.hw_teacher_empty_subtitle),
                    icon = "📝",
                    actionButtonText = stringResource(R.string.hw_teacher_empty_cta),
                    onActionClick = { viewModel.openHomeworkComposer() }
                )
            }
        } else {
            items(homeworks, key = { it.id }) { hw ->
                val kind = HomeworkV2Kind.fromApi(hw.kind)
                val statusColor = when (hw.status.uppercase()) {
                    "PUBLISHED" -> EmeraldGreen
                    "SCHEDULED" -> ElectricBlue
                    "DRAFT" -> WarmAmber
                    "CLOSED" -> ElectricBlue
                    else -> TextMuted
                }
                GlassCard(
                    modifier = Modifier.fillMaxWidth().testTag("teacher_hw_card_${hw.id}"),
                    backgroundColor = MidnightSurface,
                    borderColor = statusColor.copy(alpha = 0.45f)
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                GlassPill(
                                    text = "${hw.subjectIcon ?: "📘"} ${hw.subjectName} • ${hw.groupName}",
                                    color = CyanAccent,
                                    bgColor = CyanAccent.copy(alpha = 0.14f)
                                )
                                GlassPill(
                                    text = "${kind.icon} ${kind.labelAr}",
                                    color = TextSecondary,
                                    bgColor = GlassSurface
                                )
                            }
                            GlassPill(
                                text = HomeworkV2StatusLabels.teacherHwStatusLabel(hw.status),
                                color = statusColor,
                                bgColor = statusColor.copy(alpha = 0.16f)
                            )
                        }

                        Text(hw.title, color = TextPrimary, fontWeight = FontWeight.Bold, fontSize = tanweerTextSize(15f), maxLines = 2, overflow = TextOverflow.Ellipsis)

                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                            hw.versionNumber?.let { ver ->
                                GlassPill(
                                    text = stringResource(R.string.hw_v2_version_badge, ver),
                                    color = CyanAccent,
                                    bgColor = CyanAccent.copy(alpha = 0.12f)
                                )
                            }
                            hw.draftVersionNumber?.let { dVer ->
                                GlassPill(
                                    text = stringResource(R.string.hw_teacher_draft_version_pill, dVer),
                                    color = WarmAmber,
                                    bgColor = WarmAmber.copy(alpha = 0.14f)
                                )
                            }
                            if (hw.attemptsCount > 0) {
                                GlassPill(
                                    text = stringResource(R.string.hw_teacher_attempts_pill, hw.attemptsCount),
                                    color = TextSecondary,
                                    bgColor = GlassSurface
                                )
                            }
                        }

                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text(stringResource(R.string.hw_teacher_due_date, hw.dueDate), color = TextMuted, fontSize = tanweerTextSize(11f))
                            Text(
                                text = stringResource(R.string.hw_teacher_submissions_summary, hw.submittedCount, hw.totalStudents, hw.needsReviewCount),
                                color = if (hw.needsReviewCount > 0) WarmAmber else CyanAccent,
                                fontWeight = FontWeight.Bold,
                                fontSize = tanweerTextSize(11f)
                            )
                        }

                        if (hw.status == "SCHEDULED" && hw.scheduledPublishAt != null) {
                            Text(
                                text = stringResource(
                                    R.string.hw_teacher_scheduled_at,
                                    formatScheduledPublishTimestamp(hw.scheduledPublishAt)
                                ),
                                color = ElectricBlue,
                                fontWeight = FontWeight.Bold,
                                fontSize = tanweerTextSize(11f),
                                modifier = Modifier.testTag("teacher_hw_scheduled_at_${hw.id}")
                            )
                        }

                        val publishBtnText = stringResource(R.string.hw_teacher_publish_btn)
                        val rescheduleBtnText = stringResource(R.string.hw_teacher_reschedule_btn)
                        val cancelScheduleBtnText = stringResource(R.string.hw_teacher_cancel_schedule_btn)
                        val deleteBtnText = stringResource(R.string.common_delete)
                        val reviewsBtnText = stringResource(R.string.hw_teacher_reviews_btn, hw.submittedCount)
                        val analyticsBtnText = stringResource(R.string.hw_teacher_analytics_btn)
                        val editBtnText = stringResource(R.string.common_edit)
                        val versionsBtnText = stringResource(R.string.hw_teacher_versions_btn)
                        val remindBtnText = stringResource(R.string.hw_teacher_remind_btn)
                        val closeBtnText = stringResource(R.string.hw_teacher_close_btn)
                        val archiveBtnText = stringResource(R.string.hw_teacher_archive_btn)
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            if (hw.status == "DRAFT" || hw.status == "SCHEDULED") {
                                item {
                                    GlassButton(
                                        text = publishBtnText,
                                        size = GlassButtonSize.COMPACT,
                                        color = EmeraldGreen,
                                        textColor = TextOnAccent,
                                        onClick = {
                                            scope.launch {
                                                viewModel.homeworkV2Repository.publishHomeworkV2(hw.id)
                                                    .onSuccess {
                                                        Toast.makeText(context, context.getString(R.string.hw_teacher_published_toast), Toast.LENGTH_SHORT).show()
                                                        reloadTeacherHomeworks()
                                                    }
                                                    .onFailure { Toast.makeText(context, it.message, Toast.LENGTH_SHORT).show() }
                                            }
                                        }
                                    )
                                }
                            }
                            if (hw.status == "SCHEDULED") {
                                item {
                                    GlassOutlinedButton(
                                        text = rescheduleBtnText,
                                        size = GlassButtonSize.COMPACT,
                                        borderColor = ElectricBlue,
                                        textColor = ElectricBlue,
                                        onClick = { rescheduleCandidate = hw },
                                        modifier = Modifier.testTag("teacher_reschedule_btn_${hw.id}")
                                    )
                                }
                                item {
                                    GlassOutlinedButton(
                                        text = cancelScheduleBtnText,
                                        size = GlassButtonSize.COMPACT,
                                        borderColor = RubyRed,
                                        textColor = RubyRed,
                                        onClick = {
                                            scope.launch {
                                                viewModel.homeworkV2Repository.cancelHomeworkScheduleV2(hw.id)
                                                    .onSuccess {
                                                        Toast.makeText(context, context.getString(R.string.hw_teacher_schedule_cancelled_toast), Toast.LENGTH_SHORT).show()
                                                        reloadTeacherHomeworks()
                                                    }
                                                    .onFailure { Toast.makeText(context, it.message, Toast.LENGTH_SHORT).show() }
                                            }
                                        },
                                        modifier = Modifier.testTag("teacher_cancel_schedule_btn_${hw.id}")
                                    )
                                }
                            }
                            if (hw.status == "DRAFT") {
                                item {
                                    GlassOutlinedButton(
                                        text = deleteBtnText,
                                        size = GlassButtonSize.COMPACT,
                                        borderColor = RubyRed,
                                        textColor = RubyRed,
                                        onClick = { deleteCandidate = hw }
                                    )
                                }
                            }
                            if (hw.status != "DRAFT" && hw.status != "SCHEDULED") {
                                item {
                                    GlassButton(
                                        text = reviewsBtnText,
                                        size = GlassButtonSize.COMPACT,
                                        color = CyanAccent,
                                        textColor = TextOnAccent,
                                        onClick = { activeReviewHomework = hw }
                                    )
                                }
                                item {
                                    GlassOutlinedButton(
                                        text = analyticsBtnText,
                                        size = GlassButtonSize.COMPACT,
                                        onClick = { reportFocusHomeworkId = hw.id }
                                    )
                                }
                            }
                            item {
                                GlassOutlinedButton(
                                    text = editBtnText,
                                    size = GlassButtonSize.COMPACT,
                                    onClick = { viewModel.openHomeworkComposer(editHomeworkId = hw.id) }
                                )
                            }
                            if (hw.status != "DRAFT" && hw.status != "SCHEDULED") {
                                item {
                                    GlassOutlinedButton(
                                        text = versionsBtnText,
                                        size = GlassButtonSize.COMPACT,
                                        onClick = {
                                            scope.launch {
                                                viewModel.homeworkV2Repository.getHomeworkVersions(hw.id)
                                                    .onSuccess { res ->
                                                        versionHistoryTitle = hw.title
                                                        versionHistoryList = res.versions
                                                    }
                                                    .onFailure { Toast.makeText(context, it.message, Toast.LENGTH_SHORT).show() }
                                            }
                                        }
                                    )
                                }
                            }
                            if (hw.status == "PUBLISHED") {
                                item {
                                    GlassOutlinedButton(
                                        text = remindBtnText,
                                        size = GlassButtonSize.COMPACT,
                                        borderColor = WarmAmber,
                                        textColor = WarmAmber,
                                        onClick = {
                                            scope.launch {
                                                viewModel.homeworkV2Repository.remindHomeworkV2(hw.id)
                                                    .onSuccess { res ->
                                                        Toast.makeText(context, res.message ?: context.getString(R.string.hw_teacher_reminded_toast), Toast.LENGTH_SHORT).show()
                                                    }
                                                    .onFailure { Toast.makeText(context, it.message, Toast.LENGTH_SHORT).show() }
                                            }
                                        }
                                    )
                                }
                                item {
                                    GlassOutlinedButton(
                                        text = closeBtnText,
                                        size = GlassButtonSize.COMPACT,
                                        onClick = {
                                            scope.launch {
                                                viewModel.homeworkV2Repository.closeHomeworkV2(hw.id)
                                                    .onSuccess { reloadTeacherHomeworks() }
                                                    .onFailure { Toast.makeText(context, it.message, Toast.LENGTH_SHORT).show() }
                                            }
                                        }
                                    )
                                }
                            }
                            if (hw.status == "CLOSED") {
                                item {
                                    GlassOutlinedButton(
                                        text = archiveBtnText,
                                        size = GlassButtonSize.COMPACT,
                                        onClick = {
                                            scope.launch {
                                                viewModel.homeworkV2Repository.archiveHomeworkV2(hw.id)
                                                    .onSuccess { reloadTeacherHomeworks() }
                                                    .onFailure { Toast.makeText(context, it.message, Toast.LENGTH_SHORT).show() }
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

    if (deleteCandidate != null) {
        AlertDialog(
            onDismissRequest = { deleteCandidate = null },
            containerColor = MidnightSurface,
            title = { Text(stringResource(R.string.hw_teacher_delete_draft_title), color = RubyRed, fontWeight = FontWeight.Bold) },
            text = { Text(stringResource(R.string.hw_teacher_delete_draft_msg, deleteCandidate!!.title), color = TextPrimary) },
            confirmButton = {
                TextButton(onClick = {
                    val target = deleteCandidate!!
                    deleteCandidate = null
                    scope.launch {
                        viewModel.homeworkV2Repository.deleteHomeworkV2(target.id)
                            .onSuccess { msg ->
                                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                                reloadTeacherHomeworks()
                            }
                            .onFailure { Toast.makeText(context, it.message, Toast.LENGTH_SHORT).show() }
                    }
                }) {
                    Text(stringResource(R.string.common_delete), color = RubyRed)
                }
            },
            dismissButton = {
                TextButton(onClick = { deleteCandidate = null }) {
                    Text(stringResource(R.string.common_cancel), color = TextSecondary)
                }
            }
        )
    }

    if (versionHistoryTitle != null) {
        AlertDialog(
            modifier = Modifier.testTag("teacher_versions_dialog"),
            onDismissRequest = { versionHistoryTitle = null },
            containerColor = MidnightSurface,
            title = {
                Text(
                    stringResource(R.string.hw_teacher_versions_dialog_title, versionHistoryTitle!!),
                    color = CyanAccent,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                if (versionHistoryList.isEmpty()) {
                    Text(stringResource(R.string.hw_teacher_versions_empty), color = TextSecondary)
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        versionHistoryList.forEach { ver ->
                            GlassCard(
                                modifier = Modifier.fillMaxWidth()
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
                                            "v${ver.versionNumber} • ${ver.title}",
                                            color = TextPrimary,
                                            fontWeight = FontWeight.Bold,
                                            modifier = Modifier.weight(1f),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        GlassPill(
                                            text = HomeworkV2StatusLabels.versionStatusLabel(ver.versionStatus),
                                            color = if (ver.versionStatus == "PUBLISHED") EmeraldGreen else WarmAmber,
                                            bgColor = if (ver.versionStatus == "PUBLISHED") EmeraldGreen.copy(alpha = 0.14f) else WarmAmber.copy(alpha = 0.14f)
                                        )
                                    }
                                    Text(
                                        stringResource(R.string.hw_teacher_version_meta, ver.questionsCount, ver.totalPoints.toInt(), ver.attemptsCount),
                                        color = TextSecondary,
                                        fontSize = tanweerTextSize(11f)
                                    )
                                    ver.publishReason?.takeIf { it.isNotBlank() }?.let { reason ->
                                        Text(
                                            stringResource(R.string.hw_teacher_version_reason, reason),
                                            color = CyanAccent,
                                            fontSize = tanweerTextSize(11f)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    modifier = Modifier.testTag("teacher_versions_close_button"),
                    onClick = { versionHistoryTitle = null }
                ) {
                    Text(stringResource(R.string.common_close), color = CyanAccent)
                }
            }
        )
    }

    if (rescheduleCandidate != null) {
        val target = rescheduleCandidate!!
        SchedulePublishDialog(
            initialMillis = target.scheduledPublishAt,
            onDismiss = { rescheduleCandidate = null },
            onConfirm = { newMillis ->
                rescheduleCandidate = null
                scope.launch {
                    viewModel.homeworkV2Repository.scheduleHomeworkV2(target.id, newMillis)
                        .onSuccess {
                            Toast.makeText(context, context.getString(R.string.hw_teacher_rescheduled_toast), Toast.LENGTH_SHORT).show()
                            reloadTeacherHomeworks()
                        }
                        .onFailure {
                            Toast.makeText(
                                context,
                                it.message ?: context.getString(R.string.hwv2_repo_schedule_hw_err),
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                }
            }
        )
    }
}
