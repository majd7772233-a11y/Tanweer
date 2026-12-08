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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.magd.tanweer.data.model.HomeworkV2Kind
import com.magd.tanweer.data.model.HomeworkV2StatusLabels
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

    fun reloadTeacherHomeworks() {
        scope.launch {
            isLoading = true
            errorMsg = null
            val res = viewModel.homeworkV2Repository.getTeacherHomeworks(status = selectedStatusFilter)
            isLoading = false
            res.onSuccess { teacherData = it }
                .onFailure { errorMsg = it.message ?: "تعذر تحميل واجبات الأستاذ" }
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
                        Text("إدارة الواجبات والمراجعة 🎓", style = AppTypography.SectionHeader.copy(color = CyanAccent))
                        Text(
                            text = "إنشاء، تصحيح، متابعة التسليمات وتقارير الأداء",
                            color = TextSecondary,
                            fontSize = tanweerTextSize(12f)
                        )
                    }
                    IconButton(onClick = { reloadTeacherHomeworks() }, modifier = Modifier.minimumInteractiveComponentSize()) {
                        Icon(Icons.Default.Refresh, contentDescription = "تحديث", tint = CyanAccent)
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    GlassButton(
                        text = "+ واجب جديد",
                        icon = Icons.Default.Add,
                        color = CyanAccent,
                        textColor = TextOnAccent,
                        onClick = { viewModel.openHomeworkComposer() },
                        modifier = Modifier.weight(1f).testTag("teacher_new_homework_btn")
                    )
                    GlassButton(
                        text = "التقارير والتحليلات 📊",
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
                        Text("مسودات غير منشورة محفوظة محلياً (${localDrafts.size}):", color = WarmAmber, fontWeight = FontWeight.Bold, fontSize = tanweerTextSize(12f))
                        localDrafts.take(3).forEach { draft ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "مسودة • خطوة ${draft.stepIndex + 1}",
                                    color = TextPrimary,
                                    fontSize = tanweerTextSize(12f),
                                    modifier = Modifier.weight(1f)
                                )
                                Row {
                                    TextButton(onClick = { viewModel.openHomeworkComposer(draftId = draft.draftId) }) {
                                        Text("إكمال", color = CyanAccent)
                                    }
                                    TextButton(onClick = {
                                        scope.launch { viewModel.homeworkV2Repository.deleteComposerDraft(draft.draftId) }
                                    }) {
                                        Text("حذف", color = RubyRed)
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
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                val statuses = listOf(
                    null to "الكل",
                    "PUBLISHED" to "المنشورة",
                    "DRAFT" to "المسودات",
                    "CLOSED" to "المغلقة",
                    "ARCHIVED" to "المؤرشفة"
                )
                items(statuses) { (key, label) ->
                    FilterChip(
                        selected = selectedStatusFilter == key,
                        onClick = { selectedStatusFilter = key },
                        label = { Text(label) }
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
                    title = "لا توجد واجبات في هذا التبويب",
                    subtitle = "أنشئ واجباً تفاعلياً أو واجب دفتر جديد لطلبتك من زر (+ واجب جديد).",
                    icon = "📝",
                    actionButtonText = "+ إنشاء واجب جديد",
                    onActionClick = { viewModel.openHomeworkComposer() }
                )
            }
        } else {
            items(homeworks, key = { it.id }) { hw ->
                val kind = HomeworkV2Kind.fromApi(hw.kind)
                val statusColor = when (hw.status.uppercase()) {
                    "PUBLISHED" -> EmeraldGreen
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

                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text("📅 التسليم: ${hw.dueDate}", color = TextMuted, fontSize = tanweerTextSize(11f))
                            Text(
                                text = "سلّم ${hw.submittedCount}/${hw.totalStudents} • للمراجعة: ${hw.needsReviewCount}",
                                color = if (hw.needsReviewCount > 0) WarmAmber else CyanAccent,
                                fontWeight = FontWeight.Bold,
                                fontSize = tanweerTextSize(11f)
                            )
                        }

                        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            if (hw.status == "DRAFT") {
                                item {
                                    GlassButton(
                                        text = "نشر 🚀",
                                        size = GlassButtonSize.COMPACT,
                                        color = EmeraldGreen,
                                        textColor = TextOnAccent,
                                        onClick = {
                                            scope.launch {
                                                viewModel.homeworkV2Repository.publishHomeworkV2(hw.id)
                                                    .onSuccess {
                                                        Toast.makeText(context, "تم نشر الواجب وإشعار الطلبة", Toast.LENGTH_SHORT).show()
                                                        reloadTeacherHomeworks()
                                                    }
                                                    .onFailure { Toast.makeText(context, it.message, Toast.LENGTH_SHORT).show() }
                                            }
                                        }
                                    )
                                }
                                item {
                                    GlassOutlinedButton(
                                        text = "حذف",
                                        size = GlassButtonSize.COMPACT,
                                        borderColor = RubyRed,
                                        textColor = RubyRed,
                                        onClick = { deleteCandidate = hw }
                                    )
                                }
                            }
                            if (hw.status != "DRAFT") {
                                item {
                                    GlassButton(
                                        text = "التسليمات والمراجعة (${hw.submittedCount})",
                                        size = GlassButtonSize.COMPACT,
                                        color = CyanAccent,
                                        textColor = TextOnAccent,
                                        onClick = { activeReviewHomework = hw }
                                    )
                                }
                                item {
                                    GlassOutlinedButton(
                                        text = "التحليلات 📊",
                                        size = GlassButtonSize.COMPACT,
                                        onClick = { reportFocusHomeworkId = hw.id }
                                    )
                                }
                            }
                            item {
                                GlassOutlinedButton(
                                    text = "تعديل",
                                    size = GlassButtonSize.COMPACT,
                                    onClick = { viewModel.openHomeworkComposer(editHomeworkId = hw.id) }
                                )
                            }
                            if (hw.status == "PUBLISHED") {
                                item {
                                    GlassOutlinedButton(
                                        text = "تذكير 🔔",
                                        size = GlassButtonSize.COMPACT,
                                        borderColor = WarmAmber,
                                        textColor = WarmAmber,
                                        onClick = {
                                            scope.launch {
                                                viewModel.homeworkV2Repository.remindHomeworkV2(hw.id)
                                                    .onSuccess { res ->
                                                        Toast.makeText(context, res.message ?: "تم إرسال التذكير", Toast.LENGTH_SHORT).show()
                                                    }
                                                    .onFailure { Toast.makeText(context, it.message, Toast.LENGTH_SHORT).show() }
                                            }
                                        }
                                    )
                                }
                                item {
                                    GlassOutlinedButton(
                                        text = "إغلاق",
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
                                        text = "أرشفة",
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
            title = { Text("حذف مسودة الواجب", color = RubyRed, fontWeight = FontWeight.Bold) },
            text = { Text("هل تريد حذف مسودة \"${deleteCandidate!!.title}\" نهائياً؟", color = TextPrimary) },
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
                    Text("حذف", color = RubyRed)
                }
            },
            dismissButton = {
                TextButton(onClick = { deleteCandidate = null }) {
                    Text("إلغاء", color = TextSecondary)
                }
            }
        )
    }
}
