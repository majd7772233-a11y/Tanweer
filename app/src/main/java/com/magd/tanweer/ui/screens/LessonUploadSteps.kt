package com.magd.tanweer.ui.screens

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Collections
import androidx.compose.material.icons.filled.Contrast
import androidx.compose.material.icons.filled.Crop
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.automirrored.filled.RotateRight
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.magd.tanweer.R
import com.magd.tanweer.data.model.SubjectItem
import com.magd.tanweer.ui.components.GlassButton
import com.magd.tanweer.ui.components.GlassCard
import com.magd.tanweer.ui.components.GlassOutlinedButton
import com.magd.tanweer.ui.theme.CyanAccent
import com.magd.tanweer.ui.theme.CyanGlow
import com.magd.tanweer.ui.theme.EmeraldGreen
import com.magd.tanweer.ui.theme.GlassBorderSubtle
import com.magd.tanweer.ui.theme.GlassSurface
import com.magd.tanweer.ui.theme.MidnightBackground
import com.magd.tanweer.ui.theme.MidnightSurface
import com.magd.tanweer.ui.theme.RubyRed
import com.magd.tanweer.ui.theme.TextMuted
import com.magd.tanweer.ui.theme.TextPrimary
import com.magd.tanweer.ui.theme.TextSecondary

@Composable
internal fun LessonUploadWizardTopBar(step: Int, pageCount: Int, onClose: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxWidth().background(MidnightSurface).padding(horizontal = 14.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onClose) {
                Icon(Icons.Default.Close, contentDescription = stringResource(R.string.lesson_upload_save_exit), tint = TextPrimary)
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(stringResource(R.string.lesson_upload_title), color = CyanAccent, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                val stepLabel = listOf(
                    R.string.lesson_upload_step_subject,
                    R.string.lesson_upload_step_details,
                    R.string.lesson_upload_step_pages,
                    R.string.lesson_upload_step_review
                )[step.coerceIn(0, 3)]
                Text(
                    stringResource(R.string.lesson_upload_step_counter, step + 1, 4) + " • " + stringResource(stepLabel),
                    color = TextMuted,
                    fontSize = 12.sp
                )
            }
            if (pageCount > 0) Text(stringResource(R.string.lesson_upload_page_count, pageCount), color = CyanAccent, fontSize = 12.sp)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(5.dp), modifier = Modifier.fillMaxWidth()) {
            repeat(4) { index ->
                Box(
                    modifier = Modifier.weight(1f).height(4.dp).clip(CircleShape)
                        .background(if (index <= step) CyanAccent else GlassBorderSubtle)
                )
            }
        }
    }
}

@Composable
internal fun LessonUploadWizardBottomBar(
    step: Int,
    busy: Boolean,
    canContinue: Boolean,
    draftSaveFailed: Boolean,
    hasDraft: Boolean,
    onDeleteDraft: () -> Unit,
    onBack: () -> Unit,
    onContinue: () -> Unit,
    onPublish: () -> Unit
) {
    Column(
        modifier = Modifier.fillMaxWidth().background(MidnightSurface).padding(horizontal = 14.dp, vertical = 9.dp),
        verticalArrangement = Arrangement.spacedBy(7.dp)
    ) {
        if (draftSaveFailed) {
            Text(stringResource(R.string.lesson_upload_draft_save_failed), color = RubyRed, fontSize = 12.sp)
        } else if (hasDraft) {
            Text(stringResource(R.string.lesson_upload_saved_status), color = TextMuted, fontSize = 12.sp)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(9.dp), modifier = Modifier.fillMaxWidth()) {
            if (step > 0) {
                GlassOutlinedButton(
                    text = stringResource(R.string.lesson_upload_back),
                    onClick = onBack,
                    modifier = Modifier.weight(1f),
                    enabled = !busy
                )
            } else {
                GlassOutlinedButton(
                    text = stringResource(R.string.lesson_upload_delete_draft),
                    onClick = onDeleteDraft,
                    modifier = Modifier.weight(1f),
                    enabled = !busy && hasDraft
                )
            }
            if (step < 3) {
                GlassButton(
                    text = stringResource(R.string.lesson_upload_next),
                    onClick = onContinue,
                    modifier = Modifier.weight(1.35f),
                    enabled = canContinue && !busy
                )
            } else {
                GlassButton(
                    text = stringResource(if (busy) R.string.lesson_upload_publishing else R.string.lesson_upload_publish),
                    onClick = onPublish,
                    modifier = Modifier.weight(1.5f),
                    enabled = canContinue && !busy
                )
            }
        }
    }
}

