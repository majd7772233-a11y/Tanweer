package com.magd.tanweer.ui.screens

import android.content.Context
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Send
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.magd.tanweer.BuildConfig
import com.magd.tanweer.R
import com.magd.tanweer.data.model.BugReportItem
import com.magd.tanweer.data.model.BugReportMetadata
import com.magd.tanweer.data.model.CreateBugReportRequest
import com.magd.tanweer.ui.TanweerViewModel
import com.magd.tanweer.ui.components.GlassCard
import com.magd.tanweer.ui.components.GlassPill
import com.magd.tanweer.ui.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

private data class BugCategoryOption(val id: String, val labelRes: Int)

private val bugCategories = listOf(
    BugCategoryOption("CRASH", R.string.bug_category_crash),
    BugCategoryOption("UI", R.string.bug_category_ui),
    BugCategoryOption("PERFORMANCE", R.string.bug_category_performance),
    BugCategoryOption("DATA_SYNC", R.string.bug_category_sync),
    BugCategoryOption("LOGIN", R.string.bug_category_login),
    BugCategoryOption("OTHER", R.string.bug_category_other)
)

@Composable
fun BugReportScreen(viewModel: TanweerViewModel) {
    val context = LocalContext.current
    val reports by viewModel.myBugReports.collectAsStateWithLifecycle()
    val isLoading by viewModel.isBugReportsLoading.collectAsStateWithLifecycle()
    val isSubmitting by viewModel.isBugReportSubmitting.collectAsStateWithLifecycle()
    val reportError by viewModel.bugReportsError.collectAsStateWithLifecycle()

    var category by rememberSaveable { mutableStateOf("UI") }
    var title by rememberSaveable { mutableStateOf("") }
    var description by rememberSaveable { mutableStateOf("") }
    var steps by rememberSaveable { mutableStateOf("") }
    var clientRequestId by rememberSaveable { mutableStateOf(UUID.randomUUID().toString()) }
    var selectedUri by remember { mutableStateOf<Uri?>(null) }
    var screenshotFile by remember { mutableStateOf<File?>(null) }
    var preparingImage by remember { mutableStateOf(false) }
    var imageError by remember { mutableStateOf<String?>(null) }
    var submitError by remember { mutableStateOf<String?>(null) }
    var categoryMenu by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    val imagePicker = rememberLauncherForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            selectedUri = uri
            screenshotFile?.delete()
            screenshotFile = null
            preparingImage = true
            imageError = null
            scope.launch {
                val copied = withContext(Dispatchers.IO) { copyBugScreenshotToCache(context, uri) }
                screenshotFile = copied.first
                imageError = copied.second
                preparingImage = false
            }
        }
    }

    LaunchedEffect(Unit) { viewModel.loadMyBugReports() }

    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        contentPadding = PaddingValues(top = 12.dp, bottom = 36.dp)
    ) {
        item {
            GlassCard(modifier = Modifier.fillMaxWidth(), backgroundColor = MidnightSurface) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        stringResource(R.string.bug_report_title),
                        color = TextPrimary,
                        fontWeight = FontWeight.Bold
                    )
                    Text(stringResource(R.string.bug_report_privacy_note), color = TextSecondary)

                    OutlinedButton(
                        onClick = { categoryMenu = true },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(stringResource(bugCategories.first { it.id == category }.labelRes))
                    }
                    DropdownMenu(expanded = categoryMenu, onDismissRequest = { categoryMenu = false }) {
                        bugCategories.forEach { option ->
                            DropdownMenuItem(
                                text = { Text(stringResource(option.labelRes)) },
                                onClick = {
                                    category = option.id
                                    categoryMenu = false
                                }
                            )
                        }
                    }

                    OutlinedTextField(
                        value = title,
                        onValueChange = { if (it.length <= 120) title = it },
                        label = { Text(stringResource(R.string.bug_report_subject)) },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        supportingText = { Text(title.length.toString() + "/120") }
                    )
                    OutlinedTextField(
                        value = description,
                        onValueChange = { if (it.length <= 4000) description = it },
                        label = { Text(stringResource(R.string.bug_report_description)) },
                        modifier = Modifier.fillMaxWidth(),
                        minLines = 4,
                        supportingText = { Text(description.length.toString() + "/4000") }
                    )
                    OutlinedTextField(
                        value = steps,
                        onValueChange = { if (it.length <= 2000) steps = it },
                        label = { Text(stringResource(R.string.bug_report_steps)) },
                        modifier = Modifier.fillMaxWidth(),
                        minLines = 2,
                        supportingText = { Text(steps.length.toString() + "/2000") }
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedButton(
                            onClick = {
                                imagePicker.launch(
                                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                                )
                            },
                            enabled = !preparingImage && !isSubmitting
                        ) {
                            Icon(Icons.Default.AttachFile, contentDescription = null)
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(R.string.bug_report_add_image))
                        }
                        if (selectedUri != null) {
                            TextButton(
                                onClick = {
                                    screenshotFile?.delete()
                                    screenshotFile = null
                                    selectedUri = null
                                    imageError = null
                                },
                                enabled = !preparingImage && !isSubmitting
                            ) {
                                Icon(Icons.Default.Delete, contentDescription = null)
                                Text(stringResource(R.string.bug_report_remove_image))
                            }
                        }
                    }

                    if (preparingImage) {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                        Text(stringResource(R.string.bug_report_preparing_image), color = TextSecondary)
                    }
                    imageError?.let { Text(it, color = RubyRed) }
                    screenshotFile?.let { file ->
                        AsyncImage(
                            model = file,
                            contentDescription = stringResource(R.string.bug_report_image_preview),
                            modifier = Modifier.fillMaxWidth().height(180.dp).clip(RoundedCornerShape(12.dp))
                        )
                        Text(
                            stringResource(R.string.bug_report_image_ready, file.length() / 1024),
                            color = TextMuted
                        )
                    }
                    reportError?.let { Text(it, color = RubyRed) }
                    submitError?.let { Text(it, color = RubyRed) }

                    Button(
                        onClick = {
                            val cleanTitle = title.trim()
                            val cleanDescription = description.trim()
                            if (cleanTitle.length < 5 || cleanDescription.length < 15) {
                                submitError = context.getString(R.string.bug_report_validation_error)
                                return@Button
                            }
                            if (preparingImage || (selectedUri != null && screenshotFile == null)) {
                                submitError = context.getString(R.string.bug_report_image_not_ready)
                                return@Button
                            }

                            val metadata = BugReportMetadata(
                                appVersion = BuildConfig.VERSION_NAME,
                                buildNumber = BuildConfig.VERSION_CODE.toString(),
                                manufacturer = Build.MANUFACTURER.take(50),
                                model = Build.MODEL.take(80),
                                androidVersion = Build.VERSION.RELEASE.orEmpty().take(30),
                                locale = Locale.getDefault().toLanguageTag().take(20),
                                screenName = "BugReport",
                                occurredAt = System.currentTimeMillis()
                            )
                            val request = CreateBugReportRequest(
                                clientRequestId = clientRequestId,
                                category = category,
                                title = cleanTitle,
                                description = cleanDescription,
                                reproductionSteps = steps.trim().takeIf { it.isNotBlank() },
                                metadata = metadata
                            )
                            submitError = null
                            viewModel.submitBugReport(request, screenshotFile) { success, message ->
                                android.widget.Toast.makeText(
                                    context,
                                    message,
                                    android.widget.Toast.LENGTH_LONG
                                ).show()
                                if (success) {
                                    title = ""
                                    description = ""
                                    steps = ""
                                    screenshotFile?.delete()
                                    screenshotFile = null
                                    selectedUri = null
                                    clientRequestId = UUID.randomUUID().toString()
                                    submitError = null
                                } else {
                                    submitError = message
                                }
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                        enabled = !isSubmitting && !preparingImage &&
                            title.trim().length >= 5 && description.trim().length >= 15
                    ) {
                        if (isSubmitting) {
                            CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                        } else {
                            Icon(Icons.Default.Send, contentDescription = null)
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.bug_report_submit))
                        }
                    }
                }
            }
        }

        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    stringResource(R.string.bug_report_my_reports),
                    color = TextPrimary,
                    fontWeight = FontWeight.Bold
                )
                TextButton(onClick = { viewModel.loadMyBugReports() }, enabled = !isLoading) {
                    Icon(Icons.Default.Refresh, contentDescription = null)
                    Text(stringResource(R.string.common_refresh))
                }
            }
        }
        if (isLoading && reports.isEmpty()) {
            item { CircularProgressIndicator(Modifier.fillMaxWidth().padding(24.dp), color = CyanAccent) }
        } else if (reports.isEmpty()) {
            item {
                GlassCard(modifier = Modifier.fillMaxWidth(), backgroundColor = GlassSurface) {
                    Text(
                        stringResource(R.string.bug_report_empty),
                        color = TextMuted,
                        modifier = Modifier.fillMaxWidth().padding(16.dp)
                    )
                }
            }
        } else {
            items(reports, key = { it.id }) { report -> BugReportHistoryCard(report) }
        }
    }
}

