package com.magd.tanweer.ui.components

import android.Manifest
import android.content.pm.PackageManager
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.os.Build
import android.os.SystemClock
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cancel
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Send
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.magd.tanweer.R
import com.magd.tanweer.ui.theme.CyanAccent
import com.magd.tanweer.ui.theme.GlassBorderSubtle
import com.magd.tanweer.ui.theme.TextMuted
import com.magd.tanweer.ui.theme.TextPrimary
import com.magd.tanweer.ui.theme.TextSecondary
import kotlinx.coroutines.delay
import java.io.File
import java.util.UUID

private const val MAX_VOICE_BYTES = 1_800_000L
private const val MAX_VOICE_DURATION_MS = 120_000L

private fun formatVoiceDuration(durationMs: Long): String {
    val seconds = (durationMs.coerceAtLeast(0L) / 1000L).toInt()
    return "%d:%02d".format(seconds / 60, seconds % 60)
}

@Composable
private fun VoiceFilePlayback(file: File, durationMs: Long, modifier: Modifier = Modifier) {
    var playing by remember(file.absolutePath) { mutableStateOf(false) }
    var ready by remember(file.absolutePath) { mutableStateOf(false) }
    val player = remember(file.absolutePath) { MediaPlayer() }
    DisposableEffect(player, file.absolutePath) {
        player.setOnPreparedListener { ready = true }
        player.setOnCompletionListener {
            playing = false
            runCatching { it.seekTo(0) }
        }
        runCatching {
            player.setDataSource(file.absolutePath)
            player.prepareAsync()
        }.onFailure {
            ready = false
        }
        onDispose {
            runCatching { player.release() }
        }
    }
    Row(modifier = modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        IconButton(
            onClick = {
                if (!ready) return@IconButton
                if (playing) {
                    runCatching { player.pause() }
                    playing = false
                } else {
                    runCatching { player.start() }
                    playing = true
                }
            },
            enabled = ready
        ) {
            if (ready && playing) Icon(Icons.Default.Pause, contentDescription = stringResource(R.string.group_chat_voice_pause), tint = CyanAccent)
            else Icon(Icons.Default.PlayArrow, contentDescription = stringResource(R.string.group_chat_voice_play), tint = CyanAccent)
        }
        Text(formatVoiceDuration(durationMs), color = TextPrimary, fontWeight = FontWeight.SemiBold)
        if (!ready) CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp, color = CyanAccent)
    }
}