@Composable
internal fun LessonUploadSubjectStep(
    subjects: List<SubjectItem>,
    selectedId: String,
    onSelect: (String) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        GlassCard(modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.lesson_upload_subject_label), color = TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.Bold)
            Text(stringResource(R.string.lesson_upload_subtitle), color = TextSecondary, fontSize = 12.sp, modifier = Modifier.padding(top = 5.dp))
        }
        GlassCard(modifier = Modifier.fillMaxWidth()) {
            if (subjects.isEmpty()) {
                Text(stringResource(R.string.lesson_upload_subject_required), color = TextSecondary, fontSize = 13.sp)
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                    subjects.chunked(2).forEach { pair ->
                        Row(horizontalArrangement = Arrangement.spacedBy(7.dp), modifier = Modifier.fillMaxWidth()) {
                            pair.forEach { subject ->
                                FilterChip(
                                    selected = selectedId == subject.id,
                                    onClick = { onSelect(subject.id) },
                                    label = { Text("${subject.icon} ${subject.name}", maxLines = 1) },
                                    modifier = Modifier.weight(1f)
                                )
                            }
                            if (pair.size == 1) Spacer(Modifier.weight(1f))
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun LessonUploadDetailsStep(
    title: String,
    onTitleChange: (String) -> Unit,
    description: String,
    onDescriptionChange: (String) -> Unit,
    date: String,
    onDateClick: () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        GlassCard(modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.lesson_upload_details_title), color = TextPrimary, fontSize = 16.sp, fontWeight = FontWeight.Bold)
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(stringResource(R.string.lesson_upload_date_label), color = TextMuted, fontSize = 12.sp)
                    Text(date, color = CyanAccent, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                }
                IconButton(onClick = onDateClick, modifier = Modifier.size(48.dp)) {
                    Icon(Icons.Default.CalendarMonth, contentDescription = stringResource(R.string.lesson_upload_change_date), tint = CyanAccent)
                }
            }
        }
        OutlinedTextField(
            value = title,
            onValueChange = onTitleChange,
            label = { Text(stringResource(R.string.lesson_upload_title_label)) },
            placeholder = { Text(stringResource(R.string.lesson_upload_title_hint)) },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            shape = RoundedCornerShape(14.dp)
        )
        OutlinedTextField(
            value = description,
            onValueChange = onDescriptionChange,
            label = { Text(stringResource(R.string.lesson_upload_description_label)) },
            placeholder = { Text(stringResource(R.string.lesson_upload_description_hint)) },
            modifier = Modifier.fillMaxWidth().heightIn(min = 116.dp),
            minLines = 3,
            shape = RoundedCornerShape(14.dp)
        )
    }
}
@Composable
internal fun LessonUploadPagesStep(
    pages: List<LessonScanPage>,
    autoEnhance: Boolean,
    onAutoEnhanceChange: (Boolean) -> Unit,
    onCamera: () -> Unit,
    onGallery: () -> Unit,
    onRotate: (LessonScanPage) -> Unit,
    onContrast: (LessonScanPage) -> Unit,
    onCrop: (LessonScanPage) -> Unit,
    onRetry: (LessonScanPage) -> Unit,
    onMove: (Int, Int) -> Unit,
    onRemove: (Int) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        GlassCard(modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.lesson_upload_pages_title), color = TextPrimary, fontSize = 16.sp, fontWeight = FontWeight.Bold)
            Text(stringResource(R.string.lesson_upload_pages_hint), color = TextSecondary, fontSize = 12.sp, lineHeight = 18.sp, modifier = Modifier.padding(top = 5.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 12.dp)) {
                Button(
                    onClick = onCamera,
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = CyanAccent, contentColor = MidnightBackground)
                ) {
                    Icon(Icons.Default.CameraAlt, contentDescription = null)
                    Text(stringResource(R.string.lesson_upload_camera), modifier = Modifier.padding(start = 5.dp), fontSize = 12.sp)
                }
                Button(
                    onClick = onGallery,
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = CyanGlow, contentColor = TextPrimary)
                ) {
                    Icon(Icons.Default.Collections, contentDescription = null)
                    Text(stringResource(R.string.lesson_upload_gallery), modifier = Modifier.padding(start = 5.dp), fontSize = 12.sp)
                }
            }
        }
        GlassCard(modifier = Modifier.fillMaxWidth()) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.lesson_upload_auto_enhance), color = TextPrimary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                Switch(checked = autoEnhance, onCheckedChange = onAutoEnhanceChange, enabled = pages.none { it.isProcessing })
            }
        }
        if (pages.isEmpty()) {
            GlassCard(modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.Default.Collections, contentDescription = null, tint = CyanAccent, modifier = Modifier.size(28.dp))
                Text(stringResource(R.string.lesson_upload_no_pages), color = TextSecondary, fontSize = 12.sp, lineHeight = 18.sp, modifier = Modifier.padding(top = 8.dp))
            }
        } else {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.lesson_upload_page_count, pages.size), color = CyanAccent, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                Spacer(Modifier.weight(1f))
                Text("${pages.count { it.processedResult != null && !it.isProcessing }} / ${pages.size}", color = TextMuted, fontSize = 12.sp)
            }
            LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                itemsIndexed(pages, key = { _, page -> page.id }) { index, page ->
                    LessonUploadPageCard(
                        page = page,
                        index = index,
                        total = pages.size,
                        onRotate = { onRotate(page) },
                        onContrast = { onContrast(page) },
                        onCrop = { onCrop(page) },
                        onRetry = { onRetry(page) },
                        onMoveUp = { onMove(index, -1) },
                        onMoveDown = { onMove(index, 1) },
                        onRemove = { onRemove(index) }
                    )
                }
            }
        }
    }
}

