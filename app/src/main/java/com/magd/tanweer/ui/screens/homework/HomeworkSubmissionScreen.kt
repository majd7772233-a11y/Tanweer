package com.magd.tanweer.ui.screens.homework

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.magd.tanweer.R
import com.magd.tanweer.data.model.StudentHomeworkCardV2
import com.magd.tanweer.data.model.SubmitHandwrittenNotebookResponse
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
import java.util.UUID

/**
 * Dedicated multi-page handwritten notebook submission & resubmission screen.
 * Reuses ImageProcessingUtils + HomeworkScanPage + scanPageListSaver cleanly and uses
 * the zero-permission Android Photo Picker alongside Camera capture.
 * Notebook upload always yields status=SUBMITTED (never auto-graded).
 */
@Composable
fun HomeworkSubmissionScreen(
    viewModel: TanweerViewModel,
    homework: StudentHomeworkCardV2,
    returnedReason: String? = null,
    pagesToRetake: List<Int> = emptyList(),
    onClose: (submitted: Boolean) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val currentUser by viewModel.currentUser.collectAsStateWithLifecycle()
    val studentId = currentUser?.id.orEmpty()
    val pendingQueue by viewModel.homeworkV2Repository
        .observeHandwrittenQueueForHomework(studentId, homework.id)
        .collectAsStateWithLifecycle(initialValue = emptyList())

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

    var pages by rememberSaveable(stateSaver = pagesSaver) {
        mutableStateOf<List<HomeworkScanPage>>(emptyList())
    }
    var pendingCameraPath by rememberSaveable { mutableStateOf<String?>(null) }
    var studentNote by rememberSaveable { mutableStateOf("") }
    var submissionIdempotencyKey by rememberSaveable { mutableStateOf(UUID.randomUUID().toString()) }
    var isUploading by remember { mutableStateOf(false) }
    var uploadError by remember { mutableStateOf<String?>(null) }
    var receipt by remember { mutableStateOf<SubmitHandwrittenNotebookResponse?>(null) }

    fun processNewUri(uri: Uri) {
        val tempId = UUID.randomUUID().toString()
        pages = pages + HomeworkScanPage(id = tempId, uri = uri, isProcessing = true)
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
                withContext(Dispatchers.IO) {
                    ImageProcessingUtils.decodeProcessedPreview(it.file.absolutePath)
                }
            }
            pages = pages.map { p ->
                if (p.id == tempId) {
                    p.copy(processedResult = result, displayBitmap = bitmap, isProcessing = false)
                } else p
            }
        }
    }

    fun reprocessPage(target: HomeworkScanPage, nextRotation: Float, nextEnhance: Boolean) {
        val uri = target.uri ?: return
        pages = pages.map { if (it.id == target.id) it.copy(rotation = nextRotation, autoEnhance = nextEnhance, isProcessing = true) else it }
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                ImageProcessingUtils.loadAndProcessImage(
                    context = context,
                    uri = uri,
                    rawBitmap = null,
                    autoEnhance = nextEnhance,
                    blackAndWhite = false,
                    rotationDegrees = nextRotation
                )
            }
            val bitmap = result?.let {
                withContext(Dispatchers.IO) {
                    ImageProcessingUtils.decodeProcessedPreview(it.file.absolutePath)
                }
            }
            pages = pages.map { p ->
                if (p.id == target.id) {
                    p.copy(processedResult = result, displayBitmap = bitmap, isProcessing = false)
                } else p
            }
        }
    }

    val photoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia(maxItems = 8)
    ) { uris ->
        uris.forEach(::processNewUri)
    }

    val cameraLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.TakePicture()
    ) { ok ->
        val path = pendingCameraPath
        pendingCameraPath = null
        if (ok && !path.isNullOrBlank()) {
            val file = File(path)
            if (file.exists()) processNewUri(Uri.fromFile(file))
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
            Toast.makeText(context, context.getString(R.string.hw_notebook_camera_perm_toast), Toast.LENGTH_SHORT).show()
        }
    }

    BackHandler {
        onClose(receipt != null)
    }

    if (receipt != null) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(MidnightBackground)
                .padding(20.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            GlassCard(modifier = Modifier.fillMaxWidth(), backgroundColor = MidnightSurface, borderColor = EmeraldGreen) {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(Icons.Default.CheckCircle, contentDescription = null, tint = EmeraldGreen, modifier = Modifier.size(48.dp))
                    Text(stringResource(R.string.hw_notebook_success_title), color = TextPrimary, fontWeight = FontWeight.Black, fontSize = tanweerTextSize(18f))
                    Text(
                        text = stringResource(R.string.hw_notebook_success_meta, receipt!!.pagesCount),
                        color = WarmAmber,
                        fontSize = tanweerTextSize(13f)
                    )
                    GlassButton(
                        text = stringResource(R.string.hw_notebook_back_to_list),
                        color = CyanAccent,
                        textColor = TextOnAccent,
                        onClick = { onClose(true) },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        }
        return
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MidnightBackground)
            .testTag("homework_notebook_submission_screen")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(MidnightSurface)
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(
                onClick = { onClose(false) },
                modifier = Modifier.minimumInteractiveComponentSize()
            ) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.common_back), tint = CyanAccent)
            }
            Column {
                Text(stringResource(R.string.hw_notebook_header_title), color = TextPrimary, fontWeight = FontWeight.Bold, fontSize = tanweerTextSize(15f))
                Text(homework.title, color = TextSecondary, fontSize = tanweerTextSize(12f))
            }
        }

        LazyColumn(
            modifier = Modifier.weight(1f).padding(horizontal = 16.dp),
            contentPadding = PaddingValues(top = 12.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (!returnedReason.isNullOrBlank() || pagesToRetake.isNotEmpty()) {
                item {
                    GlassCard(
                        modifier = Modifier.fillMaxWidth(),
                        backgroundColor = WarmAmber.copy(alpha = 0.14f),
                        borderColor = WarmAmber
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(stringResource(R.string.hw_notebook_return_required), color = WarmAmber, fontWeight = FontWeight.Bold, fontSize = tanweerTextSize(13f))
                            if (!returnedReason.isNullOrBlank()) {
                                Text(returnedReason, color = TextPrimary, fontSize = tanweerTextSize(12f))
                            }
                            if (pagesToRetake.isNotEmpty()) {
                                Text(
                                    text = stringResource(R.string.hw_v2_pages_to_retake_title) + ": " +
                                        pagesToRetake.joinToString(", ") { context.getString(R.string.hw_notebook_page_item, it) },
                                    color = WarmAmber,
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = tanweerTextSize(11.5f)
                                )
                            }
                        }
                    }
                }
            }

            if (pendingQueue.isNotEmpty()) {
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        pendingQueue.forEach { qItem ->
                            GlassCard(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("notebook_offline_queue_card"),
                                backgroundColor = MidnightSurface,
                                borderColor = WarmAmber.copy(alpha = 0.65f)
                            ) {
                                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text(
                                        text = stringResource(R.string.hw_v2_offline_pending_badge),
                                        color = WarmAmber,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = tanweerTextSize(12f)
                                    )
                                    if (!qItem.lastError.isNullOrBlank()) {
                                        Text(qItem.lastError!!, color = TextSecondary, fontSize = tanweerTextSize(11f))
                                    }
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        GlassButton(
                                            text = stringResource(R.string.hw_v2_offline_retry_send),
                                            color = CyanAccent,
                                            textColor = TextOnAccent,
                                            enabled = !isUploading,
                                            onClick = {
                                                isUploading = true
                                                uploadError = null
                                                scope.launch {
                                                    val res = viewModel.homeworkV2Repository.retryHandwrittenQueueItem(qItem)
                                                    isUploading = false
                                                    res.onSuccess { receipt = it }
                                                        .onFailure { uploadError = it.message }
                                                }
                                            },
                                            modifier = Modifier.weight(1f)
                                        )
                                        TextButton(
                                            enabled = !isUploading,
                                            onClick = {
                                                scope.launch {
                                                    viewModel.homeworkV2Repository.cancelHandwrittenQueueItem(qItem.idempotencyKey)
                                                }
                                            },
                                            modifier = Modifier.minimumInteractiveComponentSize()
                                        ) {
                                            Text(stringResource(R.string.common_delete), color = RubyRed)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    GlassOutlinedButton(
                        text = stringResource(R.string.hw_notebook_camera_btn),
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
                        modifier = Modifier.weight(1f).testTag("notebook_camera_btn")
                    )
                    GlassButton(
                        text = stringResource(R.string.hw_notebook_picker_btn),
                        color = CyanAccent,
                        textColor = TextOnAccent,
                        onClick = {
                            photoPickerLauncher.launch(
                                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                            )
                        },
                        modifier = Modifier.weight(1f).testTag("notebook_picker_btn")
                    )
                }
            }

            item {
                OutlinedTextField(
                    value = studentNote,
                    onValueChange = { studentNote = it },
                    label = { Text(stringResource(R.string.hw_notebook_note_label)) },
                    minLines = 2,
                    maxLines = 4,
                    modifier = Modifier.fillMaxWidth()
                )
            }

            if (uploadError != null) {
                item {
                    GlassCard(
                        modifier = Modifier.fillMaxWidth(),
                        backgroundColor = RubyRed.copy(alpha = 0.12f),
                        borderColor = RubyRed
                    ) {
                        Text(uploadError!!, color = RubyRed, fontSize = tanweerTextSize(12f))
                    }
                }
            }

            if (pages.isEmpty()) {
                item {
                    EmptyStateGlass(
                        title = stringResource(R.string.hw_notebook_empty_title),
                        subtitle = stringResource(R.string.hw_notebook_empty_subtitle),
                        icon = "📓"
                    )
                }
            } else {
                itemsIndexed(pages, key = { _, p -> p.id }) { idx, page ->
                    GlassCard(modifier = Modifier.fillMaxWidth(), backgroundColor = MidnightSurface) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(stringResource(R.string.hw_notebook_page_item, idx + 1), color = CyanAccent, fontWeight = FontWeight.Bold)
                                Row {
                                    IconButton(
                                        enabled = idx > 0,
                                        onClick = {
                                            val list = pages.toMutableList()
                                            val tmp = list[idx - 1]
                                            list[idx - 1] = list[idx]
                                            list[idx] = tmp
                                            pages = list
                                        },
                                        modifier = Modifier.minimumInteractiveComponentSize()
                                    ) {
                                        Icon(Icons.Default.ArrowUpward, contentDescription = stringResource(R.string.hw_notebook_move_up_cd), tint = TextSecondary)
                                    }
                                    IconButton(
                                        enabled = idx < pages.lastIndex,
                                        onClick = {
                                            val list = pages.toMutableList()
                                            val tmp = list[idx + 1]
                                            list[idx + 1] = list[idx]
                                            list[idx] = tmp
                                            pages = list
                                        },
                                        modifier = Modifier.minimumInteractiveComponentSize()
                                    ) {
                                        Icon(Icons.Default.ArrowDownward, contentDescription = stringResource(R.string.hw_notebook_move_down_cd), tint = TextSecondary)
                                    }
                                    IconButton(
                                        onClick = { reprocessPage(page, (page.rotation + 90f) % 360f, page.autoEnhance) },
                                        modifier = Modifier.minimumInteractiveComponentSize()
                                    ) {
                                        Icon(Icons.Default.RotateRight, contentDescription = stringResource(R.string.hw_notebook_rotate_cd), tint = CyanAccent)
                                    }
                                    IconButton(
                                        onClick = { reprocessPage(page, page.rotation, !page.autoEnhance) },
                                        modifier = Modifier.minimumInteractiveComponentSize()
                                    ) {
                                        Icon(
                                            Icons.Default.AutoFixHigh,
                                            contentDescription = stringResource(R.string.hw_notebook_enhance_cd),
                                            tint = if (page.autoEnhance) EmeraldGreen else TextMuted
                                        )
                                    }
                                    IconButton(
                                        onClick = { pages = pages.filterNot { it.id == page.id } },
                                        modifier = Modifier.minimumInteractiveComponentSize()
                                    ) {
                                        Icon(Icons.Default.Delete, contentDescription = stringResource(R.string.hw_notebook_delete_page_cd), tint = RubyRed)
                                    }
                                }
                            }

                            if (page.isProcessing) {
                                Box(modifier = Modifier.fillMaxWidth().height(160.dp), contentAlignment = Alignment.Center) {
                                    CircularProgressIndicator(color = CyanAccent)
                                }
                            } else if (page.displayBitmap != null) {
                                Image(
                                    bitmap = page.displayBitmap.asImageBitmap(),
                                    contentDescription = stringResource(R.string.hw_notebook_preview_cd, idx + 1),
                                    contentScale = ContentScale.Fit,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(max = 260.dp)
                                        .clip(RoundedCornerShape(10.dp))
                                        .border(1.dp, GlassBorderSubtle, RoundedCornerShape(10.dp))
                                )
                            }
                        }
                    }
                }
            }
        }

        // Bottom submit bar
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(MidnightSurface)
                .navigationBarsPadding()
                .padding(16.dp)
        ) {
            val readyPages = pages.mapNotNull { it.processedResult?.file }
            GlassButton(
                text = if (isUploading) stringResource(R.string.hw_notebook_uploading_btn, pages.size) else stringResource(R.string.hw_notebook_submit_btn, pages.size),
                color = EmeraldGreen,
                textColor = TextOnAccent,
                enabled = !isUploading && readyPages.isNotEmpty() && pages.none { it.isProcessing },
                onClick = {
                    if (studentId.isBlank()) {
                        uploadError = context.getString(R.string.hw_notebook_no_account_err)
                        return@GlassButton
                    }
                    isUploading = true
                    uploadError = null
                    scope.launch {
                        val submitRes = viewModel.homeworkV2Repository.submitHandwrittenNotebookFromLocalFiles(
                            homeworkId = homework.id,
                            studentId = studentId,
                            localFilePaths = readyPages.map { it.absolutePath },
                            studentNote = studentNote,
                            existingIdempotencyKey = submissionIdempotencyKey
                        )
                        isUploading = false
                        submitRes.onSuccess {
                            pages.forEach { p -> ImageProcessingUtils.deleteDraftSource(context, p.uri) }
                            receipt = it
                        }.onFailure { err ->
                            uploadError = err.message ?: context.getString(R.string.hw_notebook_submit_fail_err)
                        }
                    }
                },
                modifier = Modifier.fillMaxWidth().testTag("notebook_submit_final_btn")
            )
        }
    }
}
