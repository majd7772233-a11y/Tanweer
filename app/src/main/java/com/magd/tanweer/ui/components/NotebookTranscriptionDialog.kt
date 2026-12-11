package com.magd.tanweer.ui.components

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.animation.*
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import com.magd.tanweer.R
import com.magd.tanweer.data.model.ContentItem
import com.magd.tanweer.ui.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.net.URL

/**
 * Smart Notebook Transcription Mode (وضع نقل الدرس للدفتر)
 * Allows students who missed a lesson or need to catch up on their notebooks to:
 * 1. View high-resolution board/chalkboard captures with contrast enhancement.
 * 2. Zoom & inspect handwritten blackboard text clearly.
 * 3. Track page-by-page transcription progress ("تم نقل هذه الصفحة للدفتر").
 * 4. Cache photos locally on the device for completely offline study.
 * 5. Quick-copy key notes and lesson metadata.
 */
@Composable
fun NotebookTranscriptionDialog(
    content: ContentItem,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val mediaList = content.media
    var currentPageIndex by remember { mutableIntStateOf(0) }
    val currentMedia = mediaList.getOrNull(currentPageIndex)

    // Zoom and pan state
    var scale by remember { mutableFloatStateOf(1f) }
    var offsetX by remember { mutableFloatStateOf(0f) }
    var offsetY by remember { mutableFloatStateOf(0f) }
    val transformState = rememberTransformableState { zoomChange, offsetChange, _ ->
        scale = (scale * zoomChange).coerceIn(1f, 4f)
        if (scale > 1f) {
            offsetX += offsetChange.x
            offsetY += offsetChange.y
        } else {
            offsetX = 0f
            offsetY = 0f
        }
    }

    // Reset zoom on page change
    LaunchedEffect(currentPageIndex) {
        scale = 1f
        offsetX = 0f
        offsetY = 0f
    }

    // Load persistent notebook record for this lesson
    val initialRecord = remember(content.id) {
        com.magd.tanweer.util.StudentNotebookManager.getLessonRecord(context, content.id)
    }

    // Transcription completion tracking (persisted to device storage)
    val completedPages = remember(content.id) {
        mutableStateMapOf<Int, Boolean>().apply {
            initialRecord?.completedPages?.forEach { put(it, true) }
        }
    }
    val isCurrentPageCompleted = completedPages[currentPageIndex] == true

    // Contrast enhancement mode (Normal vs High Contrast for blackboard readability)
    var isHighContrast by remember { mutableStateOf(false) }

    // Offline caching state
    var isSavingOffline by remember { mutableStateOf(false) }
    var isDownloadingAll by remember { mutableStateOf(false) }
    var isLoadingCurrentPage by remember(content.id) { mutableStateOf(false) }
    var currentPageLoadError by remember(content.id) { mutableStateOf<String?>(null) }
    var refreshLocalTrigger by remember { mutableIntStateOf(0) }

    val localBoardFile = remember(content.id, currentPageIndex, refreshLocalTrigger) {
        File(com.magd.tanweer.util.StudentNotebookManager.getOfflineDir(context), "board_${content.id}_${currentPageIndex}.jpg")
    }
    val isLocallySaved = localBoardFile.exists() && localBoardFile.length() > 0

    // Fetch only the visible page using the authenticated media endpoint.
    LaunchedEffect(content.id, currentPageIndex, refreshLocalTrigger, isDownloadingAll) {
        if (currentMedia == null) return@LaunchedEffect
        if (isLocallySaved) {
            currentPageLoadError = null
            return@LaunchedEffect
        }
        if (isDownloadingAll) return@LaunchedEffect

        isLoadingCurrentPage = true
        currentPageLoadError = null
        val result = com.magd.tanweer.util.StudentNotebookManager.cacheLessonPageLocally(
            context = context,
            content = content,
            pageIndex = currentPageIndex
        )
        result.fold(
            onSuccess = { refreshLocalTrigger++ },
            onFailure = { error ->
                currentPageLoadError = error.message ?: context.getString(R.string.notebook_download_page_failed)
            }
        )
        isLoadingCurrentPage = false
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(MidnightBackground.copy(alpha = 0.96f))
                .padding(12.dp)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .clip(RoundedCornerShape(20.dp))
                    .background(MidnightSurface)
                    .border(1.dp, GlassBorderSubtle, RoundedCornerShape(20.dp))
                    .padding(14.dp)
            ) {
                // Header Bar
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(stringResource(R.string.notebook_mode_title), fontSize = tanweerTextSize(16f), fontWeight = FontWeight.Black, color = CyanAccent)
                            GlassPill(
                                text = if (isLocallySaved) stringResource(R.string.notebook_saved_local_pill) else stringResource(R.string.notebook_cloud_pill),
                                color = if (isLocallySaved) EmeraldGreen else WarmAmber,
                                bgColor = if (isLocallySaved) EmeraldGreen.copy(alpha = 0.2f) else WarmAmber.copy(alpha = 0.2f)
                            )
                        }
                        Text(
                            text = "${content.subjectName} • ${content.title} (${content.studyDate})",
                            fontSize = tanweerTextSize(11f),
                            color = TextSecondary,
                            maxLines = 2,
                            softWrap = true
                        )
                    }

                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier
                            .size(36.dp)
                            .clip(CircleShape)
                            .background(GlassSurface)
                    ) {
                        Icon(Icons.Default.Close, contentDescription = stringResource(R.string.notebook_close_cd), tint = TextPrimary)
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                // Board Viewer Area
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(Color.Black)
                        .border(1.dp, GlassBorder, RoundedCornerShape(14.dp))
                        .transformable(state = transformState),
                    contentAlignment = Alignment.Center
                ) {
                    if (currentMedia != null) {
                        val colorFilter = if (isHighContrast) {
                            // High contrast color matrix for blackboard chalk legibility
                            ColorFilter.colorMatrix(
                                ColorMatrix(
                                    floatArrayOf(
                                        1.5f, 0f, 0f, 0f, -30f,
                                        0f, 1.5f, 0f, 0f, -30f,
                                        0f, 0f, 1.5f, 0f, -30f,
                                        0f, 0f, 0f, 1f, 0f
                                    )
                                )
                            )
                        } else null

                        if (isLocallySaved) {
                            AsyncImage(
                                model = localBoardFile,
                                contentDescription = stringResource(R.string.notebook_board_image_cd, currentPageIndex + 1),
                                modifier = Modifier
                                    .fillMaxSize()
                                    .graphicsLayer(
                                        scaleX = scale,
                                        scaleY = scale,
                                        translationX = offsetX,
                                        translationY = offsetY
                                    ),
                                contentScale = ContentScale.Fit,
                                colorFilter = colorFilter
                            )
                        } else {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                if (isLoadingCurrentPage || isDownloadingAll) {
                                    CircularProgressIndicator(color = CyanAccent, strokeWidth = 2.dp)
                                    Text(stringResource(R.string.notebook_downloading_page), fontSize = tanweerTextSize(12f), color = TextSecondary)
                                } else {
                                    Text(
                                        currentPageLoadError ?: stringResource(R.string.notebook_not_saved_yet),
                                        fontSize = tanweerTextSize(12f),
                                        color = TextSecondary,
                                        textAlign = TextAlign.Center
                                    )
                                    TextButton(onClick = { refreshLocalTrigger++ }) {
                                        Text(stringResource(R.string.notebook_retry_download), color = CyanAccent)
                                    }
                                }
                            }
                        }
                    } else {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center
                        ) {
                            Text(stringResource(R.string.notebook_no_boards), fontSize = tanweerTextSize(14f), color = TextSecondary)
                            Text(stringResource(R.string.notebook_copy_summary_hint), fontSize = tanweerTextSize(11f), color = TextSecondary)
                        }
                    }

                    // Floating Controls on Viewer
                    Row(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(8.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        // Save directly to Gallery
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(GlassSurface.copy(alpha = 0.85f))
                                .clickable {
                                    val sourcePath = if (localBoardFile.exists() && localBoardFile.length() > 0) {
                                        localBoardFile.absolutePath
                                    } else {
                                        currentMedia?.url
                                    }
                                    if (sourcePath.isNullOrBlank()) {
                                        Toast.makeText(context, context.getString(R.string.notebook_no_board_to_save), Toast.LENGTH_SHORT).show()
                                        return@clickable
                                    }
                                    scope.launch {
                                        val saveResult = com.magd.tanweer.util.StudentNotebookManager.saveImageToGallery(
                                            context = context,
                                            imageSource = sourcePath,
                                            title = content.title,
                                            pageIndex = currentPageIndex,
                                            groupId = content.groupId
                                        )
                                        saveResult.fold(
                                            onSuccess = {
                                                Toast.makeText(context, context.getString(R.string.notebook_saved_gallery_success), Toast.LENGTH_LONG).show()
                                            },
                                            onFailure = { err ->
                                                Toast.makeText(context, context.getString(R.string.notebook_save_gallery_failed, err.localizedMessage ?: ""), Toast.LENGTH_SHORT).show()
                                            }
                                        )
                                    }
                                }
                                .padding(horizontal = 8.dp, vertical = 5.dp)
                        ) {
                            Text(stringResource(R.string.notebook_save_gallery_btn), fontSize = tanweerTextSize(10f), color = TextPrimary, fontWeight = FontWeight.Bold)
                        }

                        // High Contrast Toggle
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (isHighContrast) CyanAccent else GlassSurface.copy(alpha = 0.8f))
                                .clickable { isHighContrast = !isHighContrast }
                                .padding(horizontal = 8.dp, vertical = 5.dp)
                        ) {
                            Text(
                                text = if (isHighContrast) stringResource(R.string.notebook_contrast_high) else stringResource(R.string.notebook_contrast_normal),
                                fontSize = tanweerTextSize(10f),
                                fontWeight = FontWeight.Bold,
                                color = if (isHighContrast) TextOnAccent else TextPrimary
                            )
                        }

                        // Reset Zoom Button
                        if (scale > 1f) {
                            Box(
                                modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(GlassSurface.copy(alpha = 0.8f))
                                .clickable {
                                    scale = 1f
                                    offsetX = 0f
                                    offsetY = 0f
                                }
                                .padding(horizontal = 8.dp, vertical = 5.dp)
                            ) {
                                Text(stringResource(R.string.notebook_reset_zoom), fontSize = tanweerTextSize(10f), color = TextPrimary)
                            }
                        }
                    }

                    // Page Badge
                    if (mediaList.isNotEmpty()) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.BottomStart)
                                .padding(10.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(MidnightSurface.copy(alpha = 0.85f))
                                .padding(horizontal = 10.dp, vertical = 5.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.notebook_board_counter, currentPageIndex + 1, mediaList.size),
                                fontSize = tanweerTextSize(11f),
                                fontWeight = FontWeight.Bold,
                                color = CyanAccent
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                // Notebook Catch-up Checklist & Progress
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(if (isCurrentPageCompleted) EmeraldGreen.copy(alpha = 0.15f) else GlassSurface)
                        .border(
                            1.dp,
                            if (isCurrentPageCompleted) EmeraldGreen.copy(alpha = 0.5f) else GlassBorderSubtle,
                            RoundedCornerShape(12.dp)
                        )
                        .clickable {
                            val nextState = !isCurrentPageCompleted
                            val saved = com.magd.tanweer.util.StudentNotebookManager.markPageCompleted(
                                context, content, currentPageIndex, nextState
                            )
                            if (saved) {
                                completedPages[currentPageIndex] = nextState
                                com.magd.tanweer.util.TanweerHapticManager.performHaptic(
                                    context,
                                    type = if (nextState) com.magd.tanweer.util.TanweerHapticManager.HapticType.SUCCESS
                                    else com.magd.tanweer.util.TanweerHapticManager.HapticType.CLICK
                                )
                                if (nextState) {
                                    val label = if (mediaList.isNotEmpty()) context.getString(R.string.notebook_board_label, currentPageIndex + 1) else context.getString(R.string.notebook_summary_label)
                                    Toast.makeText(context, context.getString(R.string.notebook_progress_saved_toast, label), Toast.LENGTH_SHORT).show()
                                }
                            } else {
                                Toast.makeText(context, context.getString(R.string.notebook_progress_save_error), Toast.LENGTH_LONG).show()
                            }
                        }
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Checkbox(
                            checked = isCurrentPageCompleted,
                            onCheckedChange = { checked ->
                                val saved = com.magd.tanweer.util.StudentNotebookManager.markPageCompleted(
                                    context, content, currentPageIndex, checked
                                )
                                if (saved) {
                                    completedPages[currentPageIndex] = checked
                                    com.magd.tanweer.util.TanweerHapticManager.performHaptic(
                                        context,
                                        type = if (checked) com.magd.tanweer.util.TanweerHapticManager.HapticType.SUCCESS
                                        else com.magd.tanweer.util.TanweerHapticManager.HapticType.CLICK
                                    )
                                } else {
                                    Toast.makeText(context, context.getString(R.string.notebook_progress_checkbox_error), Toast.LENGTH_LONG).show()
                                }
                            },
                            colors = CheckboxDefaults.colors(
                                checkedColor = EmeraldGreen,
                                uncheckedColor = TextSecondary
                            )
                        )
                        Column {
                            val statusTitle = if (mediaList.isNotEmpty()) {
                                if (isCurrentPageCompleted) stringResource(R.string.notebook_status_board_done) else stringResource(R.string.notebook_status_board_todo)
                            } else {
                                if (isCurrentPageCompleted) stringResource(R.string.notebook_status_summary_done) else stringResource(R.string.notebook_status_summary_todo)
                            }
                            Text(
                                text = statusTitle,
                                fontSize = tanweerTextSize(12f),
                                fontWeight = FontWeight.Bold,
                                color = if (isCurrentPageCompleted) EmeraldGreen else TextPrimary
                            )
                            val totalCompleted = completedPages.values.count { it }
                            val progressSubtitle = if (mediaList.isNotEmpty()) {
                                stringResource(R.string.notebook_progress_boards, totalCompleted, mediaList.size)
                            } else {
                                if (isCurrentPageCompleted) stringResource(R.string.notebook_progress_summary_done) else stringResource(R.string.notebook_progress_summary_todo)
                            }
                            Text(
                                text = progressSubtitle,
                                fontSize = tanweerTextSize(10f),
                                color = TextSecondary
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))

                // Bottom Action Tools: Offline caching, batch download, quick copy, and peer sharing
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    // Paging Buttons
                    if (mediaList.size > 1) {
                        IconButton(
                            onClick = {
                                if (currentPageIndex > 0) currentPageIndex--
                            },
                            enabled = currentPageIndex > 0,
                            modifier = Modifier
                                .size(36.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (currentPageIndex > 0) GlassSurface else MidnightBackground)
                        ) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.notebook_prev_cd), tint = if (currentPageIndex > 0) CyanAccent else TextSecondary)
                        }

                        IconButton(
                            onClick = {
                                if (currentPageIndex < mediaList.size - 1) currentPageIndex++
                            },
                            enabled = currentPageIndex < mediaList.size - 1,
                            modifier = Modifier
                                .size(36.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (currentPageIndex < mediaList.size - 1) GlassSurface else MidnightBackground)
                        ) {
                            Icon(Icons.Default.ArrowForward, contentDescription = stringResource(R.string.notebook_next_cd), tint = if (currentPageIndex < mediaList.size - 1) CyanAccent else TextSecondary)
                        }
                    }

                    // Download all boards locally for 100% offline access
                    if (mediaList.isNotEmpty()) {
                        GlassOutlinedButton(
                            text = if (isDownloadingAll) stringResource(R.string.notebook_downloading_all) else if (isLocallySaved) stringResource(R.string.notebook_downloaded_all) else stringResource(R.string.notebook_download_all_btn),
                            onClick = {
                                scope.launch {
                                    isDownloadingAll = true
                                    val res = com.magd.tanweer.util.StudentNotebookManager.cacheAllLessonPagesLocally(context, content)
                                    isDownloadingAll = false
                                    refreshLocalTrigger++
                                    res.fold(
                                        onSuccess = { cachingResult ->
                                            Toast.makeText(context, cachingResult.summaryMessage, Toast.LENGTH_LONG).show()
                                        },
                                        onFailure = { err ->
                                            val msg = err.message ?: context.getString(R.string.notebook_download_all_failed)
                                            Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                                        }
                                    )
                                }
                            },
                            modifier = Modifier.weight(1f)
                        )
                    }

                    // Share Lesson with Classmate
                    GlassButton(
                        text = stringResource(R.string.notebook_share_btn),
                        onClick = {
                            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            val clipText = buildString {
                                appendLine(context.getString(R.string.notebook_share_header))
                                appendLine(context.getString(R.string.notebook_share_subject, content.subjectName))
                                appendLine(context.getString(R.string.notebook_share_title, content.title))
                                appendLine(context.getString(R.string.notebook_share_date, content.studyDate))
                                appendLine(context.getString(R.string.notebook_share_boards_count, content.media.size))
                                if (!content.description.isNullOrBlank()) {
                                    appendLine()
                                    appendLine(context.getString(R.string.notebook_share_summary_heading))
                                    appendLine(content.description)
                                }
                                appendLine(context.getString(R.string.notebook_share_footer))
                            }
                            clipboard.setPrimaryClip(ClipData.newPlainText("Shared Tanweer Lesson", clipText))
                            Toast.makeText(context, context.getString(R.string.notebook_share_copied_toast), Toast.LENGTH_SHORT).show()
                        },
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
    }
}