@Composable
private fun LessonUploadPageCard(
    page: LessonScanPage,
    index: Int,
    total: Int,
    onRotate: () -> Unit,
    onContrast: () -> Unit,
    onCrop: () -> Unit,
    onRetry: () -> Unit,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    onRemove: () -> Unit
) {
    GlassCard(
        modifier = Modifier.width(236.dp),
        backgroundColor = MidnightSurface,
        borderColor = if (page.isProcessing) CyanAccent.copy(alpha = 0.5f) else GlassBorderSubtle
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("${index + 1}", color = CyanAccent, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.weight(1f))
            IconButton(onClick = onRemove, enabled = !page.isProcessing, modifier = Modifier.size(44.dp)) {
                Icon(Icons.Default.DeleteOutline, contentDescription = stringResource(R.string.lesson_upload_remove_page), tint = RubyRed)
            }
        }
        Box(
            modifier = Modifier.fillMaxWidth().height(148.dp).clip(RoundedCornerShape(10.dp)).background(MidnightBackground),
            contentAlignment = Alignment.Center
        ) {
            when {
                page.isProcessing -> CircularProgressIndicator(color = CyanAccent, modifier = Modifier.size(28.dp), strokeWidth = 2.dp)
                page.displayBitmap != null -> Image(
                    bitmap = page.displayBitmap.asImageBitmap(),
                    contentDescription = stringResource(R.string.lesson_upload_page_count, index + 1),
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize()
                )
                else -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(stringResource(R.string.lesson_upload_page_failed), color = TextSecondary, fontSize = 12.sp, textAlign = TextAlign.Center)
                    TextButton(onClick = onRetry) {
                        Icon(Icons.Default.Refresh, contentDescription = null, tint = CyanAccent)
                        Text(stringResource(R.string.lesson_upload_retry))
                    }
                }
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onRotate, enabled = !page.isProcessing, modifier = Modifier.size(44.dp)) {
                Icon(Icons.AutoMirrored.Filled.RotateRight, contentDescription = stringResource(R.string.lesson_upload_rotate), tint = TextSecondary)
            }
            IconButton(onClick = onContrast, enabled = !page.isProcessing, modifier = Modifier.size(44.dp)) {
                Icon(Icons.Default.Contrast, contentDescription = stringResource(R.string.lesson_upload_contrast), tint = if (page.blackAndWhite) CyanAccent else TextSecondary)
            }
            IconButton(onClick = onCrop, enabled = !page.isProcessing, modifier = Modifier.size(44.dp)) {
                Icon(Icons.Default.Crop, contentDescription = stringResource(R.string.lesson_upload_crop), tint = if (page.cropInsetFraction > 0f) CyanAccent else TextSecondary)
            }
            IconButton(onClick = onMoveUp, enabled = !page.isProcessing && index > 0, modifier = Modifier.size(44.dp)) {
                Icon(Icons.Default.KeyboardArrowUp, contentDescription = stringResource(R.string.lesson_upload_move_up), tint = TextSecondary)
            }
            IconButton(onClick = onMoveDown, enabled = !page.isProcessing && index < total - 1, modifier = Modifier.size(44.dp)) {
                Icon(Icons.Default.KeyboardArrowDown, contentDescription = stringResource(R.string.lesson_upload_move_down), tint = TextSecondary)
            }
        }
    }
}
@Composable
internal fun LessonUploadReviewStep(
    title: String,
    description: String,
    subjectName: String,
    date: String,
    pages: List<LessonScanPage>,
    ready: Boolean
) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        GlassCard(modifier = Modifier.fillMaxWidth()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.CheckCircle, contentDescription = null, tint = EmeraldGreen, modifier = Modifier.size(24.dp))
                Text(stringResource(R.string.lesson_upload_review_title), color = TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(start = 8.dp))
            }
            Text(title, color = CyanAccent, fontSize = 18.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 12.dp))
            Text(stringResource(R.string.lesson_upload_review_subject, subjectName), color = TextSecondary, fontSize = 12.sp, modifier = Modifier.padding(top = 7.dp))
            Text(stringResource(R.string.lesson_upload_review_date, date), color = TextSecondary, fontSize = 12.sp, modifier = Modifier.padding(top = 5.dp))
            Text(stringResource(R.string.lesson_upload_review_pages, pages.size), color = TextSecondary, fontSize = 12.sp, modifier = Modifier.padding(top = 5.dp))
            if (description.isNotBlank()) {
                Text(description, color = TextMuted, fontSize = 12.sp, lineHeight = 18.sp, modifier = Modifier.padding(top = 10.dp))
            }
        }
        if (pages.isNotEmpty()) {
            GlassCard(modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.lesson_upload_pages_title), color = TextPrimary, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 8.dp)) {
                    itemsIndexed(pages, key = { _, page -> page.id }) { index, page ->
                        Box(
                            modifier = Modifier.width(96.dp).height(126.dp).clip(RoundedCornerShape(9.dp)).background(MidnightBackground),
                            contentAlignment = Alignment.Center
                        ) {
                            page.displayBitmap?.let {
                                Image(it.asImageBitmap(), contentDescription = stringResource(R.string.lesson_upload_page_count, index + 1), contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
                            }
                            Text("${index + 1}", color = Color.White, fontWeight = FontWeight.Bold, modifier = Modifier.align(Alignment.BottomEnd).padding(5.dp))
                        }
                    }
                }
            }
        }
        if (!ready) Text(stringResource(R.string.lesson_upload_wait_processing), color = RubyRed, fontSize = 12.sp)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LessonPageCropDialog(
    page: LessonScanPage,
    cropValue: Float,
    onCropChange: (Float) -> Unit,
    onApply: () -> Unit,
    onReset: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.lesson_upload_crop), color = TextPrimary) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(stringResource(R.string.lesson_upload_crop_description), color = TextSecondary, fontSize = 13.sp)
                Text(stringResource(R.string.lesson_upload_crop_amount, (cropValue * 100).toInt()), color = CyanAccent, fontWeight = FontWeight.SemiBold)
                Slider(value = cropValue, onValueChange = onCropChange, valueRange = 0f..0.28f)
                page.displayBitmap?.let { preview ->
                    Image(
                        bitmap = preview.asImageBitmap(),
                        contentDescription = stringResource(R.string.lesson_upload_crop),
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxWidth().heightIn(max = 180.dp).clip(RoundedCornerShape(12.dp))
                    )
                }
            }
        },
        confirmButton = { TextButton(onClick = onApply) { Text(stringResource(R.string.lesson_upload_apply)) } },
        dismissButton = {
            Row {
                TextButton(onClick = onReset) { Text(stringResource(R.string.lesson_upload_reset)) }
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.homework_study_date_cancel)) }
            }
        }
    )
}