@Composable
private fun BugReportHistoryCard(report: BugReportItem) {
    val status = when (report.status) {
        "NEW" -> stringResource(R.string.bug_status_new)
        "TRIAGED" -> stringResource(R.string.bug_status_triaged)
        "INVESTIGATING" -> stringResource(R.string.bug_status_investigating)
        "NEEDS_INFO" -> stringResource(R.string.bug_status_needs_info)
        "FIXED" -> stringResource(R.string.bug_status_fixed)
        "VERIFIED" -> stringResource(R.string.bug_status_verified)
        "CLOSED" -> stringResource(R.string.bug_status_closed)
        "DUPLICATE" -> stringResource(R.string.bug_status_duplicate)
        else -> report.status
    }
    val color = when (report.status) {
        "FIXED", "VERIFIED", "CLOSED" -> EmeraldGreen
        "NEEDS_INFO" -> WarmAmber
        else -> CyanAccent
    }
    GlassCard(modifier = Modifier.fillMaxWidth(), backgroundColor = GlassSurface) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(report.title, color = TextPrimary, fontWeight = FontWeight.Bold)
                GlassPill(text = status, color = color, bgColor = color.copy(alpha = 0.15f))
            }
            Text(report.description, color = TextSecondary, maxLines = 4)
            if (report.attachments.isNotEmpty()) {
                Text(
                    stringResource(R.string.bug_report_image_count, report.attachments.size),
                    color = TextMuted
                )
            }
            Text(
                DateFormat.getDateTimeInstance(
                    DateFormat.MEDIUM, DateFormat.SHORT, Locale.getDefault()
                ).format(Date(report.createdAt)),
                color = TextMuted
            )
        }
    }
}

private fun copyBugScreenshotToCache(context: Context, uri: Uri): Pair<File?, String?> {
    val mime = context.contentResolver.getType(uri).orEmpty()
    if (!mime.startsWith("image/")) {
        return null to context.getString(R.string.bug_report_image_type_error)
    }
    val extension = when (mime.lowercase()) {
        "image/png" -> ".png"
        "image/webp" -> ".webp"
        else -> ".jpg"
    }
    val file = File(context.cacheDir, "bug-report-" + UUID.randomUUID() + extension)
    return try {
        val source = context.contentResolver.openInputStream(uri)
            ?: return null to context.getString(R.string.bug_report_image_read_error)
        source.use { input ->
            FileOutputStream(file).use { output ->
                val buffer = ByteArray(8192)
                var total = 0L
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    total += read
                    if (total > 1_800_000L) {
                        file.delete()
                        return null to context.getString(R.string.bug_report_image_size_error)
                    }
                    output.write(buffer, 0, read)
                }
            }
        }
        file to null
    } catch (_: Exception) {
        file.delete()
        null to context.getString(R.string.bug_report_image_read_error)
    }
}
