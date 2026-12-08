package com.magd.tanweer.ui.screens.homework

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.magd.tanweer.data.model.*
import com.magd.tanweer.data.remote.NetworkModule
import com.magd.tanweer.ui.TanweerViewModel
import com.magd.tanweer.ui.components.*
import com.magd.tanweer.ui.screens.HomeworkScanPage
import com.magd.tanweer.ui.screens.ScanPageDraftRecord
import com.magd.tanweer.ui.screens.scanPageListSaver
import com.magd.tanweer.ui.theme.*
import com.magd.tanweer.util.CameraCaptureFileStore
import com.magd.tanweer.util.ImageProcessingUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.*

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeworkComposerScreen(
    viewModel: TanweerViewModel,
    editHomeworkId: String? = null,
    draftId: String? = null,
    initialDueDate: String? = null,
    onDismiss: (savedOrPublished: Boolean) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val currentUser by viewModel.currentUser.collectAsStateWithLifecycle()
    val teacherId = currentUser?.id.orEmpty()
    val activeDraftId = rememberSaveable(draftId, editHomeworkId) {
        draftId ?: editHomeworkId?.let { "edit_$it" } ?: "draft_${UUID.randomUUID().toString().take(8)}"
    }

    var assignments by remember { mutableStateOf<List<TeacherAssignmentItem>>(emptyList()) }
    var isLoadingInitial by remember { mutableStateOf(true) }
    var loadError by remember { mutableStateOf<String?>(null) }

    var currentStep by rememberSaveable { mutableIntStateOf(0) } // 0..4
    var selectedAssignment by remember { mutableStateOf<TeacherAssignmentItem?>(null) }
    var title by rememberSaveable { mutableStateOf("") }
    var details by rememberSaveable { mutableStateOf("") }
    var dueDate by rememberSaveable {
        mutableStateOf(
            initialDueDate?.takeIf { it.isNotBlank() }
                ?: SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
        )
    }
    var selectedKind by rememberSaveable { mutableStateOf(HomeworkV2Kind.INTERACTIVE.apiValue) }
    var existingMediaUrls by remember { mutableStateOf<List<String>>(emptyList()) }
    var questions by remember { mutableStateOf<List<QuestionAuthorInput>>(emptyList()) }

    // Settings
    var durationMinutesStr by rememberSaveable { mutableStateOf("") }
    var maxAttemptsStr by rememberSaveable { mutableStateOf("1") }
    var allowRetry by rememberSaveable { mutableStateOf(false) }
    var allowLateSubmission by rememberSaveable { mutableStateOf(true) }
    var shuffleQuestions by rememberSaveable { mutableStateOf(true) }
    var shuffleOptions by rememberSaveable { mutableStateOf(true) }
    var resultVisibility by rememberSaveable { mutableStateOf("AFTER_REVIEW") }
    var showCorrectAnswersAfterClose by rememberSaveable { mutableStateOf(false) }
    var allowResubmission by rememberSaveable { mutableStateOf(true) }
    var allowMultipleFiles by rememberSaveable { mutableStateOf(true) }

    var previewQuestion by remember { mutableStateOf<QuestionAuthorInput?>(null) }
    var showDatePicker by remember { mutableStateOf(false) }
    var isSubmitting by remember { mutableStateOf(false) }
    var submitError by remember { mutableStateOf<String?>(null) }
    var editingStatus by remember { mutableStateOf<String?>(null) }

    val pagesSaver = remember(context) {
        scanPageListSaver<HomeworkScanPage>(
            toRecord = { p ->
                ScanPageDraftRecord(
                    id = p.id,
                    sourceUri = p.uri?.toString(),
                    processedFilePath = p.processedResult?.file?.absolutePath,
                    rotation = p.rotation,
                    autoEnhance = p.autoEnhance,
                    blackAndWhite = false,
                    isProcessing = p.isProcessing
                )
            },
            fromRecord = { rec, proc, preview, resume ->
                HomeworkScanPage(
                    id = rec.id,
                    uri = rec.sourceUri?.let(Uri::parse),
                    rawBitmap = null,
                    processedResult = proc,
                    displayBitmap = preview,
                    rotation = rec.rotation,
                    autoEnhance = rec.autoEnhance,
                    isProcessing = resume
                )
            }
        )
    }
    var scannedPages by rememberSaveable(stateSaver = pagesSaver) {
        mutableStateOf<List<HomeworkScanPage>>(emptyList())
    }
    var pendingCameraPath by rememberSaveable { mutableStateOf<String?>(null) }

    LaunchedEffect(editHomeworkId, draftId) {
        isLoadingInitial = true
        loadError = null
        val hwListRes = viewModel.homeworkV2Repository.getTeacherHomeworks()
        val fetchedAssignments = hwListRes.getOrNull()?.assignments.orEmpty()
        assignments = fetchedAssignments

        if (editHomeworkId != null) {
            val detailRes = viewModel.homeworkV2Repository.getTeacherHomeworkDetail(editHomeworkId)
            detailRes.onSuccess { d ->
                val hw = d.homework
                if (hw != null) {
                    editingStatus = hw.status
                    selectedAssignment = fetchedAssignments.firstOrNull {
                        it.groupId == hw.groupId && it.subjectId == hw.subjectId
                    } ?: TeacherAssignmentItem(
                        groupId = hw.groupId,
                        groupName = hw.groupName.ifBlank { hw.groupId },
                        subjectId = hw.subjectId,
                        subjectName = hw.subjectName.ifBlank { hw.subjectId },
                        subjectIcon = hw.subjectIcon
                    )
                    title = hw.title
                    details = hw.details.orEmpty()
                    dueDate = hw.dueDate
                    selectedKind = hw.kind
                    durationMinutesStr = hw.durationMinutes?.toString().orEmpty()
                    maxAttemptsStr = hw.maxAttempts.toString()
                    existingMediaUrls = d.mediaUrls
                    questions = d.questions
                }
            }.onFailure { loadError = it.message ?: "تعذر تحميل بيانات الواجب" }
        } else {
            val savedDraft = if (!draftId.isNullOrBlank()) {
                viewModel.homeworkV2Repository.loadComposerDraftPayload(draftId)
            } else null

            if (savedDraft != null) {
                currentStep = savedDraft.first.coerceIn(0, 4)
                val req = savedDraft.second
                selectedAssignment = fetchedAssignments.firstOrNull {
                    it.groupId == req.groupId && it.subjectId == req.subjectId
                } ?: fetchedAssignments.firstOrNull()
                title = req.title
                details = req.details.orEmpty()
                dueDate = req.dueDate
                selectedKind = req.kind
                durationMinutesStr = req.durationMinutes?.toString().orEmpty()
                maxAttemptsStr = req.maxAttempts.toString()
                allowRetry = req.allowRetry
                allowLateSubmission = req.allowLateSubmission
                shuffleQuestions = req.shuffleQuestions
                shuffleOptions = req.shuffleOptions
                resultVisibility = req.resultVisibility
                showCorrectAnswersAfterClose = req.showCorrectAnswersAfterClose
                allowResubmission = req.allowResubmission
                allowMultipleFiles = req.allowMultipleFiles
                existingMediaUrls = req.mediaUrls
                questions = req.questions
            } else {
                selectedAssignment = fetchedAssignments.firstOrNull()
            }
        }
        isLoadingInitial = false
    }

    fun buildPayload(status: String): HomeworkCreateV2Request {
        val assign = selectedAssignment ?: TeacherAssignmentItem(
            groupId = currentUser?.defaultGroupId.orEmpty(),
            groupName = "",
            subjectId = "math",
            subjectName = ""
        )
        return HomeworkCreateV2Request(
            groupId = assign.groupId,
            subjectId = assign.subjectId,
            title = title.trim(),
            details = details.trim().ifEmpty { null },
            studyDate = dueDate,
            dueDate = dueDate,
            kind = selectedKind,
            status = status,
            durationMinutes = durationMinutesStr.toIntOrNull()?.takeIf { it > 0 },
            maxAttempts = maxAttemptsStr.toIntOrNull()?.coerceIn(1, 20) ?: 1,
            allowRetry = allowRetry,
            allowLateSubmission = allowLateSubmission,
            shuffleQuestions = shuffleQuestions,
            shuffleOptions = shuffleOptions,
            resultVisibility = resultVisibility,
            showCorrectAnswersAfterClose = showCorrectAnswersAfterClose,
            allowResubmission = allowResubmission,
            allowMultipleFiles = allowMultipleFiles,
            mediaUrls = existingMediaUrls,
            questions = questions
        )
    }

    fun saveLocalDraft(step: Int) {
        if (teacherId.isBlank() || editHomeworkId != null) return
        scope.launch {
            viewModel.homeworkV2Repository.saveComposerDraft(
                draftId = activeDraftId,
                teacherId = teacherId,
                stepIndex = step,
                payload = buildPayload("DRAFT")
            )
        }
    }

    fun processImageUri(uri: Uri) {
        val id = UUID.randomUUID().toString()
        scannedPages = scannedPages + HomeworkScanPage(id = id, uri = uri, isProcessing = true)
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                ImageProcessingUtils.loadAndProcessImage(
                    context = context,
                    uri = uri,
                    rawBitmap = null,
                    autoEnhance = true,
                    blackAndWhite = false,
                    rotationDegrees = 0f
                )
            }
            val bitmap = result?.let {
                withContext(Dispatchers.IO) { ImageProcessingUtils.decodeProcessedPreview(it.file.absolutePath) }
            }
            scannedPages = scannedPages.map {
                if (it.id == id) it.copy(processedResult = result, displayBitmap = bitmap, isProcessing = false) else it
            }
        }
    }

    val photoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia(maxItems = 6)
    ) { uris -> uris.forEach(::processImageUri) }

    val cameraLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.TakePicture()
    ) { ok ->
        val path = pendingCameraPath
        pendingCameraPath = null
        if (ok && !path.isNullOrBlank()) {
            val file = File(path)
            if (file.exists()) processImageUri(Uri.fromFile(file))
        }
    }

    val cameraPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            val target = CameraCaptureFileStore.create(context)
            pendingCameraPath = target.file.absolutePath
            cameraLauncher.launch(target.contentUri)
        } else {
            Toast.makeText(context, "يلزم إذن الكاميرا لإرفاق صور", Toast.LENGTH_SHORT).show()
        }
    }

    fun submitToServer(targetStatus: String) {
        val assign = selectedAssignment
        if (assign == null || assign.groupId.isBlank() || assign.subjectId.isBlank()) {
            submitError = "يجب اختيار الشعبة والمادة المسندة لك."
            return
        }
        if (title.isBlank()) {
            submitError = "يرجى إدخال عنوان الواجب."
            return
        }
        val kindEnum = HomeworkV2Kind.fromApi(selectedKind)
        if ((kindEnum == HomeworkV2Kind.INTERACTIVE || kindEnum == HomeworkV2Kind.HYBRID) && questions.isEmpty()) {
            submitError = "يتطلب هذا النوع إضافة سؤال تفاعلي واحد على الأقل."
            return
        }
        if (scannedPages.any { it.isProcessing }) {
            submitError = "انتظر حتى تكتمل معالجة الصور المرفقة."
            return
        }

        isSubmitting = true
        submitError = null
        scope.launch {
            val uploadedNewUrls = mutableListOf<String>()
            for (page in scannedPages) {
                val f = page.processedResult?.file ?: continue
                val up = viewModel.homeworkV2Repository.uploadHomeworkImageFile(f)
                if (up.isFailure) {
                    isSubmitting = false
                    submitError = up.exceptionOrNull()?.message ?: "تعذر رفع صورة مرجعية"
                    return@launch
                }
                uploadedNewUrls.add(up.getOrThrow())
            }
            val finalMediaUrls = (existingMediaUrls + uploadedNewUrls).distinct()

            if (editHomeworkId != null) {
                val updateRes = viewModel.homeworkV2Repository.updateHomeworkV2(
                    homeworkId = editHomeworkId,
                    req = HomeworkUpdateV2Request(
                        title = title.trim(),
                        details = details.trim().ifEmpty { null },
                        dueDate = dueDate,
                        kind = selectedKind,
                        durationMinutes = durationMinutesStr.toIntOrNull()?.takeIf { it > 0 },
                        maxAttempts = maxAttemptsStr.toIntOrNull()?.coerceIn(1, 20) ?: 1,
                        allowRetry = allowRetry,
                        allowLateSubmission = allowLateSubmission,
                        shuffleQuestions = shuffleQuestions,
                        shuffleOptions = shuffleOptions,
                        resultVisibility = resultVisibility,
                        showCorrectAnswersAfterClose = showCorrectAnswersAfterClose,
                        allowResubmission = allowResubmission,
                        allowMultipleFiles = allowMultipleFiles,
                        mediaUrls = finalMediaUrls,
                        questions = questions
                    )
                )
                if (updateRes.isFailure) {
                    isSubmitting = false
                    submitError = updateRes.exceptionOrNull()?.message ?: "تعذر حفظ التعديلات"
                    return@launch
                }
                if (targetStatus == "PUBLISHED" && editingStatus == "DRAFT") {
                    viewModel.homeworkV2Repository.publishHomeworkV2(editHomeworkId)
                }
                isSubmitting = false
                Toast.makeText(
                    context,
                    if (updateRes.getOrNull()?.versioned == true) "تم تحديث الواجب بنسخة جديدة مع حفظ محاولات الطلاب"
                    else "تم حفظ الواجب بنجاح ✅",
                    Toast.LENGTH_LONG
                ).show()
                onDismiss(true)
            } else {
                val payload = buildPayload(targetStatus).copy(mediaUrls = finalMediaUrls)
                val createRes = viewModel.homeworkV2Repository.createHomeworkV2(payload)
                isSubmitting = false
                createRes.onSuccess {
                    viewModel.homeworkV2Repository.deleteComposerDraft(activeDraftId)
                    scannedPages.forEach { p -> ImageProcessingUtils.deleteDraftSource(context, p.uri) }
                    Toast.makeText(
                        context,
                        if (targetStatus == "PUBLISHED") "تم نشر الواجب بنجاح ✨" else "تم حفظ المسودة على الخادم",
                        Toast.LENGTH_SHORT
                    ).show()
                    onDismiss(true)
                }.onFailure { err ->
                    submitError = err.message ?: "تعذر حفظ الواجب"
                }
            }
        }
    }

    BackHandler {
        if (currentStep > 0) {
            currentStep -= 1
        } else {
            saveLocalDraft(currentStep)
            onDismiss(false)
        }
    }

    val steps = listOf("المادة والبيانات", "النوع والمرفقات", "الأسئلة", "الإعدادات", "المراجعة")

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MidnightBackground)
            .testTag("homework_composer_screen")
    ) {
        // Header
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(MidnightSurface)
                .padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(
                    onClick = {
                        saveLocalDraft(currentStep)
                        onDismiss(false)
                    },
                    modifier = Modifier.minimumInteractiveComponentSize()
                ) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "إغلاق المحرر", tint = CyanAccent)
                }
                Column {
                    Text(
                        text = if (editHomeworkId != null) "تعديل الواجب المعتمد" else "إنشاء واجب جديد (نظام 2.0)",
                        color = TextPrimary,
                        fontWeight = FontWeight.Bold,
                        fontSize = tanweerTextSize(15f)
                    )
                    Text(
                        text = "الخطوة ${currentStep + 1} من ${steps.size}: ${steps[currentStep]}",
                        color = CyanAccent,
                        fontSize = tanweerTextSize(11f)
                    )
                }
            }

            if (editHomeworkId == null) {
                TextButton(onClick = {
                    saveLocalDraft(currentStep)
                    Toast.makeText(context, "تم حفظ المسودة محلياً 💾", Toast.LENGTH_SHORT).show()
                }) {
                    Text("حفظ مسودة", color = WarmAmber)
                }
            }
        }

        // Step Progress Strip
        LinearProgressIndicator(
            progress = { (currentStep + 1) / steps.size.toFloat() },
            color = CyanAccent,
            trackColor = GlassSurface,
            modifier = Modifier.fillMaxWidth().height(3.dp)
        )

        if (isLoadingInitial) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = CyanAccent)
            }
            return
        }

        if (loadError != null && assignments.isEmpty()) {
            Column(modifier = Modifier.fillMaxSize().padding(20.dp), verticalArrangement = Arrangement.Center) {
                EmptyStateGlass(
                    title = "لا توجد شعب ومواد مسندة",
                    subtitle = loadError ?: "تأكد من إسناد مادة وشعبة لحساب الأستاذ قبل إنشاء واجب.",
                    icon = "🔒",
                    actionButtonText = "إغلاق",
                    onActionClick = { onDismiss(false) }
                )
            }
            return
        }

        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (submitError != null) {
                GlassCard(
                    modifier = Modifier.fillMaxWidth(),
                    backgroundColor = RubyRed.copy(alpha = 0.14f),
                    borderColor = RubyRed
                ) {
                    Text(submitError!!, color = RubyRed, fontSize = tanweerTextSize(12f))
                }
            }

            when (currentStep) {
                // Step 0: Assigned Group + Subject + Title + Due Date
                0 -> {
                    Text("الشعبة والمادة المسندة لك:", color = CyanAccent, fontWeight = FontWeight.Bold, fontSize = tanweerTextSize(13f))
                    if (assignments.isEmpty()) {
                        GlassCard(modifier = Modifier.fillMaxWidth(), backgroundColor = WarmAmber.copy(alpha = 0.12f), borderColor = WarmAmber) {
                            Text("لم يتم ربط هذا الحساب بشعبة/مادة في جدول التكليفات بعد. تواصل مع الإدارة.", color = WarmAmber, fontSize = tanweerTextSize(12f))
                        }
                    } else {
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            itemsIndexed(assignments) { _, assign ->
                                val isSelected = selectedAssignment?.groupId == assign.groupId &&
                                    selectedAssignment?.subjectId == assign.subjectId
                                FilterChip(
                                    selected = isSelected,
                                    enabled = editHomeworkId == null,
                                    onClick = { selectedAssignment = assign },
                                    label = {
                                        Text("${assign.subjectIcon ?: "📘"} ${assign.subjectName} — ${assign.groupName}")
                                    }
                                )
                            }
                        }
                    }

                    OutlinedTextField(
                        value = title,
                        onValueChange = { title = it },
                        label = { Text("عنوان الواجب *") },
                        placeholder = { Text("مثال: حل تمارين الوحدة الثالثة") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("composer_title_input")
                    )

                    OutlinedTextField(
                        value = details,
                        onValueChange = { details = it },
                        label = { Text("التعليمات والوصف (اختياري)") },
                        minLines = 3,
                        maxLines = 5,
                        modifier = Modifier.fillMaxWidth()
                    )

                    GlassCard(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { showDatePicker = true },
                        backgroundColor = MidnightSurface,
                        borderColor = GlassBorderSubtle
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column {
                                Text("تاريخ آخر موعد للتسليم", color = TextSecondary, fontSize = tanweerTextSize(11f))
                                Text(dueDate, color = TextPrimary, fontWeight = FontWeight.Bold, fontSize = tanweerTextSize(14f))
                            }
                            Icon(Icons.Default.DateRange, contentDescription = "اختيار التاريخ", tint = CyanAccent)
                        }
                    }
                }

                // Step 1: Homework Kind + Teacher Reference Media
                1 -> {
                    Text("اختر نوع الواجب:", color = CyanAccent, fontWeight = FontWeight.Bold, fontSize = tanweerTextSize(13f))
                    HomeworkV2Kind.entries.forEach { kind ->
                        val selected = selectedKind == kind.apiValue
                        GlassCard(
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("composer_kind_${kind.apiValue}")
                                .clickable { selectedKind = kind.apiValue },
                            backgroundColor = if (selected) CyanAccent.copy(alpha = 0.14f) else MidnightSurface,
                            borderColor = if (selected) CyanAccent else GlassBorderSubtle
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Text(kind.icon, fontSize = tanweerTextSize(22f))
                                    Column {
                                        Text(kind.labelAr, color = TextPrimary, fontWeight = FontWeight.Bold, fontSize = tanweerTextSize(14f))
                                        Text(kind.subtitleAr, color = TextSecondary, fontSize = tanweerTextSize(11f))
                                    }
                                }
                                RadioButton(selected = selected, onClick = { selectedKind = kind.apiValue })
                            }
                        }
                    }

                    Text("صور ومرفقات المعلم المرجعية (اختياري):", color = CyanAccent, fontWeight = FontWeight.Bold, fontSize = tanweerTextSize(13f))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        GlassOutlinedButton(
                            text = "من المعرض 🖼️",
                            onClick = {
                                photoPickerLauncher.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                            },
                            modifier = Modifier.weight(1f)
                        )
                        GlassOutlinedButton(
                            text = "كاميرا 📷",
                            onClick = {
                                val hasPerm = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                                    PackageManager.PERMISSION_GRANTED
                                if (hasPerm) {
                                    val target = CameraCaptureFileStore.create(context)
                                    pendingCameraPath = target.file.absolutePath
                                    cameraLauncher.launch(target.contentUri)
                                } else {
                                    cameraPermLauncher.launch(Manifest.permission.CAMERA)
                                }
                            },
                            modifier = Modifier.weight(1f)
                        )
                    }

                    if (existingMediaUrls.isNotEmpty() || scannedPages.isNotEmpty()) {
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            itemsIndexed(existingMediaUrls) { idx, url ->
                                Box(modifier = Modifier.size(84.dp).clip(RoundedCornerShape(10.dp))) {
                                    AsyncImage(
                                        model = NetworkModule.resolveApiUrl(url),
                                        contentDescription = "صورة مرفقة",
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier.fillMaxSize()
                                    )
                                    IconButton(
                                        onClick = { existingMediaUrls = existingMediaUrls.filterIndexed { i, _ -> i != idx } },
                                        modifier = Modifier.align(Alignment.TopEnd).size(26.dp)
                                    ) {
                                        Icon(Icons.Default.Close, contentDescription = "حذف الصورة", tint = RubyRed)
                                    }
                                }
                            }
                            itemsIndexed(scannedPages) { _, p ->
                                Box(
                                    modifier = Modifier
                                        .size(84.dp)
                                        .clip(RoundedCornerShape(10.dp))
                                        .border(1.dp, CyanAccent, RoundedCornerShape(10.dp))
                                ) {
                                    if (p.displayBitmap != null) {
                                        Image(
                                            bitmap = p.displayBitmap.asImageBitmap(),
                                            contentDescription = "معاينة صورة جديدة",
                                            contentScale = ContentScale.Crop,
                                            modifier = Modifier.fillMaxSize()
                                        )
                                    } else {
                                        CircularProgressIndicator(modifier = Modifier.align(Alignment.Center).size(22.dp))
                                    }
                                    IconButton(
                                        onClick = { scannedPages = scannedPages.filterNot { it.id == p.id } },
                                        modifier = Modifier.align(Alignment.TopEnd).size(26.dp)
                                    ) {
                                        Icon(Icons.Default.Close, contentDescription = "إزالة", tint = RubyRed)
                                    }
                                }
                            }
                        }
                    }
                }

                // Step 2: Interactive Questions Builder
                2 -> {
                    val kind = HomeworkV2Kind.fromApi(selectedKind)
                    if (kind == HomeworkV2Kind.NOTEBOOK) {
                        GlassCard(modifier = Modifier.fillMaxWidth(), backgroundColor = GlassSurface) {
                            Text(
                                text = "هذا الواجب من نوع (حل في الدفتر) ولا يتطلب أسئلة تفاعلية؛ يمكنك المتابعة لخطوة الإعدادات.",
                                color = TextSecondary,
                                fontSize = tanweerTextSize(13f)
                            )
                        }
                    } else {
                        HomeworkQuestionsStepEditor(
                            subjectId = selectedAssignment?.subjectId ?: "",
                            questions = questions,
                            onQuestionsChanged = { questions = it },
                            onPreviewQuestion = { previewQuestion = it }
                        )
                    }
                }

                // Step 3: Timing, Attempts, Shuffle, Visibility, Notebook settings
                3 -> {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        OutlinedTextField(
                            value = durationMinutesStr,
                            onValueChange = { durationMinutesStr = it.filter(Char::isDigit) },
                            label = { Text("المدة (دقيقة / فارغ=مفتوح)") },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedTextField(
                            value = maxAttemptsStr,
                            onValueChange = { maxAttemptsStr = it.filter(Char::isDigit) },
                            label = { Text("أقصى عدد محاولات") },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                    }

                    Text("سياسة إظهار الدرجة للطالب:", color = CyanAccent, fontWeight = FontWeight.Bold, fontSize = tanweerTextSize(12f))
                    val visibilityOptions = listOf(
                        "AFTER_REVIEW" to "بعد مراجعة واعتماد المعلم",
                        "IMMEDIATE_FOR_OBJECTIVE" to "فوراً للأسئلة الآلية فقط",
                        "AFTER_CLOSE" to "بعد إغلاق الواجب"
                    )
                    visibilityOptions.forEach { (key, label) ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { resultVisibility = key }
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(selected = resultVisibility == key, onClick = { resultVisibility = key })
                            Text(label, color = TextPrimary, fontSize = tanweerTextSize(13f))
                        }
                    }

                    SettingToggleRow("السماح بالتسليم المتأخر", allowLateSubmission) { allowLateSubmission = it }
                    SettingToggleRow("السماح بإعادة المحاولة", allowRetry) { allowRetry = it }
                    SettingToggleRow("ترتيب الأسئلة عشوائياً لكل طالب", shuffleQuestions) { shuffleQuestions = it }
                    SettingToggleRow("ترتيب الخيارات عشوائياً لكل طالب", shuffleOptions) { shuffleOptions = it }
                    SettingToggleRow("إظهار الإجابات النموذجية بعد الإغلاق", showCorrectAnswersAfterClose) { showCorrectAnswersAfterClose = it }
                    SettingToggleRow("السماح بإعادة تسليم الدفتر عند الإرجاع", allowResubmission) { allowResubmission = it }
                    SettingToggleRow("السماح برفع أكثر من صفحة للدفتر", allowMultipleFiles) { allowMultipleFiles = it }
                }

                // Step 4: Final Review & Save/Publish
                4 -> {
                    val totalPoints = questions.sumOf { it.points }.let {
                        if (it > 0.0) it else 10.0
                    }
                    GlassCard(modifier = Modifier.fillMaxWidth(), backgroundColor = MidnightSurface, borderColor = CyanAccent) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("ملخص مراجعة الواجب", color = CyanAccent, fontWeight = FontWeight.Bold, fontSize = tanweerTextSize(15f))
                            Text("العنوان: ${title.ifBlank { "—" }}", color = TextPrimary, fontWeight = FontWeight.Bold)
                            Text("المادة والشعبة: ${selectedAssignment?.subjectName ?: "—"} — ${selectedAssignment?.groupName ?: "—"}", color = TextSecondary, fontSize = tanweerTextSize(12f))
                            Text("النوع: ${HomeworkV2Kind.fromApi(selectedKind).labelAr}", color = TextSecondary, fontSize = tanweerTextSize(12f))
                            Text("تاريخ التسليم: $dueDate • المحاولات: ${maxAttemptsStr.ifBlank { "1" }}", color = TextSecondary, fontSize = tanweerTextSize(12f))
                            Text("عدد الأسئلة: ${questions.size} • الدرجة الكلية: $totalPoints • الصور: ${existingMediaUrls.size + scannedPages.size}", color = EmeraldGreen, fontSize = tanweerTextSize(12f), fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }

        // Bottom Navigation Bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(MidnightSurface)
                .padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (currentStep > 0) {
                GlassOutlinedButton(
                    text = "السابق",
                    enabled = !isSubmitting,
                    onClick = { currentStep -= 1 },
                    modifier = Modifier.weight(1f)
                )
            }
            if (currentStep < 4) {
                GlassButton(
                    text = "التالي",
                    color = CyanAccent,
                    textColor = TextOnAccent,
                    onClick = {
                        saveLocalDraft(currentStep + 1)
                        currentStep += 1
                    },
                    modifier = Modifier.weight(1.5f).testTag("composer_next_btn")
                )
            } else {
                GlassOutlinedButton(
                    text = if (isSubmitting) "..." else "حفظ كمسودة",
                    enabled = !isSubmitting,
                    onClick = { submitToServer("DRAFT") },
                    modifier = Modifier.weight(1f).testTag("composer_save_draft_btn")
                )
                GlassButton(
                    text = if (isSubmitting) "جاري النشر..." else "نشر للطلبة 🚀",
                    color = EmeraldGreen,
                    textColor = TextOnAccent,
                    enabled = !isSubmitting,
                    onClick = { submitToServer("PUBLISHED") },
                    modifier = Modifier.weight(1.4f).testTag("composer_publish_btn")
                )
            }
        }
    }

    if (previewQuestion != null) {
        HomeworkQuestionPreviewDialog(
            question = previewQuestion!!,
            onDismiss = { previewQuestion = null }
        )
    }

    if (showDatePicker) {
        val datePickerState = rememberDatePickerState(initialSelectedDateMillis = System.currentTimeMillis())
        DatePickerDialog(
            onDismissRequest = { showDatePicker = false },
            confirmButton = {
                TextButton(onClick = {
                    datePickerState.selectedDateMillis?.let { millis ->
                        dueDate = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply {
                            timeZone = TimeZone.getTimeZone("UTC")
                        }.format(Date(millis))
                    }
                    showDatePicker = false
                }) {
                    Text("تأكيد", color = CyanAccent)
                }
            },
            dismissButton = {
                TextButton(onClick = { showDatePicker = false }) {
                    Text("إلغاء", color = TextSecondary)
                }
            }
        ) {
            DatePicker(state = datePickerState)
        }
    }
}

@Composable
private fun SettingToggleRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) }
            .padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, color = TextPrimary, fontSize = tanweerTextSize(13f), modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