@Composable
fun GroupChatVoiceNotePlayer(
    attachmentId: String,
    durationMs: Long?,
    onDownload: ((ByteArray?) -> Unit) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var file by remember(attachmentId) { mutableStateOf<File?>(null) }
    var loading by remember(attachmentId) { mutableStateOf(false) }
    DisposableEffect(file) {
        onDispose { file?.delete() }
    }
    Surface(
        modifier = modifier,
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.34f),
        shape = RoundedCornerShape(14.dp),
        border = androidx.compose.foundation.BorderStroke(1.dp, GlassBorderSubtle)
    ) {
        Row(Modifier.padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            if (file == null) {
                IconButton(
                    enabled = !loading,
                    onClick = {
                        loading = true
                        onDownload { bytes ->
                            loading = false
                            if (bytes != null && bytes.isNotEmpty() && bytes.size <= MAX_VOICE_BYTES) {
                                runCatching {
                                    File.createTempFile("tanweer_voice_", ".m4a", context.cacheDir).also { it.writeBytes(bytes) }
                                }.onSuccess { file = it }
                            } else {
                                Toast.makeText(context, R.string.group_chat_voice_download_failed, Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                ) {
                    if (loading) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = CyanAccent)
                    else Icon(Icons.Default.CloudDownload, contentDescription = stringResource(R.string.group_chat_voice_download), tint = CyanAccent)
                }
            } else {
                VoiceFilePlayback(file!!, durationMs ?: 0L)
            }
            Column(Modifier.padding(end = 8.dp)) {
                Text(stringResource(R.string.group_chat_voice_note), color = TextPrimary, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.labelMedium)
                Text(formatVoiceDuration(durationMs ?: 0L), color = TextMuted, style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}

@Composable
fun GroupChatVoiceRecorder(
    enabled: Boolean,
    onSend: (ByteArray, Long) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var recorder by remember { mutableStateOf<MediaRecorder?>(null) }
    var activeFile by remember { mutableStateOf<File?>(null) }
    var previewFile by remember { mutableStateOf<File?>(null) }
    var isRecording by remember { mutableStateOf(false) }
    var startedAt by remember { mutableLongStateOf(0L) }
    var elapsedMs by remember { mutableLongStateOf(0L) }
    var recordedDurationMs by remember { mutableLongStateOf(0L) }
    var recorderLimitReached by remember { mutableStateOf(false) }

    fun finishRecording(keepRecording: Boolean) {
        val currentRecorder = recorder
        recorder = null
        val duration = if (startedAt > 0L) (SystemClock.elapsedRealtime() - startedAt).coerceIn(0L, MAX_VOICE_DURATION_MS) else elapsedMs
        try { currentRecorder?.stop() } catch (_: Exception) { }
        try { currentRecorder?.release() } catch (_: Exception) { }
        isRecording = false
        startedAt = 0L
        recorderLimitReached = false
        val completedFile = activeFile
        activeFile = null
        if (keepRecording && completedFile != null && completedFile.isFile && completedFile.length() in 1..MAX_VOICE_BYTES && duration >= 1_000L) {
            previewFile?.delete()
            previewFile = completedFile
            recordedDurationMs = duration
        } else {
            completedFile?.delete()
            if (keepRecording) Toast.makeText(context, R.string.group_chat_voice_too_large, Toast.LENGTH_SHORT).show()
        }
    }

    fun startRecording() {
        if (!enabled || isRecording) return
        val output = File(context.cacheDir, "group_voice_${UUID.randomUUID()}.m4a")
        val mediaRecorder = try {
            (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) MediaRecorder(context) else MediaRecorder()).apply {
                setAudioSource(MediaRecorder.AudioSource.MIC)
                setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                setAudioEncodingBitRate(64_000)
                setAudioSamplingRate(44_100)
                setMaxDuration(MAX_VOICE_DURATION_MS.toInt())
                setMaxFileSize(MAX_VOICE_BYTES - 64_000L)
                setOnInfoListener { _, what, _ ->
                    if (what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_DURATION_REACHED ||
                        what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_FILESIZE_REACHED
                    ) recorderLimitReached = true
                }
                setOutputFile(output.absolutePath)
                prepare()
                start()
            }
        } catch (_: Exception) {
            output.delete()
            Toast.makeText(context, R.string.group_chat_voice_record_failed, Toast.LENGTH_SHORT).show()
            return
        }
        previewFile?.delete()
        previewFile = null
        activeFile = output
        recorder = mediaRecorder
        startedAt = SystemClock.elapsedRealtime()
        elapsedMs = 0L
        isRecording = true
    }

    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) startRecording()
        else Toast.makeText(context, R.string.group_chat_voice_permission_required, Toast.LENGTH_LONG).show()
    }

    LaunchedEffect(isRecording, recorderLimitReached) {
        while (isRecording) {
            elapsedMs = (SystemClock.elapsedRealtime() - startedAt).coerceAtLeast(0L)
            if (elapsedMs >= MAX_VOICE_DURATION_MS || recorderLimitReached) {
                finishRecording(keepRecording = true)
                break
            }
            delay(250)
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            try { recorder?.stop() } catch (_: Exception) { }
            try { recorder?.release() } catch (_: Exception) { }
            recorder = null
            activeFile?.delete()
            previewFile?.delete()
        }
    }

    Row(modifier = modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        when {
            isRecording -> {
                Icon(Icons.Default.Mic, contentDescription = null, tint = MaterialTheme.colorScheme.error)
                Text(formatVoiceDuration(elapsedMs), color = TextPrimary, fontWeight = FontWeight.SemiBold)
                TextButton(onClick = { finishRecording(keepRecording = false) }) {
                    Icon(Icons.Default.Cancel, contentDescription = null)
                    Text(stringResource(R.string.group_chat_voice_cancel))
                }
                Button(onClick = { finishRecording(keepRecording = true) }, contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)) {
                    Icon(Icons.Default.Stop, contentDescription = null)
                    Text(stringResource(R.string.group_chat_voice_finish))
                }
            }
            previewFile != null -> {
                VoiceFilePlayback(previewFile!!, recordedDurationMs, Modifier.weight(1f))
                TextButton(onClick = {
                    previewFile?.delete()
                    previewFile = null
                    recordedDurationMs = 0L
                }) {
                    Icon(Icons.Default.Cancel, contentDescription = null)
                }
                Button(onClick = {
                    val file = previewFile ?: return@Button
                    val bytes = runCatching { file.readBytes() }.getOrNull()
                    if (bytes == null || bytes.isEmpty() || bytes.size > MAX_VOICE_BYTES) {
                        Toast.makeText(context, R.string.group_chat_voice_too_large, Toast.LENGTH_SHORT).show()
                    } else {
                        onSend(bytes, recordedDurationMs)
                        file.delete()
                        previewFile = null
                        recordedDurationMs = 0L
                    }
                }, contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)) {
                    Icon(Icons.Default.Send, contentDescription = null)
                    Text(stringResource(R.string.group_chat_voice_send))
                }
            }
            else -> {
                Text(stringResource(R.string.group_chat_voice_note), color = TextSecondary, style = MaterialTheme.typography.labelSmall, modifier = Modifier.weight(1f))
                FilledTonalButton(
                    enabled = enabled,
                    onClick = {
                        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                            startRecording()
                        } else permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                    },
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    Icon(Icons.Default.Mic, contentDescription = null)
                    Text(stringResource(R.string.group_chat_voice_record))
                }
            }
        }
    }
}