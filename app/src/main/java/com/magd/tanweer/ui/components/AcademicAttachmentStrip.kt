package com.magd.tanweer.ui.components

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.OpenInNew
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import coil.compose.AsyncImage
import com.magd.tanweer.R
import com.magd.tanweer.data.remote.NetworkModule
import com.magd.tanweer.ui.theme.CyanAccent
import com.magd.tanweer.ui.theme.GlassBorder
import com.magd.tanweer.ui.theme.GlassSurface
import com.magd.tanweer.ui.theme.MidnightSurface
import com.magd.tanweer.ui.theme.TextMuted
import com.magd.tanweer.ui.theme.TextPrimary
import com.magd.tanweer.ui.theme.TextSecondary
import com.magd.tanweer.ui.theme.WarmAmber
import com.magd.tanweer.util.AcademicAttachmentItem
import com.magd.tanweer.util.AcademicAttachmentKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import kotlin.math.min

private const val MAX_ATTACHMENT_BYTES = 30L * 1024L * 1024L

private data class DownloadedAttachmentResult(
    val file: File,
    val viewReceipt: String? = null
)

/** Horizontal, scrollable attachment rail. No item is downloaded until it is opened. */
@Composable
internal fun AcademicAttachmentStrip(
    attachments: List<AcademicAttachmentItem>,
    modifier: Modifier = Modifier,
    lessonContentId: String? = null,
    onAttachmentOpened: ((AcademicAttachmentItem) -> Unit)? = null,
    onAttachmentOpenedWithReceipt: ((AcademicAttachmentItem, String?) -> Unit)? = null
) {
    if (attachments.isEmpty()) return
    var selected by remember(attachments) { mutableStateOf<AcademicAttachmentItem?>(null) }

    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            text = stringResource(R.string.academic_attachments_heading, attachments.size),
            color = TextSecondary,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.Bold
        )
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(attachments, key = { it.id }) { attachment ->
                AttachmentTile(attachment = attachment, onClick = { selected = attachment })
            }
        }
    }

    selected?.let { attachment ->
        AcademicAttachmentViewerDialog(
            attachment = attachment,
            lessonContentId = lessonContentId,
            onDismiss = { selected = null },
            onOpened = { receipt ->
                onAttachmentOpened?.invoke(attachment)
                onAttachmentOpenedWithReceipt?.invoke(attachment, receipt)
            }
        )
    }
}

