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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.magd.tanweer.R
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
    var editingVersionNumber by remember { mutableStateOf<Int?>(null) }
    var stagedDraftVersion by remember { mutableStateOf<StagedDraftVersionDetail?>(null) }
    var versionsHistory by remember { mutableStateOf<List<HomeworkVersionSummary>>(emptyList()) }
    var showPreviewDialog by remember { mutableStateOf(false) }
    var draftPreviewResponse by remember { mutableStateOf<DraftVersionPreviewResponse?>(null) }
    var isLoadingPreview by remember { mutableStateOf(false) }
    var pendingConfirmPublishFromPreview by remember { mutableStateOf(false) }
    var showPublishNewVersionDialog by remember { mutableStateOf(false) }
    var publishReasonInput by rememberSaveable { mutableStateOf("") }
    var showVersionHistoryDialog by remember { mutableStateOf(false) }
    var scheduledPublishAtMillis by rememberSaveable { mutableStateOf<Long?>(null) }
    var showScheduleDialog by remember { mutableStateOf(false) }
    var submitAfterScheduleChosen by remember { mutableStateOf(false) }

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
                    editingVersionNumber = hw.versionNumber
                    scheduledPublishAtMillis = hw.scheduledPublishAt
                    stagedDraftVersion = d.draftVersion
                    versionsHistory = d.versions
                    selectedAssignment = fetchedAssignments.firstOrNull {
                        it.groupId == hw.groupId && it.subjectId == hw.subjectId
                    } ?: TeacherAssignmentItem(
                        groupId = hw.groupId,
                        groupName = hw.groupName.ifBlank { hw.groupId },
                        subjectId = hw.subjectId,
                        subjectName = hw.subjectName.ifBlank { hw.subjectId },
                        subjectIcon = hw.subjectIcon
                    )
                    val draft = d.draftVersion
                    if (draft != null) {
                        title = draft.title
                        details = draft.details.orEmpty()
                        dueDate = draft.dueDate
                        selectedKind = draft.kind
                        durationMinutesStr = draft.durationMinutes?.toString().orEmpty()
                        maxAttemptsStr = draft.maxAttempts.toString()
                        allowRetry = draft.allowRetry
                        allowLateSubmission = draft.allowLateSubmission
                        shuffleQuestions = draft.shuffleQuestions
                        shuffleOptions = draft.shuffleOptions
                        resultVisibility = draft.resultVisibility
                        showCorrectAnswersAfterClose = draft.showCorrectAnswersAfterClose
                        allowResubmission = draft.allowResubmission
                        allowMultipleFiles = draft.allowMultipleFiles
                        existingMediaUrls = draft.mediaUrls.ifEmpty { d.mediaUrls }
                        questions = d.parsedDraftQuestions.ifEmpty { d.parsedQuestions }
                        publishReasonInput = draft.publishReason.orEmpty()
                    } else {
                        title = hw.title
                        details = hw.details.orEmpty()
                        dueDate = hw.dueDate
                        selectedKind = hw.kind
                        durationMinutesStr = hw.durationMinutes?.toString().orEmpty()
                        maxAttemptsStr = hw.maxAttempts.toString()
                        allowRetry = hw.allowRetry
                        allowLateSubmission = hw.allowLateSubmission
                        shuffleQuestions = hw.shuffleQuestions
                        shuffleOptions = hw.shuffleOptions
                        resultVisibility = hw.resultVisibility
                        showCorrectAnswersAfterClose = hw.showCorrectAnswersAfterClose
                        allowResubmission = hw.allowResubmission
                        allowMultipleFiles = hw.allowMultipleFiles
                        existingMediaUrls = d.mediaUrls
                        questions = d.parsedQuestions
                    }
                }
            }.onFailure { loadError = it.message ?: context.getString(R.string.hw_composer_load_err) }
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
                scheduledPublishAtMillis = req.scheduledPublishAt
                existingMediaUrls = req.mediaUrls
                questions = req.questions
            } else {
                selectedAssignment = fetchedAssignments.firstOrNull()
            }
        }
        isLoadingInitial = false
    }

    fun buildPayload(status: String, scheduledOverride: Long? = null): HomeworkCreateV2Request {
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
            scheduledPublishAt = if (status == "SCHEDULED") (scheduledOverride ?: scheduledPublishAtMillis) else null,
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
            Toast.makeText(context, context.getString(R.string.hw_composer_cam_perm_toast), Toast.LENGTH_SHORT).show()
        }
    }

    fun submitToServer(
        targetStatus: String,
        previewToken: String? = null,
        scheduledOverride: Long? = null
    ) {
        val assign = selectedAssignment
        if (assign == null || assign.groupId.isBlank() || assign.subjectId.isBlank()) {
            submitError = context.getString(R.string.hw_composer_err_no_assign)
            return
        }
        if (title.isBlank()) {
            submitError = context.getString(R.string.hw_composer_err_no_title)
            return
        }
        val kindEnum = HomeworkV2Kind.fromApi(selectedKind)
        if ((kindEnum == HomeworkV2Kind.INTERACTIVE || kindEnum == HomeworkV2Kind.HYBRID) && questions.isEmpty()) {
            submitError = context.getString(R.string.hw_composer_err_no_questions)
            return
        }
        if (scannedPages.any { it.isProcessing }) {
            submitError = context.getString(R.string.hw_composer_err_images_processing)
            return
        }
        val targetScheduledMillis = if (targetStatus == "SCHEDULED") {
            scheduledOverride ?: scheduledPublishAtMillis
        } else null
        if (targetStatus == "SCHEDULED") {
            if (targetScheduledMillis == null) {
                submitAfterScheduleChosen = true
                showScheduleDialog = true
                return
            }
            if (targetScheduledMillis <= System.currentTimeMillis() + 60_000L) {
                submitError = context.getString(R.string.hw_composer_err_schedule_future)
                return
            }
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
                    submitError = up.exceptionOrNull()?.message ?: context.getString(R.string.hw_composer_err_upload_img)
                    return@launch
                }
                uploadedNewUrls.add(up.getOrThrow())
            }
            val finalMediaUrls = (existingMediaUrls + uploadedNewUrls).distinct()

            if (editHomeworkId != null) {
                val isPublishedOrClosed = editingStatus == "PUBLISHED" || editingStatus == "CLOSED"
                val updateReq = HomeworkUpdateV2Request(
                    title = title.trim(),
                    details = details.trim().ifEmpty { null },
                    dueDate = dueDate,
                    scheduledPublishAt = if (!isPublishedOrClosed && targetStatus == "SCHEDULED") targetScheduledMillis else null,
                    status = when {
                        isPublishedOrClosed -> null
                        targetStatus == "SCHEDULED" -> "SCHEDULED"
                        editingStatus == "SCHEDULED" && targetStatus == "DRAFT" -> "DRAFT"
                        else -> null
                    },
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
                    questions = questions,
                    publishReason = publishReasonInput.trim().ifEmpty { null }
                )

                if (isPublishedOrClosed) {
                    val stageRes = viewModel.homeworkV2Repository.stageDraftVersion(editHomeworkId, updateReq)
                    if (stageRes.isFailure) {
                        isSubmitting = false
                        submitError = stageRes.exceptionOrNull()?.message ?: context.getString(R.string.hw_composer_err_stage_draft)
                        return@launch
                    }
                    if (targetStatus == "PUBLISHED") {
                        val effectiveToken = previewToken ?: draftPreviewResponse?.previewToken
                        val pubRes = viewModel.homeworkV2Repository.publishDraftVersion(
                            homeworkId = editHomeworkId,
                            publishReason = publishReasonInput.trim().ifEmpty { null },
                            previewToken = effectiveToken
                        )
                        if (pubRes.isSuccess) {
                            val mut = pubRes.getOrThrow()
                            isSubmitting = false
                            Toast.makeText(
                                context,
                                mut.message ?: context.getString(
                                    R.string.hw_composer_published_new_ver_toast,
                                    mut.versionNumber?.toString() ?: ""
                                ),
                                Toast.LENGTH_LONG
                            ).show()
                            onDismiss(true)
                        } else {
                            val err = pubRes.exceptionOrNull()
                            val apiErr = err as? HomeworkV2ApiException
                            if (apiErr?.errorCode == "PREVIEW_REQUIRED_BEFORE_PUBLISH") {
                                isLoadingPreview = true
                                val prevRes = viewModel.homeworkV2Repository.previewDraftVersion(editHomeworkId)
                                isLoadingPreview = false
                                isSubmitting = false
                                prevRes.onSuccess { prev ->
                                    draftPreviewResponse = prev
                                    pendingConfirmPublishFromPreview = true
                                    showPreviewDialog = true
                                }.onFailure {
                                    submitError = err.message ?: context.getString(R.string.hw_composer_err_publish_new_ver)
                                }
                            } else {
                                isSubmitting = false
                                submitError = err?.message ?: context.getString(R.string.hw_composer_err_publish_new_ver)
                            }
                        }
                    } else {
                        val refreshed = viewModel.homeworkV2Repository.getTeacherHomeworkDetail(editHomeworkId).getOrNull()
                        if (refreshed != null) {
                            stagedDraftVersion = refreshed.draftVersion
                            versionsHistory = refreshed.versions
                        }
                        isSubmitting = false
                        Toast.makeText(
                            context,
                            stageRes.getOrNull()?.message ?: context.getString(R.string.hw_composer_staged_draft_toast),
                            Toast.LENGTH_LONG
                        ).show()
                    }
                } else {
                    val updateRes = viewModel.homeworkV2Repository.updateHomeworkV2(
                        homeworkId = editHomeworkId,
                        req = updateReq
                    )
                    if (updateRes.isFailure) {
                        isSubmitting = false
                        submitError = updateRes.exceptionOrNull()?.message ?: context.getString(R.string.hw_composer_err_save_changes)
                        return@launch
                    }
                    if (targetStatus == "PUBLISHED" && (editingStatus == "DRAFT" || editingStatus == "SCHEDULED")) {
                        val pubRes = viewModel.homeworkV2Repository.publishHomeworkV2(
                            homeworkId = editHomeworkId,
                            publishReason = publishReasonInput.trim().ifEmpty { null }
                        )
                        if (pubRes.isFailure) {
                            isSubmitting = false
                            submitError = pubRes.exceptionOrNull()?.message ?: context.getString(R.string.hw_composer_err_publish_after_save)
                            return@launch
                        }
                    }
                    isSubmitting = false
                    Toast.makeText(
                        context,
                        when {
                            targetStatus == "SCHEDULED" -> context.getString(R.string.hw_composer_scheduled_toast)
                            updateRes.getOrNull()?.versioned == true -> context.getString(R.string.hw_composer_updated_versioned_toast)
                            else -> context.getString(R.string.hw_composer_saved_toast)
                        },
                        Toast.LENGTH_LONG
                    ).show()
                    onDismiss(true)
                }
            } else {
                val payload = buildPayload(targetStatus, scheduledOverride).copy(mediaUrls = finalMediaUrls)
                val createRes = viewModel.homeworkV2Repository.createHomeworkV2(payload)
                isSubmitting = false
                createRes.onSuccess {
                    viewModel.homeworkV2Repository.deleteComposerDraft(activeDraftId)
                    scannedPages.forEach { p -> ImageProcessingUtils.deleteDraftSource(context, p.uri) }
                    Toast.makeText(
                        context,
                        when (targetStatus) {
                            "PUBLISHED" -> context.getString(R.string.hw_composer_published_toast)
                            "SCHEDULED" -> context.getString(R.string.hw_composer_scheduled_toast)
                            else -> context.getString(R.string.hw_composer_draft_server_toast)
                        },
                        Toast.LENGTH_SHORT
                    ).show()
                    onDismiss(true)
                }.onFailure { err ->
                    submitError = err.message ?: context.getString(R.string.hw_composer_err_save)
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

    val steps = listOf(
        stringResource(R.string.hw_composer_step_1),
        stringResource(R.string.hw_composer_step_2),
        stringResource(R.string.hw_composer_step_3),
        stringResource(R.string.hw_composer_step_4),
        stringResource(R.string.hw_composer_step_5)
    )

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
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.hw_composer_close_cd), tint = CyanAccent)
                }
                Column {
                    Text(
                        text = if (editHomeworkId != null) stringResource(R.string.hw_composer_title_edit) else stringResource(R.string.hw_composer_title_new),
                        color = TextPrimary,
                        fontWeight = FontWeight.Bold,
                        fontSize = tanweerTextSize(15f)
                    )
                    Text(
                        text = stringResource(R.string.hw_composer_step_progress, currentStep + 1, steps.size, steps[currentStep]),
                        color = CyanAccent,
                        fontSize = tanweerTextSize(11f)
                    )
                }
            }

            if (editHomeworkId == null) {
                TextButton(onClick = {
                    saveLocalDraft(currentStep)
                    Toast.makeText(context, context.getString(R.string.hw_composer_draft_local_toast), Toast.LENGTH_SHORT).show()
                }) {
                    Text(stringResource(R.string.hw_composer_save_draft_btn), color = WarmAmber)
                }
            } else if (versionsHistory.isNotEmpty() || editingVersionNumber != null) {
                TextButton(
                    onClick = { showVersionHistoryDialog = true },
                    modifier = Modifier.testTag("composer_version_history_btn")
                ) {
                    Text(
                        text = editingVersionNumber?.let { stringResource(R.string.hw_composer_history_ver_pill, it) }
                            ?: stringResource(R.string.hw_composer_history_pill),
                        color = CyanAccent
                    )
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
                    title = stringResource(R.string.hw_composer_no_assign_title),
                    subtitle = loadError ?: stringResource(R.string.hw_composer_no_assign_sub),
                    icon = "🔒",
                    actionButtonText = stringResource(R.string.common_close),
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

            if (editHomeworkId != null && (editingStatus == "PUBLISHED" || editingStatus == "CLOSED")) {
                stagedDraftVersion?.let { staged ->
                    GlassCard(
                        modifier = Modifier.fillMaxWidth().testTag("composer_staged_draft_banner"),
                        backgroundColor = WarmAmber.copy(alpha = 0.14f),
                        borderColor = WarmAmber
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                text = stringResource(R.string.hw_v2_staged_draft_banner, staged.versionNumber),
                                color = WarmAmber,
                                fontWeight = FontWeight.Bold,
                                fontSize = tanweerTextSize(12f)
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                GlassOutlinedButton(
                                    text = if (isLoadingPreview) stringResource(R.string.hw_composer_loading_preview) else stringResource(R.string.hw_v2_preview_as_student),
                                    size = GlassButtonSize.COMPACT,
                                    enabled = !isLoadingPreview && !isSubmitting,
                                    onClick = {
                                        isLoadingPreview = true
                                        scope.launch {
                                            val prev = viewModel.homeworkV2Repository.previewDraftVersion(editHomeworkId)
                                            isLoadingPreview = false
                                            prev.onSuccess {
                                                draftPreviewResponse = it
                                                pendingConfirmPublishFromPreview = false
                                                showPreviewDialog = true
                                            }.onFailure { err ->
                                                Toast.makeText(context, err.message ?: context.getString(R.string.hw_composer_preview_err_toast), Toast.LENGTH_LONG).show()
                                            }
                                        }
                                    },
                                    modifier = Modifier.weight(1f).testTag("composer_preview_draft_btn")
                                )
                            }
                        }
                    }
                }
            }

            when (currentStep) {
                // Step 0: Assigned Group + Subject + Title + Due Date
                0 -> {
                    Text(stringResource(R.string.hw_composer_assign_header), color = CyanAccent, fontWeight = FontWeight.Bold, fontSize = tanweerTextSize(13f))
                    if (assignments.isEmpty()) {
                        GlassCard(modifier = Modifier.fillMaxWidth(), backgroundColor = WarmAmber.copy(alpha = 0.12f), borderColor = WarmAmber) {
                            Text(stringResource(R.string.hw_composer_no_assign_banner), color = WarmAmber, fontSize = tanweerTextSize(12f))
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
                        label = { Text(stringResource(R.string.hw_composer_title_label)) },
                        placeholder = { Text(stringResource(R.string.hw_composer_title_ph)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("composer_title_input")
                    )

                    OutlinedTextField(
                        value = details,
                        onValueChange = { details = it },
                        label = { Text(stringResource(R.string.hw_composer_details_label)) },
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
                                Text(stringResource(R.string.hw_composer_due_date_label), color = TextSecondary, fontSize = tanweerTextSize(11f))
                                Text(dueDate, color = TextPrimary, fontWeight = FontWeight.Bold, fontSize = tanweerTextSize(14f))
                            }
                            Icon(Icons.Default.DateRange, contentDescription = stringResource(R.string.hw_composer_pick_date_cd), tint = CyanAccent)
                        }
                    }
                }

                // Step 1: Homework Kind + Teacher Reference Media
                1 -> {
                    Text(stringResource(R.string.hw_composer_kind_header), color = CyanAccent, fontWeight = FontWeight.Bold, fontSize = tanweerTextSize(13f))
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

                    Text(stringResource(R.string.hw_composer_media_header), color = CyanAccent, fontWeight = FontWeight.Bold, fontSize = tanweerTextSize(13f))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        GlassOutlinedButton(
                            text = stringResource(R.string.hw_composer_media_gallery),
                            onClick = {
                                photoPickerLauncher.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                            },
                            modifier = Modifier.weight(1f)
                        )
                        GlassOutlinedButton(
                            text = stringResource(R.string.hw_composer_media_camera),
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
                                        contentDescription = stringResource(R.string.hw_composer_media_img_cd),
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier.fillMaxSize()
                                    )
                                    IconButton(
                                        onClick = { existingMediaUrls = existingMediaUrls.filterIndexed { i, _ -> i != idx } },
                                        modifier = Modifier.align(Alignment.TopEnd).size(26.dp)
                                    ) {
                                        Icon(Icons.Default.Close, contentDescription = stringResource(R.string.hw_composer_media_del_cd), tint = RubyRed)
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
                                            contentDescription = stringResource(R.string.hw_composer_media_new_cd),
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
                                        Icon(Icons.Default.Close, contentDescription = stringResource(R.string.hw_composer_media_rem_cd), tint = RubyRed)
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
                                text = stringResource(R.string.hw_composer_notebook_no_q),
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
                            label = { Text(stringResource(R.string.hw_composer_duration_label)) },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedTextField(
                            value = maxAttemptsStr,
                            onValueChange = { maxAttemptsStr = it.filter(Char::isDigit) },
                            label = { Text(stringResource(R.string.hw_composer_max_attempts_label)) },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                    }

                    Text(stringResource(R.string.hw_composer_visibility_header), color = CyanAccent, fontWeight = FontWeight.Bold, fontSize = tanweerTextSize(12f))
                    val visibilityOptions = listOf(
                        "AFTER_REVIEW" to stringResource(R.string.hw_composer_vis_after_review),
                        "IMMEDIATE_FOR_OBJECTIVE" to stringResource(R.string.hw_composer_vis_immediate),
                        "AFTER_CLOSE" to stringResource(R.string.hw_composer_vis_after_close)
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

                    SettingToggleRow(stringResource(R.string.hw_composer_toggle_late), allowLateSubmission) { allowLateSubmission = it }
                    SettingToggleRow(stringResource(R.string.hw_composer_toggle_retry), allowRetry) { allowRetry = it }
                    SettingToggleRow(stringResource(R.string.hw_composer_toggle_shuffle_q), shuffleQuestions) { shuffleQuestions = it }
                    SettingToggleRow(stringResource(R.string.hw_composer_toggle_shuffle_opt), shuffleOptions) { shuffleOptions = it }
                    SettingToggleRow(stringResource(R.string.hw_composer_toggle_show_answers), showCorrectAnswersAfterClose) { showCorrectAnswersAfterClose = it }
                    SettingToggleRow(stringResource(R.string.hw_composer_toggle_resubmit), allowResubmission) { allowResubmission = it }
                    SettingToggleRow(stringResource(R.string.hw_composer_toggle_multi_files), allowMultipleFiles) { allowMultipleFiles = it }
                }

                // Step 4: Final Review & Save/Publish
                4 -> {
                    val totalPoints = questions.sumOf { it.points }.let {
                        if (it > 0.0) it else 10.0
                    }
                    GlassCard(modifier = Modifier.fillMaxWidth(), backgroundColor = MidnightSurface, borderColor = CyanAccent) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(stringResource(R.string.hw_composer_summary_title), color = CyanAccent, fontWeight = FontWeight.Bold, fontSize = tanweerTextSize(15f))
                            Text(stringResource(R.string.hw_composer_summary_hw_title, title.ifBlank { "—" }), color = TextPrimary, fontWeight = FontWeight.Bold)
                            Text(stringResource(R.string.hw_composer_summary_sub_group, selectedAssignment?.subjectName ?: "—", selectedAssignment?.groupName ?: "—"), color = TextSecondary, fontSize = tanweerTextSize(12f))
                            Text(stringResource(R.string.hw_composer_summary_kind, HomeworkV2Kind.fromApi(selectedKind).labelAr), color = TextSecondary, fontSize = tanweerTextSize(12f))
                            Text(stringResource(R.string.hw_composer_summary_due_attempts, dueDate, maxAttemptsStr.ifBlank { "1" }), color = TextSecondary, fontSize = tanweerTextSize(12f))
                            Text(stringResource(R.string.hw_composer_summary_stats, questions.size, totalPoints.toString(), existingMediaUrls.size + scannedPages.size), color = EmeraldGreen, fontSize = tanweerTextSize(12f), fontWeight = FontWeight.Bold)
                        }
                    }

                    val canSchedule = editHomeworkId == null || editingStatus == "DRAFT" || editingStatus == "SCHEDULED"
                    if (canSchedule) {
                        GlassCard(
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("composer_schedule_card")
                                .clickable(enabled = !isSubmitting) {
                                    submitAfterScheduleChosen = false
                                    showScheduleDialog = true
                                },
                            backgroundColor = MidnightSurface,
                            borderColor = if (scheduledPublishAtMillis != null) ElectricBlue else GlassBorderSubtle
                        ) {
                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                        Text(
                                            text = if (scheduledPublishAtMillis != null) {
                                                stringResource(
                                                    R.string.hw_composer_schedule_summary,
                                                    formatScheduledPublishTimestamp(scheduledPublishAtMillis!!)
                                                )
                                            } else {
                                                stringResource(R.string.hw_composer_schedule_not_set)
                                            },
                                            color = if (scheduledPublishAtMillis != null) ElectricBlue else TextSecondary,
                                            fontWeight = if (scheduledPublishAtMillis != null) FontWeight.Bold else FontWeight.Normal,
                                            fontSize = tanweerTextSize(12f)
                                        )
                                    }
                                    Icon(
                                        Icons.Default.Schedule,
                                        contentDescription = stringResource(R.string.hw_composer_schedule_btn),
                                        tint = ElectricBlue
                                    )
                                }

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    GlassButton(
                                        text = if (scheduledPublishAtMillis != null) {
                                            stringResource(R.string.hw_composer_reschedule_btn)
                                        } else {
                                            stringResource(R.string.hw_composer_schedule_btn)
                                        },
                                        icon = Icons.Default.Schedule,
                                        size = GlassButtonSize.COMPACT,
                                        color = ElectricBlue,
                                        textColor = TextOnAccent,
                                        enabled = !isSubmitting,
                                        onClick = {
                                            submitAfterScheduleChosen = true
                                            showScheduleDialog = true
                                        },
                                        modifier = Modifier
                                            .weight(1f)
                                            .minimumInteractiveComponentSize()
                                            .testTag("composer_schedule_btn")
                                    )

                                    if (editHomeworkId != null && editingStatus == "SCHEDULED") {
                                        GlassOutlinedButton(
                                            text = stringResource(R.string.hw_composer_cancel_schedule_btn),
                                            size = GlassButtonSize.COMPACT,
                                            borderColor = RubyRed,
                                            textColor = RubyRed,
                                            enabled = !isSubmitting,
                                            onClick = {
                                                isSubmitting = true
                                                submitError = null
                                                scope.launch {
                                                    val res = viewModel.homeworkV2Repository.cancelHomeworkScheduleV2(editHomeworkId)
                                                    isSubmitting = false
                                                    res.onSuccess {
                                                        editingStatus = "DRAFT"
                                                        scheduledPublishAtMillis = null
                                                        Toast.makeText(context, context.getString(R.string.hw_teacher_schedule_cancelled_toast), Toast.LENGTH_SHORT).show()
                                                    }.onFailure { err ->
                                                        submitError = err.message ?: context.getString(R.string.hwv2_repo_cancel_schedule_err)
                                                    }
                                                }
                                            },
                                            modifier = Modifier
                                                .weight(1f)
                                                .minimumInteractiveComponentSize()
                                                .testTag("composer_cancel_schedule_btn")
                                        )
                                    }
                                }
                            }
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
                    text = stringResource(R.string.common_previous),
                    enabled = !isSubmitting,
                    onClick = { currentStep -= 1 },
                    modifier = Modifier.weight(1f)
                )
            }
            if (currentStep < 4) {
                GlassButton(
                    text = stringResource(R.string.common_next),
                    color = CyanAccent,
                    textColor = TextOnAccent,
                    onClick = {
                        saveLocalDraft(currentStep + 1)
                        currentStep += 1
                    },
                    modifier = Modifier.weight(1.5f).testTag("composer_next_btn")
                )
            } else {
                val isEditingPublished = editHomeworkId != null && (editingStatus == "PUBLISHED" || editingStatus == "CLOSED")
                GlassOutlinedButton(
                    text = if (isSubmitting) "..." else if (isEditingPublished) stringResource(R.string.hw_composer_save_edit_draft) else stringResource(R.string.hw_composer_save_as_draft),
                    enabled = !isSubmitting,
                    onClick = { submitToServer("DRAFT") },
                    modifier = Modifier.weight(1f).testTag("composer_save_draft_btn")
                )
                GlassButton(
                    text = if (isSubmitting) stringResource(R.string.hw_composer_publishing) else if (isEditingPublished) stringResource(R.string.hw_v2_publish_new_version_cta) else stringResource(R.string.hw_composer_publish_students),
                    color = EmeraldGreen,
                    textColor = TextOnAccent,
                    enabled = !isSubmitting,
                    onClick = {
                        if (isEditingPublished) showPublishNewVersionDialog = true
                        else submitToServer("PUBLISHED")
                    },
                    modifier = Modifier.weight(1.4f).testTag("composer_publish_btn")
                )
            }
        }
    }

    if (showPublishNewVersionDialog) {
        AlertDialog(
            onDismissRequest = { if (!isSubmitting) showPublishNewVersionDialog = false },
            containerColor = MidnightSurface,
            title = { Text(stringResource(R.string.hw_v2_publish_new_version_cta), color = EmeraldGreen, fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = stringResource(R.string.hw_composer_publish_ver_desc),
                        color = TextSecondary,
                        fontSize = tanweerTextSize(12f)
                    )
                    OutlinedTextField(
                        value = publishReasonInput,
                        onValueChange = { publishReasonInput = it },
                        label = { Text(stringResource(R.string.hw_v2_publish_reason_label)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(
                    enabled = !isSubmitting,
                    onClick = {
                        showPublishNewVersionDialog = false
                        submitToServer("PUBLISHED")
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = EmeraldGreen, contentColor = TextOnAccent)
                ) {
                    Text(stringResource(R.string.hw_composer_confirm_publish_ver))
                }
            },
            dismissButton = {
                TextButton(enabled = !isSubmitting, onClick = { showPublishNewVersionDialog = false }) {
                    Text(stringResource(R.string.common_cancel), color = TextSecondary)
                }
            }
        )
    }

    if (showPreviewDialog && draftPreviewResponse != null) {
        val prev = draftPreviewResponse!!
        val impact = prev.studentImpactWarning
        val qDiff = prev.questionDiff
        val canConfirmPublish = pendingConfirmPublishFromPreview || editingStatus == "PUBLISHED" || editingStatus == "CLOSED"
        AlertDialog(
            onDismissRequest = {
                showPreviewDialog = false
                pendingConfirmPublishFromPreview = false
            },
            containerColor = MidnightSurface,
            title = { Text(stringResource(R.string.hw_v2_preview_as_student), color = CyanAccent, fontWeight = FontWeight.Bold) },
            text = {
                Column(
                    modifier = Modifier.fillMaxWidth().heightIn(max = 440.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (impact != null && impact.hasImpact) {
                        val impactColor = if (impact.inProgressAttemptsCount > 0) RubyRed else WarmAmber
                        GlassCard(
                            modifier = Modifier.fillMaxWidth().testTag("composer_preview_impact_banner"),
                            backgroundColor = impactColor.copy(alpha = 0.14f),
                            borderColor = impactColor
                        ) {
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(
                                    text = stringResource(R.string.hw_composer_preview_impact_title),
                                    color = impactColor,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = tanweerTextSize(12f)
                                )
                                impact.message?.takeIf { it.isNotBlank() }?.let { msg ->
                                    Text(msg, color = TextPrimary, fontSize = tanweerTextSize(11f))
                                }
                                Text(
                                    text = stringResource(
                                        R.string.hw_composer_preview_impact_stats,
                                        impact.attemptsCount,
                                        impact.inProgressAttemptsCount,
                                        impact.submissionsCount,
                                        impact.activeStudentsCount
                                    ),
                                    color = impactColor,
                                    fontSize = tanweerTextSize(11f)
                                )
                            }
                        }
                    }

                    Text(
                        text = stringResource(
                            R.string.hw_composer_preview_diff,
                            prev.activeVersion?.versionNumber?.toString() ?: "—",
                            (prev.activeVersion?.totalPoints ?: 0.0).toString(),
                            prev.draftVersion?.versionNumber?.toString() ?: "—",
                            (prev.draftVersion?.totalPoints ?: 0.0).toString()
                        ),
                        color = TextPrimary,
                        fontSize = tanweerTextSize(12f),
                        fontWeight = FontWeight.SemiBold
                    )
                    if (prev.changedFields.isNotEmpty()) {
                        Text(stringResource(R.string.hw_composer_preview_changes, prev.changedFields.joinToString(", ")), color = WarmAmber, fontSize = tanweerTextSize(11f))
                    }
                    if (qDiff != null) {
                        Text(
                            text = stringResource(
                                R.string.hw_composer_preview_qdiff,
                                qDiff.addedQuestionIds.size,
                                qDiff.removedQuestionIds.size,
                                qDiff.modifiedQuestionIds.size,
                                qDiff.previousCount,
                                qDiff.draftCount
                            ),
                            color = CyanAccent,
                            fontSize = tanweerTextSize(11f)
                        )
                    }
                    prev.studentPreviewQuestions.forEachIndexed { idx, q ->
                        GlassCard(modifier = Modifier.fillMaxWidth(), backgroundColor = GlassSurface) {
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(stringResource(R.string.hw_composer_preview_question_line, idx + 1, q.points.toString(), q.promptText), color = TextPrimary, fontSize = tanweerTextSize(12f), fontWeight = FontWeight.Bold)
                                q.options.orEmpty().forEach { opt ->
                                    Text("• ${opt.displayText}", color = TextSecondary, fontSize = tanweerTextSize(11f))
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                if (canConfirmPublish) {
                    Button(
                        enabled = !isSubmitting,
                        onClick = {
                            showPreviewDialog = false
                            pendingConfirmPublishFromPreview = false
                            submitToServer("PUBLISHED", previewToken = prev.previewToken)
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = EmeraldGreen, contentColor = TextOnAccent),
                        modifier = Modifier.testTag("composer_preview_confirm_publish_btn")
                    ) {
                        Text(stringResource(R.string.hw_composer_preview_confirm_publish), fontWeight = FontWeight.Bold)
                    }
                } else {
                    TextButton(onClick = { showPreviewDialog = false }) {
                        Text(stringResource(R.string.common_close), color = CyanAccent)
                    }
                }
            },
            dismissButton = {
                if (canConfirmPublish) {
                    TextButton(
                        enabled = !isSubmitting,
                        onClick = {
                            showPreviewDialog = false
                            pendingConfirmPublishFromPreview = false
                        }
                    ) {
                        Text(stringResource(R.string.common_close), color = TextSecondary)
                    }
                }
            }
        )
    }

    if (showVersionHistoryDialog) {
        AlertDialog(
            onDismissRequest = { showVersionHistoryDialog = false },
            containerColor = MidnightSurface,
            title = { Text(stringResource(R.string.hw_v2_version_history_title), color = CyanAccent, fontWeight = FontWeight.Bold) },
            text = {
                Column(
                    modifier = Modifier.fillMaxWidth().heightIn(max = 380.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (versionsHistory.isEmpty()) {
                        Text(stringResource(R.string.hw_composer_versions_empty), color = TextMuted)
                    } else {
                        versionsHistory.forEach { ver ->
                            GlassCard(modifier = Modifier.fillMaxWidth(), backgroundColor = GlassSurface) {
                                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                    Text(
                                        text = stringResource(R.string.hw_composer_version_row, ver.versionNumber, ver.versionStatus, ver.questionsCount, ver.totalPoints.toString()),
                                        color = CyanAccent,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = tanweerTextSize(12f)
                                    )
                                    Text(
                                        text = stringResource(R.string.hw_composer_version_attempts, ver.attemptsCount) +
                                            (ver.publishedByName?.let { stringResource(R.string.hw_composer_version_by_suffix, it) } ?: ""),
                                        color = TextSecondary,
                                        fontSize = tanweerTextSize(11f)
                                    )
                                    if (!ver.publishReason.isNullOrBlank()) {
                                        Text(stringResource(R.string.hw_composer_version_reason, ver.publishReason), color = WarmAmber, fontSize = tanweerTextSize(11f))
                                    }
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showVersionHistoryDialog = false }) {
                    Text(stringResource(R.string.common_close), color = CyanAccent)
                }
            }
        )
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
                    Text(stringResource(R.string.common_confirm), color = CyanAccent)
                }
            },
            dismissButton = {
                TextButton(onClick = { showDatePicker = false }) {
                    Text(stringResource(R.string.common_cancel), color = TextSecondary)
                }
            }
        ) {
            DatePicker(state = datePickerState)
        }
    }

    if (showScheduleDialog) {
        SchedulePublishDialog(
            initialMillis = scheduledPublishAtMillis,
            onDismiss = {
                showScheduleDialog = false
                submitAfterScheduleChosen = false
            },
            onConfirm = { chosenMillis ->
                scheduledPublishAtMillis = chosenMillis
                val triggerSubmit = submitAfterScheduleChosen
                showScheduleDialog = false
                submitAfterScheduleChosen = false
                if (triggerSubmit) {
                    submitToServer("SCHEDULED", scheduledOverride = chosenMillis)
                }
            }
        )
    }
}

internal fun formatScheduledPublishTimestamp(millis: Long): String {
    return SimpleDateFormat("yyyy-MM-dd • HH:mm", Locale.getDefault()).format(Date(millis))
}

internal fun combineUtcDateAndLocalTimeMillis(utcDateMillis: Long, hour: Int, minute: Int): Long {
    val utcCal = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
        timeInMillis = utcDateMillis
    }
    return Calendar.getInstance().apply {
        set(Calendar.YEAR, utcCal.get(Calendar.YEAR))
        set(Calendar.MONTH, utcCal.get(Calendar.MONTH))
        set(Calendar.DAY_OF_MONTH, utcCal.get(Calendar.DAY_OF_MONTH))
        set(Calendar.HOUR_OF_DAY, hour)
        set(Calendar.MINUTE, minute)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
    }.timeInMillis
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SchedulePublishDialog(
    initialMillis: Long?,
    onDismiss: () -> Unit,
    onConfirm: (Long) -> Unit
) {
    val defaultMillis = remember(initialMillis) {
        val minFuture = System.currentTimeMillis() + 60 * 60 * 1000L
        initialMillis?.takeIf { it > System.currentTimeMillis() + 60_000L } ?: minFuture
    }
    val initialCal = remember(defaultMillis) {
        Calendar.getInstance().apply { timeInMillis = defaultMillis }
    }
    var pickingTime by remember { mutableStateOf(false) }
    var validationError by remember { mutableStateOf<String?>(null) }

    val datePickerState = rememberDatePickerState(initialSelectedDateMillis = defaultMillis)
    val timePickerState = rememberTimePickerState(
        initialHour = initialCal.get(Calendar.HOUR_OF_DAY),
        initialMinute = initialCal.get(Calendar.MINUTE),
        is24Hour = false
    )
    val futureErrMsg = stringResource(R.string.hw_composer_err_schedule_future)

    if (!pickingTime) {
        DatePickerDialog(
            onDismissRequest = onDismiss,
            confirmButton = {
                TextButton(
                    onClick = {
                        validationError = null
                        pickingTime = true
                    },
                    modifier = Modifier.testTag("schedule_dialog_next_time_btn")
                ) {
                    Text(stringResource(R.string.hw_composer_schedule_next_time), color = CyanAccent, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = onDismiss) {
                    Text(stringResource(R.string.common_cancel), color = TextSecondary)
                }
            }
        ) {
            DatePicker(
                state = datePickerState,
                title = {
                    Text(
                        text = stringResource(R.string.hw_composer_schedule_date_title),
                        modifier = Modifier.padding(horizontal = 24.dp, vertical = 12.dp),
                        fontWeight = FontWeight.Bold
                    )
                }
            )
        }
    } else {
        val selectedDateUtc = datePickerState.selectedDateMillis ?: defaultMillis
        val dateLabel = remember(selectedDateUtc) {
            SimpleDateFormat("yyyy-MM-dd", Locale.US).apply {
                timeZone = TimeZone.getTimeZone("UTC")
            }.format(Date(selectedDateUtc))
        }
        AlertDialog(
            onDismissRequest = onDismiss,
            containerColor = MidnightSurface,
            title = {
                Text(
                    text = stringResource(R.string.hw_composer_schedule_time_title, dateLabel),
                    color = CyanAccent,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    TimePicker(state = timePickerState)
                    if (validationError != null) {
                        Text(validationError!!, color = RubyRed, fontSize = tanweerTextSize(12f))
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val combined = combineUtcDateAndLocalTimeMillis(
                            utcDateMillis = selectedDateUtc,
                            hour = timePickerState.hour,
                            minute = timePickerState.minute
                        )
                        if (combined <= System.currentTimeMillis() + 60_000L) {
                            validationError = futureErrMsg
                        } else {
                            onConfirm(combined)
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = ElectricBlue, contentColor = TextOnAccent),
                    modifier = Modifier.testTag("schedule_dialog_confirm_btn")
                ) {
                    Text(stringResource(R.string.hw_composer_schedule_confirm), fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    TextButton(onClick = {
                        validationError = null
                        pickingTime = false
                    }) {
                        Text(stringResource(R.string.hw_composer_schedule_back_date), color = CyanAccent)
                    }
                    TextButton(onClick = onDismiss) {
                        Text(stringResource(R.string.common_cancel), color = TextSecondary)
                    }
                }
            }
        )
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
