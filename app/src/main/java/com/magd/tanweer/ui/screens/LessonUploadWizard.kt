package com.magd.tanweer.ui.screens

import androidx.compose.animation.togetherWith
import android.Manifest
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.magd.tanweer.R
import com.magd.tanweer.data.model.SubjectItem
import com.magd.tanweer.ui.TanweerViewModel
import com.magd.tanweer.ui.components.GlassButton
import com.magd.tanweer.ui.components.GlassCard
import com.magd.tanweer.ui.components.GlassOutlinedButton
import com.magd.tanweer.ui.components.LessonStudioVisualHeader
import com.magd.tanweer.ui.theme.MidnightBackground
import com.magd.tanweer.ui.theme.MidnightSurface
import com.magd.tanweer.ui.theme.RubyRed
import com.magd.tanweer.ui.theme.TextPrimary
import com.magd.tanweer.util.CameraCaptureFileStore
import com.magd.tanweer.util.ImageProcessingUtils
import com.magd.tanweer.util.ProcessedPageResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.Locale
import java.util.UUID

private const val LESSON_UPLOAD_STEP_COUNT = 4

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun UploadLessonDialog(
    viewModel: TanweerViewModel,
    initialSubjectId: String? = null,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val account by viewModel.currentUser.collectAsStateWithLifecycle()
    val accountId = account?.id.orEmpty()
    val selectedDate by viewModel.selectedDate.collectAsStateWithLifecycle()
    val subjects = remember { viewModel.getSubjectsForCurrentGrade() }

    var subjectId by rememberSaveable { mutableStateOf(initialSubjectId ?: subjects.firstOrNull()?.id.orEmpty()) }
    var lessonTitle by rememberSaveable { mutableStateOf("") }
    var description by rememberSaveable { mutableStateOf("") }
    var lessonDate by rememberSaveable { mutableStateOf(selectedDate) }
    var autoEnhance by rememberSaveable { mutableStateOf(true) }
    var step by rememberSaveable { mutableIntStateOf(0) }
    var isUploading by remember { mutableStateOf(false) }
    var isSavingAndClosing by remember { mutableStateOf(false) }
    var draftLoaded by remember(accountId) { mutableStateOf(false) }
    var activeDraftAccountId by rememberSaveable { mutableStateOf<String?>(null) }
    var draftSaveFailed by remember { mutableStateOf(false) }
    var showDatePicker by remember { mutableStateOf(false) }
    var showDeleteDraftDialog by remember { mutableStateOf(false) }
    var cropPageId by remember { mutableStateOf<String?>(null) }
    var cropValue by remember { mutableFloatStateOf(0f) }
    val snackbar = remember { SnackbarHostState() }

    val pageSaver = remember(context) {
        scanPageListSaver<LessonScanPage>(
            toRecord = { page -> ScanPageDraftRecord(
                id = page.id,
                sourceUri = page.uri?.toString(),
                processedFilePath = page.processedResult?.file?.absolutePath,
                rotation = page.rotation,
                autoEnhance = page.autoEnhance,
                blackAndWhite = page.blackAndWhite,
                isProcessing = page.isProcessing,
                cropInsetFraction = page.cropInsetFraction
            ) },
            fromRecord = { record, processed, preview, shouldResume -> LessonScanPage(
                id = record.id,
                uri = record.sourceUri?.let(Uri::parse),
                processedResult = processed,
                displayBitmap = preview,
                rotation = record.rotation,
                autoEnhance = record.autoEnhance,
                blackAndWhite = record.blackAndWhite,
                cropInsetFraction = record.cropInsetFraction,
                isProcessing = shouldResume
            ) }
        )
    }
    var pages by rememberSaveable(stateSaver = pageSaver) { mutableStateOf<List<LessonScanPage>>(emptyList()) }
    var cameraPath by rememberSaveable { mutableStateOf<String?>(null) }
    var cameraPageId by rememberSaveable { mutableStateOf<String?>(null) }
    var cameraCapturePending by rememberSaveable { mutableStateOf(false) }
    var galleryOwnerAccountId by rememberSaveable { mutableStateOf<String?>(null) }
    var cameraPermissionOwnerAccountId by rememberSaveable { mutableStateOf<String?>(null) }
    val processingIds = remember { mutableSetOf<String>() }
    val processingMutex = remember { Mutex() }

    fun updatePage(updated: LessonScanPage) {
        pages = pages.map { if (it.id == updated.id) updated else it }
    }

    suspend fun saveDraft(): Boolean {
        if (accountId.isBlank()) return false
        if (lessonTitle.isBlank() && description.isBlank() && pages.isEmpty()) {
            LessonUploadDraftStore.clear(context, accountId)
            return true
        }
        val draft = LessonUploadDraft(
            subjectId = subjectId,
            title = lessonTitle,
            description = description,
            studyDate = lessonDate,
            autoEnhance = autoEnhance,
            step = step,
            pages = pages.map { page -> LessonUploadDraftPage(
                id = page.id,
                sourceUri = page.uri?.toString(),
                processedFilePath = page.processedResult?.file?.absolutePath,
                rotation = page.rotation,
                autoEnhance = page.autoEnhance,
                blackAndWhite = page.blackAndWhite,
                cropInsetFraction = page.cropInsetFraction
            ) }
        )
        return try {
            LessonUploadDraftStore.save(context, accountId, draft)
            draftSaveFailed = false
            true
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            draftSaveFailed = true
            false
        }
    }

    LaunchedEffect(accountId) {
        // Preserve restored SavedState on first composition (including an in-flight camera result),
        // but never carry one authenticated account's in-memory form into another account.
        val accountChanged = accountId.isNotBlank() && activeDraftAccountId != null && activeDraftAccountId != accountId
        if (accountChanged) {
            CameraCaptureFileStore.delete(context, cameraPath)
            subjectId = initialSubjectId ?: subjects.firstOrNull()?.id.orEmpty()
            lessonTitle = ""
            description = ""
            lessonDate = selectedDate
            autoEnhance = true
            step = 0
            pages = emptyList()
            cameraPath = null
            cameraPageId = null
            cameraCapturePending = false
            galleryOwnerAccountId = null
            cameraPermissionOwnerAccountId = null
        }
        if (accountId.isNotBlank()) activeDraftAccountId = accountId
        draftLoaded = false
        if (accountId.isBlank()) {
            draftLoaded = true
            return@LaunchedEffect
        }
        val draft = runCatching { LessonUploadDraftStore.load(context, accountId) }.getOrNull()
        if (draft != null) {
            subjectId = draft.subjectId.ifBlank { initialSubjectId ?: subjects.firstOrNull()?.id.orEmpty() }
            lessonTitle = draft.title
            description = draft.description
            lessonDate = draft.studyDate.ifBlank { selectedDate }
            autoEnhance = draft.autoEnhance
            step = draft.step.coerceIn(0, LESSON_UPLOAD_STEP_COUNT - 1)
            pages = draft.pages.mapNotNull { item ->
                val sourceUri = item.sourceUri?.let(Uri::parse)
                val processed = ImageProcessingUtils.restoreProcessedPageResult(item.processedFilePath)
                if (sourceUri == null && processed == null) return@mapNotNull null
                LessonScanPage(
                    id = item.id,
                    uri = sourceUri,
                    processedResult = processed,
                    displayBitmap = processed?.file?.let { ImageProcessingUtils.decodeProcessedPreview(it.absolutePath, maxDimension = 320) },
                    rotation = item.rotation,
                    autoEnhance = item.autoEnhance,
                    blackAndWhite = item.blackAndWhite,
                    cropInsetFraction = item.cropInsetFraction,
                    isProcessing = processed == null && sourceUri != null
                )
            }
            if (draft.title.isNotBlank() || draft.description.isNotBlank() || draft.pages.isNotEmpty()) {
                Toast.makeText(context, R.string.lesson_upload_draft_restored, Toast.LENGTH_SHORT).show()
            }
        }
        draftLoaded = true
    }

    LaunchedEffect(accountId, draftLoaded, subjectId, lessonTitle, description, lessonDate, autoEnhance, step, pages) {
        if (!draftLoaded || accountId.isBlank() || isUploading) return@LaunchedEffect
        if (cameraCapturePending || pages.any { it.isProcessing }) return@LaunchedEffect
        delay(400)
        saveDraft()
    }
    fun processPage(page: LessonScanPage) {
        if (!processingIds.add(page.id)) return
        scope.launch {
            var persistedSource: Uri? = null
            try {
                persistedSource = ImageProcessingUtils.persistDraftSource(
                    context = context,
                    pageId = page.id,
                    sourceUri = page.uri,
                    rawBitmap = page.rawBitmap
                )
                if (persistedSource == null) {
                    updatePage(page.copy(isProcessing = false))
                    Toast.makeText(context, R.string.scan_draft_save_failed, Toast.LENGTH_LONG).show()
                    return@launch
                }

                val sourcePage = page.copy(uri = persistedSource, rawBitmap = null, isProcessing = true)
                updatePage(sourcePage)
                // Process one full-resolution page at a time to bound peak bitmap memory.
                val processed = processingMutex.withLock {
                    runCatching {
                        ImageProcessingUtils.loadAndProcessImage(
                            context = context,
                            uri = persistedSource,
                            rawBitmap = null,
                            autoEnhance = page.autoEnhance,
                            blackAndWhite = page.blackAndWhite,
                            rotationDegrees = page.rotation,
                            cropInsetFraction = page.cropInsetFraction
                        )
                    }.getOrNull()
                }
                val preview = processed?.file?.let {
                    ImageProcessingUtils.decodeProcessedPreview(it.absolutePath, maxDimension = 320)
                }
                if (pages.any { it.id == page.id }) {
                    updatePage(sourcePage.copy(processedResult = processed, displayBitmap = preview, isProcessing = false))
                } else {
                    ImageProcessingUtils.deleteDraftPage(context, persistedSource, processed?.file?.absolutePath)
                }
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                updatePage(page.copy(uri = persistedSource ?: page.uri, rawBitmap = null, isProcessing = false))
                Toast.makeText(context, R.string.lesson_upload_page_failed, Toast.LENGTH_LONG).show()
            } finally {
                processingIds.remove(page.id)
            }
        }
    }

    LaunchedEffect(pages.filter { it.isProcessing && it.processedResult == null }.map { it.id }) {
        pages.filter { it.isProcessing && it.processedResult == null }.forEach(::processPage)
    }

    val galleryLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia(maxItems = 8)
    ) { selectedUris ->
        val pickerAccountId = galleryOwnerAccountId
        galleryOwnerAccountId = null
        if (pickerAccountId == accountId && selectedUris.isNotEmpty()) {
            if (pages.size + selectedUris.size > 20) {
                Toast.makeText(context, R.string.lesson_upload_page_limit, Toast.LENGTH_LONG).show()
            } else {
                selectedUris.forEach { uri ->
                    runCatching {
                        context.contentResolver.takePersistableUriPermission(
                            uri,
                            android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
                        )
                    }
                }
                pages = pages + selectedUris.map { uri ->
                    LessonScanPage(uri = uri, autoEnhance = autoEnhance, isProcessing = true)
                }
                step = 2
            }
        }
    }

    val cameraLauncher = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { success ->
        val path = cameraPath
        val id = cameraPageId
        cameraPath = null
        cameraPageId = null
        if (path != null) {
            if (!success || id.isNullOrBlank()) {
                CameraCaptureFileStore.delete(context, path)
                cameraCapturePending = false
            } else {
                scope.launch {
                    try {
                        val source = CameraCaptureFileStore.persistToDraft(context, id, path)
                        if (source == null) {
                            Toast.makeText(context, R.string.scan_draft_save_failed, Toast.LENGTH_LONG).show()
                        } else {
                            pages = pages + LessonScanPage(
                                id = id,
                                uri = source,
                                autoEnhance = autoEnhance,
                                isProcessing = true
                            )
                            step = 2
                        }
                    } finally {
                        cameraCapturePending = false
                    }
                }
            }
        } else {
            cameraCapturePending = false
        }
    }

    fun launchCamera() {
        if (cameraPath != null || pages.size >= 20) return
        val id = UUID.randomUUID().toString()
        val target = runCatching { CameraCaptureFileStore.create(context, id) }.getOrElse {
            Toast.makeText(context, R.string.scan_draft_save_failed, Toast.LENGTH_LONG).show()
            return
        }
        cameraPath = target.file.absolutePath
        cameraPageId = id
        cameraCapturePending = true
        runCatching { cameraLauncher.launch(target.contentUri) }.onFailure {
            CameraCaptureFileStore.delete(context, target.file.absolutePath)
            cameraPath = null
            cameraPageId = null
            cameraCapturePending = false
            Toast.makeText(context, R.string.scan_draft_save_failed, Toast.LENGTH_LONG).show()
        }
    }

    val cameraPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val permissionAccountId = cameraPermissionOwnerAccountId
        cameraPermissionOwnerAccountId = null
        if (granted && permissionAccountId == accountId) launchCamera()
        else if (permissionAccountId == accountId) Toast.makeText(context, R.string.lesson_upload_camera_permission, Toast.LENGTH_SHORT).show()
    }

    fun reprocess(page: LessonScanPage, transform: (LessonScanPage) -> LessonScanPage) {
        scope.launch {
            ImageProcessingUtils.deleteProcessedDraftFile(context, page.processedResult?.file?.absolutePath)
            val updated = transform(page).copy(processedResult = null, displayBitmap = null, isProcessing = true)
            updatePage(updated)
            processPage(updated)
        }
    }

    fun removePage(index: Int) {
        val removed = pages.getOrNull(index) ?: return
        pages = pages.filterNot { it.id == removed.id }
        scope.launch {
            val result = snackbar.showSnackbar(
                message = context.getString(R.string.lesson_upload_page_removed),
                actionLabel = context.getString(R.string.lesson_upload_undo),
                withDismissAction = true
            )
            if (result == SnackbarResult.ActionPerformed) {
                if (pages.none { it.id == removed.id }) {
                    pages = pages.toMutableList().apply { add(index.coerceIn(0, size), removed) }
                }
            } else {
                ImageProcessingUtils.deleteDraftPage(
                    context,
                    removed.uri,
                    removed.processedResult?.file?.absolutePath
                )
            }
        }
    }

    fun closeAndKeepDraft() {
        if (isUploading || isSavingAndClosing) return
        isSavingAndClosing = true
        scope.launch {
            // Do not close while a picker/camera page is still being copied or processed.
            val settled = withTimeoutOrNull(30_000L) {
                snapshotFlow { cameraCapturePending || pages.any { it.isProcessing } }.first { processing -> !processing }
                true
            } ?: false
            if (!settled) {
                Toast.makeText(context, R.string.lesson_upload_draft_wait_failed, Toast.LENGTH_LONG).show()
                isSavingAndClosing = false
                return@launch
            }
            val saved = saveDraft()
            if (!saved && (lessonTitle.isNotBlank() || description.isNotBlank() || pages.isNotEmpty())) {
                Toast.makeText(context, R.string.lesson_upload_draft_save_failed, Toast.LENGTH_LONG).show()
                isSavingAndClosing = false
            } else {
                onDismiss()
            }
        }
    }

    fun deleteDraft() {
        scope.launch {
            pages.forEach { page ->
                ImageProcessingUtils.deleteDraftPage(context, page.uri, page.processedResult?.file?.absolutePath)
            }
            CameraCaptureFileStore.delete(context, cameraPath)
            LessonUploadDraftStore.clear(context, accountId)
            pages = emptyList()
            lessonTitle = ""
            description = ""
            subjectId = initialSubjectId ?: subjects.firstOrNull()?.id.orEmpty()
            step = 0
            showDeleteDraftDialog = false
            Toast.makeText(context, R.string.lesson_upload_draft_deleted, Toast.LENGTH_SHORT).show()
        }
    }

    val selectedSubject = subjects.firstOrNull { it.id == subjectId }
    val pagesReady = pages.all { !it.isProcessing && it.processedResult != null }
    val dateMillis = remember(lessonDate) {
        runCatching {
            LocalDate.parse(lessonDate).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        }.getOrNull()
    }
    val datePickerState = rememberDatePickerState(initialSelectedDateMillis = dateMillis)
    LaunchedEffect(showDatePicker, dateMillis) {
        if (showDatePicker) datePickerState.selectedDateMillis = dateMillis
    }

    BackHandler(enabled = step > 0 && !isUploading && !isSavingAndClosing) {
        step = (step - 1).coerceAtLeast(0)
    }
    Dialog(
        onDismissRequest = ::closeAndKeepDraft,
        properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = false)
    ) {
        Scaffold(
            containerColor = MidnightBackground,
            snackbarHost = { SnackbarHost(snackbar) },
            topBar = {
                LessonUploadWizardTopBar(step = step, pageCount = pages.size, onClose = ::closeAndKeepDraft)
            },
            bottomBar = {
                LessonUploadWizardBottomBar(
                    step = step,
                    busy = isUploading || isSavingAndClosing || cameraCapturePending || pages.any { it.isProcessing },
                    canContinue = draftLoaded && subjectId.isNotBlank() &&
                        (step == 0 || lessonTitle.isNotBlank()) &&
                        (step != 2 || pagesReady) && (step != 3 || pagesReady),
                    draftSaveFailed = draftSaveFailed,
                    hasDraft = lessonTitle.isNotBlank() || description.isNotBlank() || pages.isNotEmpty(),
                    onDeleteDraft = { showDeleteDraftDialog = true },
                    onBack = { step = (step - 1).coerceAtLeast(0) },
                    onContinue = {
                        if (step == 2 && !pagesReady) {
                            scope.launch { snackbar.showSnackbar(context.getString(R.string.lesson_upload_wait_processing)) }
                        } else {
                            step = (step + 1).coerceAtMost(LESSON_UPLOAD_STEP_COUNT - 1)
                        }
                    },
                    onPublish = {
                        if (lessonTitle.isBlank() || !pagesReady || isUploading) return@LessonUploadWizardBottomBar
                        isUploading = true
                        scope.launch {
                            val readyPages = pages.mapNotNull { it.processedResult }
                            val finalDescription = description.ifBlank {
                                if (readyPages.isEmpty()) context.getString(R.string.lesson_upload_untitled)
                                else context.getString(R.string.lesson_upload_review_pages, readyPages.size)
                            }
                            val result = try {
                                viewModel.addLessonWithPages(
                                    subjectId = subjectId,
                                    title = lessonTitle.trim(),
                                    description = finalDescription,
                                    date = lessonDate,
                                    pages = readyPages,
                                    expectedAccountId = accountId
                                )
                            } catch (error: CancellationException) {
                                throw error
                            } catch (error: Exception) {
                                Result.failure(error)
                            }
                            isUploading = false
                            if (result.isSuccess) {
                                val publication = result.getOrNull()
                                Toast.makeText(
                                    context,
                                    if (publication?.isSynced == true) R.string.lesson_upload_published else R.string.lesson_upload_queued,
                                    if (publication?.isSynced == true) Toast.LENGTH_SHORT else Toast.LENGTH_LONG
                                ).show()
                                // Processed files are now owned by the outbox; only the source copies are removed.
                                pages.forEach { ImageProcessingUtils.deleteDraftSource(context, it.uri) }
                                LessonUploadDraftStore.clear(context, accountId)
                                onDismiss()
                            } else {
                                Toast.makeText(context, R.string.lesson_upload_publish_failed, Toast.LENGTH_LONG).show()
                                saveDraft()
                            }
                        }
                    }
                )
            }
        ) { insets ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(insets)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(13.dp)
            ) {
                LessonStudioVisualHeader()
                AnimatedContent(
                    targetState = step,
                    transitionSpec = {
                        (fadeIn() + slideInHorizontally { it / 10 }) togetherWith
                            (fadeOut() + slideOutHorizontally { -it / 10 })
                    },
                    label = "lesson-upload-step"
                ) { target ->
                    when (target) {
                        0 -> LessonUploadSubjectStep(subjects, subjectId) { subjectId = it }
                        1 -> LessonUploadDetailsStep(
                            title = lessonTitle,
                            onTitleChange = { lessonTitle = it },
                            description = description,
                            onDescriptionChange = { description = it },
                            date = lessonDate,
                            onDateClick = { showDatePicker = true }
                        )
                        2 -> LessonUploadPagesStep(
                            pages = pages,
                            autoEnhance = autoEnhance,
                            onAutoEnhanceChange = { enabled ->
                                autoEnhance = enabled
                                pages.filter { it.autoEnhance != enabled }.forEach { page ->
                                    reprocess(page) { it.copy(autoEnhance = enabled) }
                                }
                            },
                            onCamera = { cameraPermissionOwnerAccountId = accountId; cameraPermission.launch(Manifest.permission.CAMERA) },
                            onGallery = {
                            galleryOwnerAccountId = accountId
                                galleryLauncher.launch(
                                    androidx.activity.result.PickVisualMediaRequest(
                                        ActivityResultContracts.PickVisualMedia.ImageOnly
                                    )
                                )
                            },
                            onRotate = { page -> reprocess(page) { it.copy(rotation = (it.rotation + 90f) % 360f) } },
                            onContrast = { page -> reprocess(page) { it.copy(blackAndWhite = !it.blackAndWhite) } },
                            onCrop = { page -> cropPageId = page.id; cropValue = page.cropInsetFraction },
                            onRetry = { page -> reprocess(page) { it } },
                            onMove = { index, delta ->
                                val targetIndex = index + delta
                                if (targetIndex in pages.indices) {
                                    pages = pages.toMutableList().apply {
                                        val item = removeAt(index)
                                        add(targetIndex, item)
                                    }
                                }
                            },
                            onRemove = ::removePage
                        )
                        else -> LessonUploadReviewStep(
                            title = lessonTitle,
                            description = description,
                            subjectName = selectedSubject?.name ?: subjectId,
                            date = lessonDate,
                            pages = pages,
                            ready = pagesReady
                        )
                    }
                }
            }
        }
    }

    if (showDatePicker) {
        DatePickerDialog(
            onDismissRequest = { showDatePicker = false },
            confirmButton = {
                TextButton(onClick = {
                    datePickerState.selectedDateMillis?.let { millis ->
                        val date = Instant.ofEpochMilli(millis).atZone(ZoneOffset.UTC).toLocalDate()
                        lessonDate = "%04d-%02d-%02d".format(Locale.ROOT, date.year, date.monthValue, date.dayOfMonth)
                    }
                    showDatePicker = false
                }) { Text(stringResource(R.string.homework_study_date_confirm)) }
            },
            dismissButton = {
                TextButton(onClick = { showDatePicker = false }) {
                    Text(stringResource(R.string.homework_study_date_cancel))
                }
            }
        ) { DatePicker(state = datePickerState) }
    }

    val cropPage = pages.firstOrNull { it.id == cropPageId }
    if (cropPage != null) {
        LessonPageCropDialog(
            page = cropPage,
            cropValue = cropValue,
            onCropChange = { cropValue = it },
            onApply = {
                reprocess(cropPage) { it.copy(cropInsetFraction = cropValue.coerceIn(0f, 0.28f)) }
                cropPageId = null
            },
            onReset = { cropValue = 0f },
            onDismiss = { cropPageId = null }
        )
    }

    if (showDeleteDraftDialog) {
        AlertDialog(
            onDismissRequest = { showDeleteDraftDialog = false },
            title = { Text(stringResource(R.string.lesson_upload_delete_draft_title), color = TextPrimary) },
            text = { Text(stringResource(R.string.lesson_upload_delete_draft_message)) },
            confirmButton = {
                TextButton(onClick = ::deleteDraft) {
                    Text(stringResource(R.string.lesson_upload_discard), color = RubyRed)
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteDraftDialog = false }) {
                    Text(stringResource(R.string.lesson_upload_keep_draft))
                }
            }
        )
    }
}