@Composable
private fun AttachmentTile(
    attachment: AcademicAttachmentItem,
    onClick: () -> Unit
) {
    val fallbackName = when (attachment.kind) {
        AcademicAttachmentKind.IMAGE -> stringResource(R.string.academic_attachment_image)
        AcademicAttachmentKind.PDF -> stringResource(R.string.academic_attachment_pdf)
        else -> stringResource(R.string.academic_attachment_file)
    }
    Surface(
        modifier = Modifier
            .width(104.dp)
            .clip(RoundedCornerShape(12.dp))
            .border(1.dp, GlassBorder, RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .semantics { contentDescription = attachment.displayName.ifBlank { fallbackName } },
        color = GlassSurface,
        shape = RoundedCornerShape(12.dp)
    ) {
        Column(
            modifier = Modifier.padding(7.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(68.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(MidnightSurface),
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(
                        Icons.Default.AttachFile,
                        contentDescription = null,
                        tint = CyanAccent,
                        modifier = Modifier.size(25.dp)
                    )
                    Text(
                        text = attachment.displayName.substringAfterLast('.', if (attachment.kind == AcademicAttachmentKind.IMAGE) "IMAGE" else "FILE").uppercase().take(5),
                        color = CyanAccent,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
            Text(
                text = attachment.displayName.ifBlank { fallbackName },
                color = TextPrimary,
                style = MaterialTheme.typography.labelSmall,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun AcademicAttachmentViewerDialog(
    attachment: AcademicAttachmentItem,
    lessonContentId: String? = null,
    onDismiss: () -> Unit,
    onOpened: (String?) -> Unit = {}
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var downloadedFile by remember(attachment.id) { mutableStateOf<File?>(null) }
    var downloadError by remember(attachment.id) { mutableStateOf<String?>(null) }
    var isDownloading by remember(attachment.id) { mutableStateOf(false) }
    var retryIndex by remember(attachment.id) { mutableIntStateOf(0) }
    var notifiedOpened by remember(attachment.id) { mutableStateOf(false) }

    val createDocument = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument(attachment.mimeType.ifBlank { "*/*" })
    ) { destination ->
        val source = downloadedFile
        if (destination != null && source != null) {
            scope.launch {
                runCatching {
                    withContext(Dispatchers.IO) {
                        context.contentResolver.openOutputStream(destination)?.use { output ->
                            source.inputStream().use { input -> input.copyTo(output) }
                        } ?: throw IOException("Unable to open destination")
                    }
                }.onSuccess {
                    Toast.makeText(context, R.string.academic_attachment_saved, Toast.LENGTH_SHORT).show()
                }.onFailure {
                    Toast.makeText(context, R.string.academic_attachment_save_failed, Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    LaunchedEffect(attachment.id, retryIndex, attachment.kind, lessonContentId) {
        if (downloadedFile == null) {
            isDownloading = true
            downloadError = null
            runCatching { downloadAttachment(context, attachment, lessonContentId) }
                .onSuccess { result ->
                    downloadedFile = result.file
                    if (!notifiedOpened) {
                        notifiedOpened = true
                        onOpened(result.viewReceipt)
                    }
                }
                .onFailure { downloadError = it.message ?: context.getString(R.string.academic_attachment_download_failed) }
            isDownloading = false
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = MidnightSurface
        ) {
            Column(
                modifier = Modifier.fillMaxSize().padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = attachment.displayName.ifBlank { stringResource(R.string.academic_attachment_file) },
                            color = TextPrimary,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(attachment.mimeType, color = TextMuted, style = MaterialTheme.typography.labelSmall)
                    }
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Default.Close, contentDescription = stringResource(R.string.academic_attachment_close), tint = TextPrimary)
                    }
                }
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(Color.Black),
                    contentAlignment = Alignment.Center
                ) {
                    when (attachment.kind) {
                        AcademicAttachmentKind.IMAGE -> {
                            if (isDownloading) {
                                CircularProgressIndicator(color = CyanAccent)
                            } else if (downloadedFile != null) {
                                AsyncImage(
                                    model = downloadedFile,
                                    contentDescription = attachment.displayName,
                                    modifier = Modifier.fillMaxSize(),
                                    contentScale = ContentScale.Fit
                                )
                            } else {
                                AttachmentDownloadError(downloadError, onRetry = { retryIndex++ })
                            }
                        }
                        AcademicAttachmentKind.PDF -> {
                            val file = downloadedFile
                            if (isDownloading) {
                                CircularProgressIndicator(color = CyanAccent)
                            } else if (file != null) {
                                PdfAttachmentPage(file)
                            } else {
                                AttachmentDownloadError(downloadError, onRetry = { retryIndex++ })
                            }
                        }
                        else -> {
                            if (isDownloading) {
                                CircularProgressIndicator(color = CyanAccent)
                            } else if (downloadedFile != null) {
                                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Icon(Icons.Default.AttachFile, contentDescription = null, tint = CyanAccent, modifier = Modifier.size(48.dp))
                                    Text(stringResource(R.string.academic_attachment_ready), color = TextPrimary)
                                }
                            } else {
                                AttachmentDownloadError(downloadError, onRetry = { retryIndex++ })
                            }
                        }
                    }
                }
                val file = downloadedFile
                if (file != null) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        if (attachment.kind != AcademicAttachmentKind.IMAGE && attachment.kind != AcademicAttachmentKind.PDF) {
                            TextButton(
                                onClick = { openDownloadedAttachment(context, file, attachment.mimeType) },
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(Icons.Default.OpenInNew, contentDescription = null)
                                Spacer(Modifier.width(6.dp))
                                Text(stringResource(R.string.academic_attachment_open_external))
                            }
                        }
                        TextButton(
                            onClick = { createDocument.launch(attachment.displayName.ifBlank { "attachment" }) },
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Default.Download, contentDescription = null)
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(R.string.academic_attachment_save))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AttachmentDownloadError(message: String?, onRetry: () -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Icon(Icons.Default.AttachFile, contentDescription = null, tint = WarmAmber, modifier = Modifier.size(36.dp))
        Text(message ?: stringResource(R.string.academic_attachment_download_failed), color = TextPrimary)
        TextButton(onClick = onRetry) { Text(stringResource(R.string.academic_attachment_retry)) }
    }
}

@Composable
private fun PdfAttachmentPage(file: File) {
    var pageIndex by remember(file.absolutePath) { mutableIntStateOf(0) }
    var rendered by remember(file.absolutePath) { mutableStateOf<RenderedPdfPage?>(null) }
    var renderError by remember(file.absolutePath) { mutableStateOf<String?>(null) }

    LaunchedEffect(file.absolutePath, pageIndex) {
        runCatching { withContext(Dispatchers.IO) { renderPdfPage(file, pageIndex) } }
            .onSuccess { rendered = it; renderError = null }
            .onFailure { renderError = it.message }
    }

    Column(modifier = Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            val page = rendered
            if (page != null) {
                Image(
                    bitmap = page.bitmap.asImageBitmap(),
                    contentDescription = null,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Fit
                )
            } else if (renderError != null) {
                Text(renderError.orEmpty(), color = TextPrimary)
            } else {
                CircularProgressIndicator(color = CyanAccent)
            }
        }
        rendered?.let { page ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { pageIndex = (pageIndex - 1).coerceAtLeast(0) }, enabled = pageIndex > 0) {
                    Text(stringResource(R.string.academic_attachment_previous_page))
                }
                Text(
                    text = stringResource(R.string.academic_attachment_page_counter, pageIndex + 1, page.pageCount),
                    color = TextSecondary
                )
                TextButton(
                    onClick = { pageIndex = (pageIndex + 1).coerceAtMost(page.pageCount - 1) },
                    enabled = pageIndex < page.pageCount - 1
                ) { Text(stringResource(R.string.academic_attachment_next_page)) }
            }
        }
    }
}

private data class RenderedPdfPage(val bitmap: Bitmap, val pageCount: Int)

private fun renderPdfPage(file: File, pageIndex: Int): RenderedPdfPage {
    val descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    try {
        val renderer = PdfRenderer(descriptor)
        try {
            if (renderer.pageCount <= 0) throw IOException("Empty PDF")
            val safeIndex = pageIndex.coerceIn(0, renderer.pageCount - 1)
            val page = renderer.openPage(safeIndex)
            try {
                val scale = min(1500f / page.width, 1900f / page.height).coerceAtMost(2f)
                val width = (page.width * scale).toInt().coerceAtLeast(1)
                val height = (page.height * scale).toInt().coerceAtLeast(1)
                val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                bitmap.eraseColor(android.graphics.Color.WHITE)
                page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                return RenderedPdfPage(bitmap, renderer.pageCount)
            } finally {
                page.close()
            }
        } finally {
            renderer.close()
        }
    } finally {
        descriptor.close()
    }
}

private fun appendContentIdQueryIfNeeded(rawUrl: String, lessonContentId: String?): String {
    val cleanContentId = lessonContentId?.trim()?.takeIf { it.isNotEmpty() } ?: return rawUrl
    if (!rawUrl.contains("/api/v1/media/", ignoreCase = true)) return rawUrl
    val parsed = runCatching { Uri.parse(rawUrl) }.getOrNull() ?: return rawUrl
    if (!parsed.getQueryParameter("contentId").isNullOrBlank()) return rawUrl
    return parsed.buildUpon().appendQueryParameter("contentId", cleanContentId).build().toString()
}

private suspend fun downloadAttachment(
    context: Context,
    attachment: AcademicAttachmentItem,
    lessonContentId: String? = null
): DownloadedAttachmentResult =
    withContext(Dispatchers.IO) {
        val directory = File(context.cacheDir, "academic_attachments").apply { mkdirs() }
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(attachment.uri.toByteArray(Charsets.UTF_8))
            .take(12).joinToString("") { "%02x".format(it) }
        val extension = attachment.displayName.substringAfterLast('.', "")
            .takeIf { it.matches(Regex("[A-Za-z0-9]{1,8}")) }
            ?: when (attachment.kind) {
                AcademicAttachmentKind.IMAGE -> "jpg"
                AcademicAttachmentKind.PDF -> "pdf"
                else -> "bin"
            }
        val target = File(directory, "$digest.$extension")
        val requiresFreshLessonReceipt = !lessonContentId.isNullOrBlank() &&
            attachment.requiresAuth &&
            attachment.uri.contains("/api/v1/media/", ignoreCase = true)
        if (!requiresFreshLessonReceipt && target.exists() && target.length() > 0L) {
            return@withContext DownloadedAttachmentResult(file = target, viewReceipt = null)
        }

        val temp = File(directory, "$digest.part")
        var capturedReceipt: String? = null
        try {
            val parsedUri = Uri.parse(attachment.uri)
            when (parsedUri.scheme?.lowercase()) {
                "file" -> {
                    val source = File(parsedUri.path ?: throw IOException(context.getString(R.string.academic_attachment_missing)))
                    if (!source.isFile) throw IOException(context.getString(R.string.academic_attachment_missing))
                    source.inputStream().use { input -> FileOutputStream(temp).use { output -> copyBounded(input, output, context) } }
                }
                "content" -> {
                    context.contentResolver.openInputStream(parsedUri)?.use { input ->
                        FileOutputStream(temp).use { output -> copyBounded(input, output, context) }
                    } ?: throw IOException(context.getString(R.string.academic_attachment_missing))
                }
                else -> {
                    val requestUrl = appendContentIdQueryIfNeeded(attachment.uri, lessonContentId)
                    val request = Request.Builder().url(requestUrl).get().build()
                    NetworkModule.okHttpClient.newCall(request).execute().use { response ->
                        if (!response.isSuccessful) throw IOException(
                            when (response.code) {
                                401 -> context.getString(R.string.academic_attachment_auth_required)
                                403 -> context.getString(R.string.academic_attachment_no_access)
                                404 -> context.getString(R.string.academic_attachment_missing)
                                else -> context.getString(R.string.academic_attachment_http_error, response.code)
                            }
                        )
                        capturedReceipt = response.header("X-Tanweer-Page-Receipt")?.trim()?.takeIf { it.isNotEmpty() }
                        val body = response.body ?: throw IOException(context.getString(R.string.academic_attachment_empty))
                        if (body.contentLength() > MAX_ATTACHMENT_BYTES) {
                            throw IOException(context.getString(R.string.academic_attachment_too_large))
                        }
                        body.byteStream().use { input -> FileOutputStream(temp).use { output -> copyBounded(input, output, context) } }
                    }
                }
            }
            if (temp.length() <= 0L) throw IOException(context.getString(R.string.academic_attachment_empty))
            if (attachment.kind == AcademicAttachmentKind.PDF) {
                val signature = ByteArray(5)
                FileInputStream(temp).use { input ->
                    if (input.read(signature) != 5 || String(signature, Charsets.US_ASCII) != "%PDF-") {
                        throw IOException(context.getString(R.string.academic_attachment_invalid_pdf))
                    }
                }
            }
            if (target.exists()) target.delete()
            if (!temp.renameTo(target)) throw IOException(context.getString(R.string.academic_attachment_cache_failed))
            DownloadedAttachmentResult(file = target, viewReceipt = capturedReceipt)
        } catch (error: Exception) {
            temp.delete()
            if (requiresFreshLessonReceipt && target.exists() && target.length() > 0L) {
                // Allow cached offline viewing if the network is unavailable, without forging a receipt.
                return@withContext DownloadedAttachmentResult(file = target, viewReceipt = null)
            }
            throw error
        }
    }

private fun copyBounded(input: InputStream, output: FileOutputStream, context: Context) {
    val buffer = ByteArray(16 * 1024)
    var total = 0L
    while (true) {
        val count = input.read(buffer)
        if (count < 0) break
        total += count
        if (total > MAX_ATTACHMENT_BYTES) {
            throw IOException(context.getString(R.string.academic_attachment_too_large))
        }
        output.write(buffer, 0, count)
    }
}

private fun openDownloadedAttachment(context: Context, file: File, mimeType: String) {
    runCatching {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, mimeType.ifBlank { "*/*" })
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(intent, context.getString(R.string.academic_attachment_open_external)))
    }.onFailure {
        Toast.makeText(context, R.string.academic_attachment_open_failed, Toast.LENGTH_LONG).show()
    }
}
