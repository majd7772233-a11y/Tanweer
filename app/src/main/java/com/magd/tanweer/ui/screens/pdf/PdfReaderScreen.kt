package com.magd.tanweer.ui.screens.pdf

import com.magd.tanweer.R

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.speech.tts.TextToSpeech
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import java.text.SimpleDateFormat
import java.util.Date
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.magd.tanweer.data.local.BookExtractedPageEntity
import com.magd.tanweer.data.local.DownloadedEditionFileEntity
import com.magd.tanweer.data.local.LEGACY_UNASSIGNED_USER_ID
import com.magd.tanweer.data.local.TanweerDatabase
import com.magd.tanweer.data.model.BookItem
import com.magd.tanweer.data.model.SchoolHierarchy
import com.magd.tanweer.data.pdf.PdfBookManager
import com.magd.tanweer.data.pdf.PdfDownloadState
import com.magd.tanweer.data.repository.TanweerRepository
import com.magd.tanweer.ui.components.*
import com.magd.tanweer.ui.theme.*
import com.magd.tanweer.util.FocusNoisePlayer
import com.magd.tanweer.util.PdfSpeechTextQuality
import com.magd.tanweer.util.ReadingStateCheckpoint
import com.magd.tanweer.util.ReadingStateCheckpointPolicy
import com.magd.tanweer.util.ReadingPageActivity
import com.magd.tanweer.util.ReadingPageActivityPolicy
import com.magd.tanweer.util.ReadingPageVisitSource
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.CancellationException
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import kotlin.math.cos
import kotlin.math.sin

data class PageBookmark(
    val id: String,
    val pageIndex: Int,
    val title: String,
    val timestamp: Long = System.currentTimeMillis()
)

data class PageStudyNote(
    val id: String,
    val pageIndex: Int,
    val noteText: String,
    val timestamp: Long = System.currentTimeMillis()
)

data class PageVocabulary(
    val id: String,
    val pageIndex: Int,
    val word: String,
    val meaning: String
)

enum class AudioReadMode {
    BOOK_TEXT, // قراءة نص الكتاب الفعلي المستخرج من PDF
    MY_NOTES   // قراءة ملاحظات ومفردات الطالب
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PdfReaderScreen(
    book: BookItem,
    initialPageIndex: Int? = null,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val lifecycleOwner = LocalLifecycleOwner.current
    val editionKey = book.editionId.ifBlank { book.id }
    val pdfManager = remember { PdfBookManager(context) }
    val db = remember { TanweerDatabase.getInstance(context) }
    val repository = remember { TanweerRepository(db) }
    val activeUser by remember(db) { db.userDao().getUser() }.collectAsStateWithLifecycle(initialValue = null)
    val activeUserId = activeUser?.id?.takeIf { it.isNotBlank() } ?: LEGACY_UNASSIGNED_USER_ID
    val readingStateSaveMutex = remember(activeUserId, editionKey) { Mutex() }

    val focusNoisePlayer = remember { FocusNoisePlayer() }

    DisposableEffect(focusNoisePlayer) {
        onDispose { focusNoisePlayer.stop() }
    }

    // Real Audio Reader State (TTS Assistant)
    var isAudioPlaying by remember { mutableStateOf(false) }
    var audioSpeed by remember { mutableFloatStateOf(1.0f) }
    var audioReadMode by remember { mutableStateOf(AudioReadMode.BOOK_TEXT) }
    var isExtractingAudioText by remember { mutableStateOf(false) }
    var activeSpeechRequestId by remember { mutableStateOf<String?>(null) }
    var activeSpeechFinalUtteranceId by remember { mutableStateOf<String?>(null) }

    // Study Stopwatch & Real Reading Time (Point 47.5)
    var sessionReadingSeconds by remember(activeUserId, editionKey) { mutableLongStateOf(0L) }
    var sessionHumanReadingSeconds by remember(activeUserId, editionKey) { mutableLongStateOf(0L) }
    var lifetimeStudySeconds by remember(activeUserId, editionKey) { mutableLongStateOf(0L) }
    var isTimerRunning by remember(activeUserId, editionKey) { mutableStateOf(false) }

    // Pomodoro (25m study / 5m break)
    var isPomodoroActive by remember { mutableStateOf(false) }
    var pomodoroSecondsLeft by remember { mutableIntStateOf(25 * 60) }
    var isPomodoroBreak by remember { mutableStateOf(false) }

    // Keep system bars visible and reserve their insets for reader content.
    val activity = context as? Activity
    DisposableEffect(activity) {
        val window = activity?.window
        if (window != null) {
            val insetsController = androidx.core.view.WindowCompat.getInsetsController(window, window.decorView)
            insetsController.systemBarsBehavior =
                androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_DEFAULT
            insetsController.show(androidx.core.view.WindowInsetsCompat.Type.systemBars())
        }
        onDispose {
            val window = activity?.window
            if (window != null) {
                androidx.core.view.WindowCompat.getInsetsController(window, window.decorView)
                    .show(androidx.core.view.WindowInsetsCompat.Type.systemBars())
            }
        }
    }

    // Real TextToSpeech Engine with Utterance Listener (Point 47.6)
    var ttsEngine by remember { mutableStateOf<TextToSpeech?>(null) }
    var isTtsReady by remember { mutableStateOf(false) }

    DisposableEffect(Unit) {
        var tts: TextToSpeech? = null
        try {
            tts = TextToSpeech(context) { status ->
                if (status == TextToSpeech.SUCCESS) {
                    val arabicResult = tts?.setLanguage(Locale("ar"))
                        ?: TextToSpeech.LANG_NOT_SUPPORTED
                    val languageReady = if (
                        arabicResult == TextToSpeech.LANG_MISSING_DATA ||
                        arabicResult == TextToSpeech.LANG_NOT_SUPPORTED
                    ) {
                        val fallbackResult = tts?.setLanguage(Locale.getDefault())
                            ?: TextToSpeech.LANG_NOT_SUPPORTED
                        fallbackResult >= TextToSpeech.LANG_AVAILABLE
                    } else {
                        arabicResult >= TextToSpeech.LANG_AVAILABLE
                    }
                    tts?.setOnUtteranceProgressListener(object : android.speech.tts.UtteranceProgressListener() {
                        override fun onStart(utteranceId: String?) {
                            coroutineScope.launch {
                                val requestId = activeSpeechRequestId
                                if (requestId != null && (utteranceId == requestId || utteranceId?.startsWith("${requestId}:") == true)) {
                                    isAudioPlaying = true
                                }
                            }
                        }

                        override fun onDone(utteranceId: String?) {
                            coroutineScope.launch {
                                if (utteranceId != null && utteranceId == activeSpeechFinalUtteranceId) {
                                    isAudioPlaying = false
                                    activeSpeechRequestId = null
                                    activeSpeechFinalUtteranceId = null
                                }
                            }
                        }

                        override fun onError(utteranceId: String?) {
                            coroutineScope.launch {
                                val requestId = activeSpeechRequestId
                                if (requestId != null && (utteranceId == requestId || utteranceId?.startsWith("${requestId}:") == true)) {
                                    tts?.stop()
                                    isAudioPlaying = false
                                    activeSpeechRequestId = null
                                    activeSpeechFinalUtteranceId = null
                                }
                            }
                        }

                        override fun onStop(utteranceId: String?, interrupted: Boolean) {
                            coroutineScope.launch {
                                val requestId = activeSpeechRequestId
                                if (requestId != null && (utteranceId == requestId || utteranceId?.startsWith("${requestId}:") == true)) {
                                    isAudioPlaying = false
                                    activeSpeechRequestId = null
                                    activeSpeechFinalUtteranceId = null
                                }
                            }
                        }
                    })
                    isTtsReady = languageReady
                    if (!languageReady) {
                        Toast.makeText(context, context.getString(R.string.pdf_tts_no_lang), Toast.LENGTH_LONG).show()
                    }
                }
            }
            ttsEngine = tts
        } catch (e: Exception) {
            android.util.Log.e("PdfReaderScreen", "TTS init error", e)
        }

        onDispose {
            try {
                tts?.stop()
                tts?.shutdown()
            } catch (_: Exception) {}
        }
    }

    // Download & Document State (isolated per account + edition)
    var downloadState by remember(activeUserId, editionKey) { mutableStateOf<PdfDownloadState>(PdfDownloadState.Idle) }
    var totalPages by remember(activeUserId, editionKey) { mutableIntStateOf(0) }
    var currentPageIndex by remember(activeUserId, editionKey) { mutableIntStateOf(initialPageIndex ?: 0) }
    var pageVisitSource by remember(activeUserId, editionKey) { mutableStateOf(ReadingPageVisitSource.HUMAN) }
    val latestPageVisitSource by rememberUpdatedState(pageVisitSource)

    // Rendered Bitmaps (isolated per account + edition)
    var currentPageBitmap by remember(activeUserId, editionKey) { mutableStateOf<Bitmap?>(null) }
    var nextPageBitmap by remember(activeUserId, editionKey) { mutableStateOf<Bitmap?>(null) }
    var prevPageBitmap by remember(activeUserId, editionKey) { mutableStateOf<Bitmap?>(null) }
    var isRenderingPage by remember(activeUserId, editionKey) { mutableStateOf(false) }

    // UI & Immersive Controls
    var isControlsVisible by remember { mutableStateOf(true) }
    var isThumbnailsDrawerOpen by remember { mutableStateOf(false) }
    var isSettingsSheetOpen by remember { mutableStateOf(false) }
    var isBookmarksSheetOpen by remember { mutableStateOf(false) }
    var isNotesSheetOpen by remember { mutableStateOf(false) }
    var isStudyToolsSheetOpen by remember { mutableStateOf(false) }
    var isVocabSheetOpen by remember { mutableStateOf(false) }
    var isJumpPageDialogOpen by remember { mutableStateOf(false) }
    var isBookInfoDialogOpen by remember { mutableStateOf(false) }
    var isTocDialogOpen by remember { mutableStateOf(false) }
    var isBookSearchDialogOpen by remember { mutableStateOf(false) }
    var bookSearchQuery by remember { mutableStateOf("") }
    var bookSearchResults by remember { mutableStateOf<List<BookExtractedPageEntity>>(emptyList()) }
    var hasPerformedBookSearch by remember { mutableStateOf(false) }
    var showAnnotationsLayer by remember { mutableStateOf(true) }

    // Reading Modes & Options (+50 Total Features, per-account/edition isolated)
    var pageTurnMode by remember { mutableStateOf(PageTurnMode.CANVAS_CURL_3D) }
    var readingTheme by remember(activeUserId, editionKey) { mutableStateOf(ReadingTheme.DAY) }
    var zoomScale by remember(activeUserId, editionKey) { mutableFloatStateOf(1f) }
    var panOffset by remember(activeUserId, editionKey) { mutableStateOf(Offset.Zero) }
    var rotationAngle by remember(activeUserId, editionKey) { mutableFloatStateOf(0f) }

    // Eye Protection, Warmth & Brightness
    var blueLightFilterWarmth by remember { mutableFloatStateOf(0f) } // 0f to 0.5f alpha
    var customBrightnessOverlay by remember { mutableFloatStateOf(0f) } // -0.4f to 0.4f

    // Reading Focus Ruler
    var isFocusRulerActive by remember { mutableStateOf(false) }
    var focusRulerY by remember { mutableStateOf<Float?>(null) }

    // Auto Scroll Mode
    var isAutoScrollActive by remember { mutableStateOf(false) }
    var autoScrollSpeedSeconds by remember { mutableIntStateOf(12) }

    // Screen Keep Awake
    var isKeepScreenAwake by remember { mutableStateOf(true) }

    // White Noise / Soundscape
    var isWhiteNoiseActive by remember { mutableStateOf(false) }

    // Eye Break 20-20-20 Rule Reminder
    var isEyeBreakActive by remember { mutableStateOf(false) }

    // Watermark
    var isWatermarkEnabled by remember { mutableStateOf(false) }

    // Freehand Pen & Annotations (Persisted per page in Room)
    var isDrawingMode by remember { mutableStateOf(false) }
    var currentPenColor by remember { mutableStateOf(CyanAccent) }
    var currentPenWidth by remember { mutableFloatStateOf(4f) }
    var currentDrawingTool by remember { mutableStateOf(DrawingToolType.PEN) }
    var currentLineType by remember { mutableStateOf(DrawingLineType.SOLID) }
    // Store immutable page snapshots isolated per account + edition so switches never leak drawings.
    val pageStrokesMap = remember(activeUserId, editionKey) { mutableStateMapOf<Int, List<DrawnStroke>>() }
    val drawingPersistenceMutex = remember(activeUserId, editionKey) { Mutex() }

    // Bookmarks, Notes & Vocabulary (Persisted in Room, isolated per account + edition)
    val bookmarksList = remember(activeUserId, editionKey) { mutableStateListOf<PageBookmark>() }
    val notesList = remember(activeUserId, editionKey) { mutableStateListOf<PageStudyNote>() }
    val vocabList = remember(activeUserId, editionKey) { mutableStateListOf<PageVocabulary>() }

    // Account- and edition-isolated reading stats keys prevent leakage across logout/login or between editions.
    val readingPrefs = remember { context.getSharedPreferences("tanweer_book_reading_stats", Context.MODE_PRIVATE) }
    val lifetimeStatsKey = remember(activeUserId, editionKey) {
        ReadingPageActivityPolicy.lifetimeStorageKey(activeUserId, editionKey)
    }
    val initialSavedPages = remember(activeUserId, editionKey) {
        ReadingPageActivityPolicy.parsePageIndices(readingPrefs.getString(lifetimeStatsKey, null))
    }
    var persistedUniquePages by remember(activeUserId, editionKey) { mutableStateOf(initialSavedPages) }

    fun currentLocalStatsDate(): String = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())

    val initialDailyStatsDate = remember(activeUserId, editionKey) { currentLocalStatsDate() }
    val initialDailyPageKey = remember(activeUserId, editionKey, initialDailyStatsDate) {
        ReadingPageActivityPolicy.dailyStorageKey(activeUserId, editionKey, initialDailyStatsDate)
    }
    val initialDailyPages = remember(activeUserId, editionKey, initialDailyPageKey) {
        ReadingPageActivityPolicy.parsePageIndices(readingPrefs.getString(initialDailyPageKey, null))
    }
    var dailyStatsDate by remember(activeUserId, editionKey) { mutableStateOf(initialDailyStatsDate) }
    var todayUniquePages by remember(activeUserId, editionKey) { mutableStateOf(initialDailyPages) }
    var sessionUniquePages by remember(activeUserId, editionKey) { mutableStateOf(emptySet<Int>()) }
    var autoScrolledPageIndices by remember(activeUserId, editionKey) { mutableStateOf(emptySet<Int>()) }

    fun navigateToPage(targetPageIndex: Int, source: ReadingPageVisitSource = ReadingPageVisitSource.HUMAN) {
        if (totalPages <= 0) return
        val safeTarget = targetPageIndex.coerceIn(0, totalPages - 1)
        if (safeTarget == currentPageIndex) {
            if (source == ReadingPageVisitSource.HUMAN && pageVisitSource != ReadingPageVisitSource.HUMAN) {
                pageVisitSource = ReadingPageVisitSource.HUMAN
            }
            return
        }
        pageVisitSource = source
        if (source == ReadingPageVisitSource.AUTO_SCROLL) {
            autoScrolledPageIndices = ReadingPageActivityPolicy.recordAutoScrolledPage(
                ReadingPageActivity(autoScrolledPages = autoScrolledPageIndices),
                safeTarget
            ).autoScrolledPages
        }
        currentPageIndex = safeTarget
    }

    fun toggleAutoScroll() {
        val enabling = !isAutoScrollActive
        isAutoScrollActive = enabling
        if (!enabling && pageVisitSource == ReadingPageVisitSource.AUTO_SCROLL) {
            pageVisitSource = ReadingPageVisitSource.HUMAN
        }
    }

    val pagesReadCount = todayUniquePages.size
    val targetPagesGoal = 15

    // Helper functions for strokes serialization
    fun serializeStrokes(strokes: List<DrawnStroke>): String {
        val arr = JSONArray()
        for (stroke in strokes) {
            val obj = JSONObject()
            val pointsArr = JSONArray()
            for (pt in stroke.points) {
                val ptObj = JSONObject()
                ptObj.put("x", pt.x.toDouble())
                ptObj.put("y", pt.y.toDouble())
                pointsArr.put(ptObj)
            }
            obj.put("points", pointsArr)
            obj.put("color", stroke.color.value.toLong())
            obj.put("width", stroke.strokeWidth.toDouble())
            obj.put("isHighlighter", stroke.isHighlighter)
            obj.put("tool", stroke.tool.name)
            obj.put("lineType", stroke.lineType.name)
            arr.put(obj)
        }
        return arr.toString()
    }

    fun deserializeStrokes(json: String): List<DrawnStroke> {
        if (json.isBlank()) return emptyList()
        val list = mutableListOf<DrawnStroke>()
        try {
            val arr = JSONArray(json)
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                val pointsArr = obj.getJSONArray("points")
                val pts = mutableListOf<Offset>()
                for (j in 0 until pointsArr.length()) {
                    val ptObj = pointsArr.getJSONObject(j)
                    pts.add(Offset(ptObj.getDouble("x").toFloat(), ptObj.getDouble("y").toFloat()))
                }
                val colorVal = obj.getLong("color")
                val width = obj.getDouble("width").toFloat()
                val isHighlighter = obj.optBoolean("isHighlighter", false)
                val legacyTool = if (isHighlighter) DrawingToolType.HIGHLIGHTER else DrawingToolType.PEN
                val tool = runCatching { DrawingToolType.valueOf(obj.optString("tool", legacyTool.name)) }.getOrDefault(legacyTool)
                val lineType = runCatching { DrawingLineType.valueOf(obj.optString("lineType", DrawingLineType.SOLID.name)) }
                    .getOrDefault(DrawingLineType.SOLID)
                list.add(
                    DrawnStroke(
                        points = pts,
                        color = Color(colorVal.toULong()),
                        strokeWidth = width,
                        isHighlighter = isHighlighter || tool == DrawingToolType.HIGHLIGHTER,
                        tool = tool,
                        lineType = lineType
                    )
                )
            }
        } catch (_: Exception) {}
        return list
    }

    fun saveCurrentPageStrokes() {
        val targetUserId = activeUserId
        val targetEditionId = editionKey
        val targetMutex = drawingPersistenceMutex
        val pageIndex = currentPageIndex
        val json = serializeStrokes(pageStrokesMap[pageIndex].orEmpty())
        coroutineScope.launch {
            targetMutex.withLock {
                repository.saveBookDrawing(targetEditionId, pageIndex, json, userId = targetUserId, editionId = targetEditionId)
            }
        }
    }

    fun persistAllPendingDrawings() {
        val targetUserId = activeUserId
        val targetEditionId = editionKey
        val targetMutex = drawingPersistenceMutex
        val snapshot = pageStrokesMap.entries.map { (idx, strokes) -> idx to serializeStrokes(strokes) }
        for ((pageIdx, json) in snapshot) {
            coroutineScope.launch {
                targetMutex.withLock {
                    repository.saveBookDrawing(targetEditionId, pageIdx, json, userId = targetUserId, editionId = targetEditionId)
                }
            }
        }
    }

    fun stopAudioPlayback() {
        activeSpeechRequestId = null
        activeSpeechFinalUtteranceId = null
        isExtractingAudioText = false
        try {
            ttsEngine?.stop()
        } catch (_: Exception) {}
        isAudioPlaying = false
    }

    // Queue one utterance and track the full request rather than each individual chunk.
    fun enqueueSpeech(
        text: String,
        queueMode: Int,
        utteranceId: String,
        requestId: String = utteranceId,
        isFinalUtterance: Boolean = true
    ): Boolean {
        val engine = ttsEngine
        if (engine == null || text.isBlank()) return false

        if (queueMode == TextToSpeech.QUEUE_FLUSH) {
            activeSpeechRequestId = requestId
            activeSpeechFinalUtteranceId = null
        }
        if (isFinalUtterance) {
            activeSpeechFinalUtteranceId = utteranceId
        }

        val result = try {
            engine.setSpeechRate(audioSpeed)
            engine.speak(text, queueMode, null, utteranceId)
        } catch (error: Exception) {
            android.util.Log.e("PdfReaderScreen", "TTS request failed", error)
            TextToSpeech.ERROR
        }

        if (result != TextToSpeech.SUCCESS) {
            if (activeSpeechRequestId == requestId) {
                activeSpeechRequestId = null
                activeSpeechFinalUtteranceId = null
            }
            isAudioPlaying = false
            Toast.makeText(context, context.getString(R.string.pdf_tts_speak_error), Toast.LENGTH_LONG).show()
            return false
        }

        isAudioPlaying = true
        return true
    }

    // TTS Control Functions (المساعد الصوتي لنص الكتاب الفعلي وملاحظات ومصطلحات الصفحة)
    fun speakCurrentPage(customText: String? = null) {
        if (!isTtsReady || ttsEngine == null) {
            Toast.makeText(
                context,
                if (ttsEngine == null) context.getString(R.string.pdf_tts_initializing) else context.getString(R.string.pdf_tts_no_supported_voice),
                Toast.LENGTH_LONG
            ).show()
            return
        }
        if (customText != null) {
            val requestId = "reader-${java.util.UUID.randomUUID()}"
            if (!enqueueSpeech(customText, TextToSpeech.QUEUE_FLUSH, "$requestId:0", requestId)) return
            com.magd.tanweer.util.TanweerHapticManager.performHaptic(context, type = com.magd.tanweer.util.TanweerHapticManager.HapticType.CLICK)
            return
        }

        if (audioReadMode == AudioReadMode.BOOK_TEXT) {
            // Stop the previous page immediately; extraction for this page may take time.
            stopAudioPlayback()
            val requestedPageIndex = currentPageIndex
            val targetEditionId = editionKey
            coroutineScope.launch {
                isExtractingAudioText = true
                val bookFile = pdfManager.getCachedFile(targetEditionId)
                val pageText = try {
                    repository.getOrExtractPageText(context.applicationContext, targetEditionId, requestedPageIndex, bookFile, editionId = targetEditionId)
                } finally {
                    isExtractingAudioText = false
                }

                // A slow PDF extraction must never start reading a page the user has left.
                if (requestedPageIndex != currentPageIndex) return@launch
                val requestId = "reader-${java.util.UUID.randomUUID()}"

                if (pageText.isBlank()) {
                    val pageNotes = notesList.filter { it.pageIndex == requestedPageIndex }.joinToString(". ") { it.noteText }
                    val pageVocab = vocabList.filter { it.pageIndex == requestedPageIndex }.joinToString(". ") { "${it.word}: ${it.meaning}" }
                    if (pageNotes.isBlank() && pageVocab.isBlank()) {
                        Toast.makeText(
                            context,
                            context.getString(R.string.pdf_tts_no_text_layer),
                            Toast.LENGTH_LONG
                        ).show()
                        return@launch
                    }
                    Toast.makeText(context, context.getString(R.string.pdf_tts_notes_only_fallback), Toast.LENGTH_LONG).show()
                    val notesRead = listOf(pageNotes, pageVocab)
                        .filter { it.isNotBlank() }
                        .joinToString(". ")
                    enqueueSpeech(notesRead, TextToSpeech.QUEUE_FLUSH, "$requestId:0", requestId)
                } else {
                    if (!PdfSpeechTextQuality.isSafeForSpeech(pageText)) {
                        Toast.makeText(
                            context,
                            context.getString(R.string.pdf_speech_text_invalid),
                            Toast.LENGTH_LONG
                        ).show()
                        return@launch
                    }
                    val chunks = pageText.chunked(3000)
                    var acceptedAllChunks = true
                    for ((idx, chunk) in chunks.withIndex()) {
                        val queueMode = if (idx == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
                        val utteranceId = "$requestId:$idx"
                        if (!enqueueSpeech(
                                text = chunk,
                                queueMode = queueMode,
                                utteranceId = utteranceId,
                                requestId = requestId,
                                isFinalUtterance = idx == chunks.lastIndex
                            )
                        ) {
                            acceptedAllChunks = false
                            break
                        }
                    }
                    if (!acceptedAllChunks) {
                        stopAudioPlayback()
                    }
                    com.magd.tanweer.util.TanweerHapticManager.performHaptic(context, type = com.magd.tanweer.util.TanweerHapticManager.HapticType.CLICK)
                }
            }
        } else {
            // MY_NOTES mode
            val pageNotes = notesList.filter { it.pageIndex == currentPageIndex }.joinToString(". ") { it.noteText }
            val pageVocab = vocabList.filter { it.pageIndex == currentPageIndex }.joinToString(". ") { "${it.word}: ${it.meaning}" }
            val baseNarration = context.getString(R.string.pdf_tts_notes_header, book.title, currentPageIndex + 1, totalPages)
            val parts = mutableListOf(baseNarration)
            if (pageNotes.isNotBlank()) {
                parts.add(context.getString(R.string.pdf_tts_notes_prefix, pageNotes))
            }
            if (pageVocab.isNotBlank()) {
                parts.add(context.getString(R.string.pdf_tts_vocab_prefix, pageVocab))
            }
            if (pageNotes.isBlank() && pageVocab.isBlank()) {
                parts.add(context.getString(R.string.pdf_tts_no_notes_or_vocab))
            }
            val textToRead = parts.joinToString(". ")
            val requestId = "reader-${java.util.UUID.randomUUID()}"
            enqueueSpeech(textToRead, TextToSpeech.QUEUE_FLUSH, "$requestId:0", requestId)
            com.magd.tanweer.util.TanweerHapticManager.performHaptic(context, type = com.magd.tanweer.util.TanweerHapticManager.HapticType.CLICK)
        }
    }

    fun captureReadingStateCheckpoint(): ReadingStateCheckpoint =
        ReadingStateCheckpointPolicy.capture(
            currentPageIndex = currentPageIndex,
            uniquePageIndices = persistedUniquePages,
            zoom = zoomScale,
            theme = readingTheme.name,
            totalStudySeconds = lifetimeStudySeconds + sessionReadingSeconds
        )

    suspend fun persistReadingStateCheckpoint(
        checkpoint: ReadingStateCheckpoint,
        targetUserId: String = activeUserId,
        targetEditionId: String = editionKey,
        targetMutex: Mutex = readingStateSaveMutex
    ) {
        targetMutex.withLock {
            repository.saveBookReadingState(
                bookId = targetEditionId,
                lastPage = checkpoint.lastPageIndex,
                zoom = checkpoint.zoom,
                theme = checkpoint.theme,
                totalStudySeconds = checkpoint.totalStudySeconds,
                uniquePagesCount = checkpoint.uniquePagesCount,
                userId = targetUserId,
                editionId = targetEditionId
            )
        }
    }

    // Save the current position independently of whether the page was visited before.
    fun persistReadingState(saveDrawings: Boolean = true) {
        val targetUserId = activeUserId
        val targetEditionId = editionKey
        val targetMutex = readingStateSaveMutex
        if (saveDrawings) persistAllPendingDrawings()
        val checkpoint = captureReadingStateCheckpoint()
        coroutineScope.launch {
            persistReadingStateCheckpoint(checkpoint, targetUserId, targetEditionId, targetMutex)
        }
    }

    // Finish the Room write before launching an external chooser or closing the reader.
    fun persistReadingStateBeforeLeaving(afterSaved: () -> Unit) {
        val targetUserId = activeUserId
        val targetEditionId = editionKey
        val targetMutex = readingStateSaveMutex
        persistAllPendingDrawings()
        val checkpoint = captureReadingStateCheckpoint()
        coroutineScope.launch {
            persistReadingStateCheckpoint(checkpoint, targetUserId, targetEditionId, targetMutex)
            afterSaved()
        }
    }

    fun closeReaderAfterSaving() {
        saveCurrentPageStrokes()
        stopAudioPlayback()
        persistReadingStateBeforeLeaving {
            pdfManager.closeRenderer()
            onBack()
        }
    }

    // Export all notes & vocabulary as formatted Markdown
    fun exportNotesAsMarkdown() {
        val sb = StringBuilder()
        sb.append(context.getString(R.string.pdf_export_title, book.title))
        sb.append(context.getString(R.string.pdf_export_subject, book.subjectName))
        val todayStr = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
        sb.append(context.getString(R.string.pdf_export_date, todayStr))
        sb.append(context.getString(R.string.pdf_export_notes_heading, notesList.size))
        if (notesList.isEmpty()) {
            sb.append(context.getString(R.string.pdf_export_no_notes))
        } else {
            notesList.sortedBy { it.pageIndex }.forEach { note ->
                sb.append(context.getString(R.string.pdf_export_note_item, note.pageIndex + 1, note.noteText))
            }
        }
        sb.append(context.getString(R.string.pdf_export_vocab_heading, vocabList.size))
        if (vocabList.isEmpty()) {
            sb.append(context.getString(R.string.pdf_export_no_vocab))
        } else {
            vocabList.sortedBy { it.pageIndex }.forEach { v ->
                sb.append(context.getString(R.string.pdf_export_vocab_item, v.word, v.pageIndex + 1, v.meaning))
            }
        }
        val markdownText = sb.toString()
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
        clipboard?.setPrimaryClip(android.content.ClipData.newPlainText(context.getString(R.string.pdf_export_clip_label, book.title), markdownText))
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, context.getString(R.string.pdf_export_share_subject, book.title))
            putExtra(Intent.EXTRA_TEXT, markdownText)
        }
        persistReadingStateBeforeLeaving {
            context.startActivity(Intent.createChooser(shareIntent, context.getString(R.string.pdf_export_share_chooser)))
            Toast.makeText(context, context.getString(R.string.pdf_export_success_toast), Toast.LENGTH_SHORT).show()
        }
    }

    fun tagExamQuestion(tag: String) {
        val targetUserId = activeUserId
        val targetEditionId = editionKey
        val pageIndexToTag = currentPageIndex
        val noteText = context.getString(R.string.pdf_tag_note_format, tag, pageIndexToTag + 1)
        coroutineScope.launch {
            try {
                val noteId = "note_${java.util.UUID.randomUUID()}"
                val savedNote = repository.addNote(targetEditionId, pageIndexToTag, noteText, noteId, userId = targetUserId, editionId = targetEditionId)
                withTimeout(5_000L) {
                    snapshotFlow { notesList.any { it.id == savedNote.id } }.first { it }
                }
                Toast.makeText(context, context.getString(R.string.pdf_tag_saved_toast, tag), Toast.LENGTH_SHORT).show()
            } catch (error: Exception) {
                if (error is CancellationException && error !is TimeoutCancellationException) throw error
                Toast.makeText(context, context.getString(R.string.pdf_note_save_failed_toast), Toast.LENGTH_LONG).show()
            }
        }
    }

    // Handle back button cleanly and wait for the latest Room checkpoint before exit.
    BackHandler {
        if (isDrawingMode) {
            saveCurrentPageStrokes()
            isDrawingMode = false
        } else {
            closeReaderAfterSaving()
        }
    }

    DisposableEffect(lifecycleOwner, activeUserId, editionKey) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) {
                persistReadingState(saveDrawings = false)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    // Keep screen awake effect
    DisposableEffect(isKeepScreenAwake) {
        val activity = context as? Activity
        if (isKeepScreenAwake) {
            activity?.window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            activity?.window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        onDispose {
            activity?.window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    // Study Stopwatch ticker (Point 47.5: tracks current session reading time)
    LaunchedEffect(isTimerRunning, downloadState) {
        while (isTimerRunning && downloadState is PdfDownloadState.Ready) {
            delay(1000)
            sessionReadingSeconds++
            if (latestPageVisitSource == ReadingPageVisitSource.HUMAN) sessionHumanReadingSeconds++
        }
    }

    // Pomodoro Ticker
    LaunchedEffect(isPomodoroActive, pomodoroSecondsLeft) {
        if (isPomodoroActive) {
            while (isPomodoroActive && pomodoroSecondsLeft > 0) {
                delay(1000)
                pomodoroSecondsLeft--
            }
            if (pomodoroSecondsLeft == 0) {
                isPomodoroBreak = !isPomodoroBreak
                pomodoroSecondsLeft = if (isPomodoroBreak) 5 * 60 else 25 * 60
                Toast.makeText(
                    context,
                    context.getString(if (isPomodoroBreak) R.string.pdf_pomodoro_break_toast else R.string.pdf_pomodoro_study_toast),
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    // Auto-scroll ticker
    LaunchedEffect(isAutoScrollActive, currentPageIndex, totalPages, autoScrollSpeedSeconds) {
        if (isAutoScrollActive && totalPages > 0) {
            while (isAutoScrollActive && currentPageIndex < totalPages - 1) {
                delay(autoScrollSpeedSeconds * 1000L)
                if (isAutoScrollActive && currentPageIndex < totalPages - 1) {
                    navigateToPage(currentPageIndex + 1, ReadingPageVisitSource.AUTO_SCROLL)
                }
            }
        }
    }

    // Eye Break 20-20-20 Ticker
    LaunchedEffect(isEyeBreakActive) {
        if (isEyeBreakActive) {
            while (isEyeBreakActive) {
                delay(20 * 60 * 1000L)
                if (isEyeBreakActive) {
                    Toast.makeText(
                        context,
                        context.getString(R.string.pdf_eye_break_toast),
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
    }

    // Initial Download & Render Flow, and User/Edition-Scoped Room State Synchronization
    LaunchedEffect(editionKey, activeUserId) {
        val targetUserId = activeUserId
        val targetEditionId = editionKey
        // 0. Record last opened timestamp for this user/edition
        repository.recordEditionOpened(targetUserId, targetEditionId)

        // 1. Restore persistent reading state from Room (reset cleanly to defaults if null)
        val savedState = repository.getBookReadingStateSync(targetEditionId, userId = targetUserId)
        if (savedState != null) {
            currentPageIndex = savedState.lastPage
            zoomScale = savedState.zoom
            lifetimeStudySeconds = savedState.totalStudySeconds
            sessionReadingSeconds = 0L
            sessionHumanReadingSeconds = 0L
            readingTheme = try { ReadingTheme.valueOf(savedState.theme) } catch (_: Exception) { ReadingTheme.DAY }
        } else {
            currentPageIndex = initialPageIndex ?: 0
            zoomScale = 1f
            lifetimeStudySeconds = 0L
            sessionReadingSeconds = 0L
            sessionHumanReadingSeconds = 0L
            readingTheme = ReadingTheme.DAY
        }

        // 2. Observe bookmarks from Room
        launch {
            repository.getBookBookmarks(targetEditionId, userId = targetUserId).collect { list ->
                bookmarksList.clear()
                bookmarksList.addAll(list.map { PageBookmark(it.id, it.pageIndex, it.title, it.createdAt) })
            }
        }

        // 3. Observe notes from Room
        launch {
            repository.getBookNotes(targetEditionId, userId = targetUserId).collect { list ->
                val orderedNotes = list.distinctBy { it.id }
                notesList.clear()
                notesList.addAll(orderedNotes.map { PageStudyNote(it.id, it.pageIndex, it.noteText, it.createdAt) })
            }
        }

        // 4. Observe vocabulary from Room
        launch {
            repository.getBookVocabulary(targetEditionId, userId = targetUserId).collect { list ->
                vocabList.clear()
                vocabList.addAll(list.map { PageVocabulary(it.id, it.pageIndex, it.word, it.meaning) })
            }
        }

        // 5. Restore drawings from Room
        launch {
            val drawings = repository.getBookDrawingsSync(targetEditionId, userId = targetUserId)
            pageStrokesMap.clear()
            for (drawing in drawings) {
                val strokes = deserializeStrokes(drawing.strokesJson)
                pageStrokesMap[drawing.pageIndex] = strokes.toList()
            }
        }

        // 6. Download (with SHA-256 & size integrity checks) and open PDF
        pdfManager.downloadAndOpenBook(
            bookId = targetEditionId,
            downloadUrl = book.fileUrl,
            expectedSha256 = book.sha256,
            expectedSizeBytes = book.sizeBytes
        ).collect { state ->
            downloadState = state
            if (state is PdfDownloadState.Ready) {
                totalPages = state.pageCount
                launch {
                    repository.upsertDownloadedEditionRecord(
                        DownloadedEditionFileEntity(
                            editionId = editionKey,
                            localPath = state.file.absolutePath,
                            sha256 = book.sha256,
                            sizeBytes = state.file.length(),
                            pageCount = state.pageCount,
                            isPinnedOffline = book.isPinnedOffline,
                            verificationStatus = "VERIFIED",
                            verifiedAt = System.currentTimeMillis()
                        )
                    )
                }
                if (initialPageIndex != null) {
                    currentPageIndex = initialPageIndex.coerceIn(0, (totalPages - 1).coerceAtLeast(0))
                } else if (savedState != null) {
                    currentPageIndex = savedState.lastPage.coerceIn(0, (totalPages - 1).coerceAtLeast(0))
                }
                isTimerRunning = true
            }
        }
    }

    // Every page transition checkpoints position; human analytics require a manual four-second dwell.
    LaunchedEffect(currentPageIndex, downloadState, pageVisitSource) {
        if (downloadState is PdfDownloadState.Ready) {
            val pageAtVisit = currentPageIndex
            val sourceAtVisit = pageVisitSource
            persistReadingState(saveDrawings = false)
            if (isAudioPlaying) {
                speakCurrentPage()
            }

            if (sourceAtVisit == ReadingPageVisitSource.HUMAN) {
                delay(4000L)
                if (currentPageIndex == pageAtVisit && pageVisitSource == ReadingPageVisitSource.HUMAN) {
                    val activityDate = currentLocalStatsDate()
                    val dailyBase = if (activityDate == dailyStatsDate) {
                        todayUniquePages
                    } else {
                        val dateKey = ReadingPageActivityPolicy.dailyStorageKey(activeUserId, editionKey, activityDate)
                        ReadingPageActivityPolicy.parsePageIndices(readingPrefs.getString(dateKey, null))
                    }
                    val activity = ReadingPageActivityPolicy.recordHumanPage(
                        ReadingPageActivity(
                            sessionHumanPages = sessionUniquePages,
                            dailyHumanPages = dailyBase,
                            lifetimeUniquePages = persistedUniquePages,
                            autoScrolledPages = autoScrolledPageIndices
                        ),
                        pageAtVisit
                    )
                    val lifetimeChanged = activity.lifetimeUniquePages != persistedUniquePages
                    sessionUniquePages = activity.sessionHumanPages
                    dailyStatsDate = activityDate
                    todayUniquePages = activity.dailyHumanPages
                    persistedUniquePages = activity.lifetimeUniquePages

                    val dailyKey = ReadingPageActivityPolicy.dailyStorageKey(activeUserId, editionKey, activityDate)
                    readingPrefs.edit()
                        .putString(lifetimeStatsKey, ReadingPageActivityPolicy.serializePageIndices(activity.lifetimeUniquePages))
                        .putString(dailyKey, ReadingPageActivityPolicy.serializePageIndices(activity.dailyHumanPages))
                        .apply()
                    if (lifetimeChanged) {
                        persistReadingState(saveDrawings = false)
                    }
                }
            }
        }
    }
    LaunchedEffect(activeUserId, editionKey) {
        while (true) {
            delay(60_000L)
            val activityDate = currentLocalStatsDate()
            if (activityDate != dailyStatsDate) {
                val dailyKey = ReadingPageActivityPolicy.dailyStorageKey(activeUserId, editionKey, activityDate)
                dailyStatsDate = activityDate
                todayUniquePages = ReadingPageActivityPolicy.parsePageIndices(
                    readingPrefs.getString(dailyKey, null)
                )
            }
        }
    }
    // Persist reading state on dispose (scoped to activeUserId + editionKey)
    DisposableEffect(activeUserId, editionKey) {
        onDispose {
            stopAudioPlayback()
            persistReadingState()
        }
    }

    // Function to render active and adjacent pages
    fun refreshBitmaps(page: Int) {
        if (totalPages <= 0) return
        coroutineScope.launch {
            isRenderingPage = true
            currentPageBitmap = pdfManager.renderPage(page)
            if (page + 1 < totalPages) {
                nextPageBitmap = pdfManager.renderPage(page + 1)
            } else {
                nextPageBitmap = null
            }
            if (page - 1 >= 0) {
                prevPageBitmap = pdfManager.renderPage(page - 1)
            } else {
                prevPageBitmap = null
            }
            isRenderingPage = false
        }
    }

    LaunchedEffect(currentPageIndex, totalPages) {
        if (totalPages > 0) {
            refreshBitmaps(currentPageIndex)
        }
    }

    val isCurrentPageBookmarked = remember(currentPageIndex, bookmarksList.size) {
        bookmarksList.any { it.pageIndex == currentPageIndex }
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(readingTheme.backgroundColor)
            .systemBarsPadding()
    ) {
        val isTablet = maxWidth > 600.dp

        when (val state = downloadState) {
            is PdfDownloadState.Idle, is PdfDownloadState.Downloading -> {
                val progress = if (state is PdfDownloadState.Downloading) state.progressPercent else 0f
                val downloadedMb = if (state is PdfDownloadState.Downloading) {
                    String.format("%.1f", state.downloadedBytes.toDouble() / (1024 * 1024))
                } else "0"
                val totalMb = if (state is PdfDownloadState.Downloading) {
                    String.format("%.1f", state.totalBytes.toDouble() / (1024 * 1024))
                } else "${book.fileSizeMb}"

                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(MidnightBackground),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.padding(32.dp)
                    ) {
                        Canvas3DBookCard(
                            book = book,
                            isDownloaded = false,
                            onDownload = {},
                            modifier = Modifier.width(280.dp)
                        )

                        Spacer(modifier = Modifier.height(28.dp))

                        CircularProgressIndicator(
                            progress = { progress },
                            color = CyanAccent,
                            trackColor = GlassBorderSubtle,
                            strokeWidth = 6.dp,
                            modifier = Modifier.size(64.dp)
                        )

                        Spacer(modifier = Modifier.height(18.dp))

                        Text(
                            text = stringResource(R.string.pdf_downloading_title),
                            fontSize = tanweerTextSize(15f),
                            fontWeight = FontWeight.Bold,
                            color = TextPrimary,
                            textAlign = TextAlign.Center
                        )

                        Text(
                            text = stringResource(R.string.pdf_downloading_progress, downloadedMb.toString(), totalMb.toString(), (progress * 100).toInt()),
                            fontSize = tanweerTextSize(13f),
                            color = CyanAccent,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.padding(top = 6.dp)
                        )

                        Spacer(modifier = Modifier.height(20.dp))

                        GlassOutlinedButton(
                            text = stringResource(R.string.pdf_cancel_back_library),
                            onClick = {
                                pdfManager.closeRenderer()
                                onBack()
                            }
                        )
                    }
                }
            }

            is PdfDownloadState.Error -> {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(MidnightBackground)
                        .padding(24.dp),
                    contentAlignment = Alignment.Center
                ) {
                    GlassCard(
                        modifier = Modifier.fillMaxWidth(),
                        backgroundColor = GlassSurface
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier.padding(16.dp)
                        ) {
                            Text(text = "⚠️", fontSize = tanweerTextSize(42f))
                            Spacer(modifier = Modifier.height(12.dp))
                            Text(
                                text = stringResource(R.string.pdf_open_error_title),
                                fontSize = tanweerTextSize(18f),
                                fontWeight = FontWeight.Bold,
                                color = RubyRed
                            )
                            Text(
                                text = state.message,
                                fontSize = tanweerTextSize(13f),
                                color = TextSecondary,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.padding(vertical = 8.dp)
                            )
                            Spacer(modifier = Modifier.height(16.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                GlassButton(
                                    text = stringResource(R.string.pdf_retry_btn),
                                    onClick = {
                                        coroutineScope.launch {
                                            pdfManager.downloadAndOpenBook(
                                                bookId = editionKey,
                                                downloadUrl = book.fileUrl,
                                                expectedSha256 = book.sha256,
                                                expectedSizeBytes = book.sizeBytes
                                            ).collect { downloadState = it }
                                        }
                                    }
                                )
                                GlassOutlinedButton(
                                    text = stringResource(R.string.pdf_back_btn),
                                    onClick = onBack
                                )
                            }
                        }
                    }
                }
            }

            is PdfDownloadState.Ready -> {
                // Interactive 3D Canvas PDF Viewer with Strict Bounds Protection
                CanvasPageCurlViewer(
                    currentPageBitmap = currentPageBitmap,
                    nextPageBitmap = nextPageBitmap,
                    prevPageBitmap = prevPageBitmap,
                    currentPageIndex = currentPageIndex,
                    totalPages = totalPages,
                    pageTurnMode = pageTurnMode,
                    readingTheme = readingTheme,
                    zoomScale = zoomScale,
                    panOffset = panOffset,
                    rotationAngle = rotationAngle,
                    isDrawingMode = isDrawingMode,
                    currentStrokes = if (showAnnotationsLayer) (pageStrokesMap[currentPageIndex] ?: emptyList()) else emptyList(),
                    currentPenColor = currentPenColor,
                    currentPenWidth = currentPenWidth,
                    drawingTool = currentDrawingTool,
                    lineType = currentLineType,
                    focusRulerY = if (isFocusRulerActive) focusRulerY ?: -1f else null,
                    isWatermarkEnabled = isWatermarkEnabled,
                    onZoomChange = { scale, pan ->
                        zoomScale = scale
                        panOffset = pan
                    },
                    onFocusRulerYChange = { rulerY ->
                        focusRulerY = rulerY
                    },
                    onNextPage = {
                        if (currentPageIndex < totalPages - 1) {
                            nextPageBitmap?.let { currentPageBitmap = it }
                            navigateToPage(currentPageIndex + 1)
                        }
                    },
                    onPrevPage = {
                        if (currentPageIndex > 0) {
                            prevPageBitmap?.let { currentPageBitmap = it }
                            navigateToPage(currentPageIndex - 1)
                        }
                    },
                    onStrokeAdded = { stroke ->
                        pageStrokesMap[currentPageIndex] = pageStrokesMap[currentPageIndex].orEmpty() + stroke
                        saveCurrentPageStrokes()
                    },
                    onEraseAt = { pagePoint, radius ->
                        val existing = pageStrokesMap[currentPageIndex].orEmpty()
                        val remaining = DrawingErasePolicy.eraseAt(existing, pagePoint, radius)
                        if (remaining != existing) {
                            pageStrokesMap[currentPageIndex] = remaining
                            true
                        } else {
                            false
                        }
                    },
                    onEraseFinished = { saveCurrentPageStrokes() },
                    onTap = {
                        if (!isDrawingMode) {
                            isControlsVisible = !isControlsVisible
                        }
                    }
                )

                if (isFocusRulerActive) {
                    val density = LocalDensity.current
                    val rulerCenterPx = focusRulerY ?: with(density) { maxHeight.toPx() / 2f }
                    val rulerTop = with(density) { (rulerCenterPx - 32f).coerceAtLeast(0f).toDp() }
                    Row(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .offset(y = rulerTop)
                            .padding(end = 12.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color(0xE6121D2D))
                            .border(1.dp, WarmAmber.copy(alpha = 0.85f), RoundedCornerShape(12.dp))
                            .padding(start = 10.dp, end = 2.dp, top = 2.dp, bottom = 2.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = stringResource(R.string.pdf_focus_ruler_drag_hint),
                            fontSize = tanweerTextSize(10f),
                            color = TextPrimary
                        )
                        IconButton(
                            onClick = {
                                isFocusRulerActive = false
                                focusRulerY = null
                            },
                            modifier = Modifier.size(30.dp)
                        ) {
                            Icon(
                                Icons.Default.Close,
                                contentDescription = stringResource(R.string.pdf_focus_ruler_hide_cd),
                                tint = WarmAmber,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }

                // Blue Light Filter Overlay (Warmth Tint)
                if (blueLightFilterWarmth > 0f) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(Color(0xFFFF9800).copy(alpha = blueLightFilterWarmth))
                    )
                }

                // Custom Brightness Overlay
                if (customBrightnessOverlay != 0f) {
                    val overlayColor = if (customBrightnessOverlay > 0f) {
                        Color.White.copy(alpha = customBrightnessOverlay)
                    } else {
                        Color.Black.copy(alpha = -customBrightnessOverlay)
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(overlayColor)
                    )
                }

                // Shifted Elegant Bookmark Ribbon Tab (Top-Right of page)
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(top = 58.dp, end = 22.dp)
                        .size(36.dp)
                        .clip(CircleShape)
                        .background(if (isCurrentPageBookmarked) WarmAmber else GlassSurface.copy(alpha = 0.85f))
                        .border(1.dp, if (isCurrentPageBookmarked) Color(0xFFFFD54F) else GlassBorderSubtle, CircleShape)
                        .clickable {
                            if (isCurrentPageBookmarked) {
                                val existing = bookmarksList.find { it.pageIndex == currentPageIndex }
                                if (existing != null) {
                                    coroutineScope.launch { repository.deleteBookmark(existing.id) }
                                }
                                Toast.makeText(context, context.getString(R.string.pdf_bookmark_removed_toast), Toast.LENGTH_SHORT).show()
                            } else {
                                val targetUserId = activeUserId
                                val targetEditionId = editionKey
                                val pageToBookmark = currentPageIndex
                                val titleToSave = context.getString(R.string.pdf_bookmark_title_format, pageToBookmark + 1, book.subjectName)
                                coroutineScope.launch {
                                    repository.addBookmark(
                                        bookId = targetEditionId,
                                        pageIndex = pageToBookmark,
                                        title = titleToSave,
                                        userId = targetUserId,
                                        editionId = targetEditionId
                                    )
                                }
                                Toast.makeText(context, context.getString(R.string.pdf_bookmark_added_toast), Toast.LENGTH_SHORT).show()
                            }
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = if (isCurrentPageBookmarked) Icons.Default.Bookmark else Icons.Default.BookmarkBorder,
                        contentDescription = stringResource(R.string.pdf_bookmark_cd),
                        tint = if (isCurrentPageBookmarked) TextOnAccent else CyanAccent,
                        modifier = Modifier.size(19.dp)
                    )
                }

                // Audio Narrator Floating Bar (When TTS is Active)
                if (isAudioPlaying) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .padding(top = 74.dp)
                            .clip(RoundedCornerShape(20.dp))
                            .background(Color(0xE60D1524))
                            .border(1.dp, CyanAccent, RoundedCornerShape(20.dp))
                            .padding(horizontal = 14.dp, vertical = 6.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(Icons.AutoMirrored.Filled.VolumeUp, contentDescription = null, tint = CyanAccent, modifier = Modifier.size(20.dp))
                            Text(
                                text = when {
                                    isExtractingAudioText -> stringResource(R.string.pdf_audio_extracting)
                                    audioReadMode == AudioReadMode.BOOK_TEXT -> stringResource(R.string.pdf_audio_book_page, currentPageIndex + 1)
                                    else -> stringResource(R.string.pdf_audio_notes_page, currentPageIndex + 1)
                                },
                                fontSize = tanweerTextSize(12f),
                                color = TextPrimary,
                                fontWeight = FontWeight.Bold
                            )
                            // Mode Switch Button
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(if (audioReadMode == AudioReadMode.BOOK_TEXT) CyanAccent.copy(alpha = 0.2f) else WarmAmber.copy(alpha = 0.2f))
                                    .clickable {
                                        audioReadMode = if (audioReadMode == AudioReadMode.BOOK_TEXT) AudioReadMode.MY_NOTES else AudioReadMode.BOOK_TEXT
                                        if (isAudioPlaying) {
                                            speakCurrentPage()
                                        }
                                    }
                                    .padding(horizontal = 6.dp, vertical = 3.dp)
                            ) {
                                Text(
                                    text = stringResource(if (audioReadMode == AudioReadMode.BOOK_TEXT) R.string.pdf_audio_mode_book else R.string.pdf_audio_mode_notes),
                                    fontSize = tanweerTextSize(10f),
                                    fontWeight = FontWeight.Bold,
                                    color = if (audioReadMode == AudioReadMode.BOOK_TEXT) CyanAccent else WarmAmber
                                )
                            }
                            IconButton(
                                onClick = {
                                    audioSpeed = when (audioSpeed) {
                                        1.0f -> 1.25f
                                        1.25f -> 1.5f
                                        1.5f -> 2.0f
                                        else -> 1.0f
                                    }
                                    if (isAudioPlaying) {
                                        speakCurrentPage()
                                    }
                                },
                                modifier = Modifier.size(28.dp)
                            ) {
                                Text(text = "${audioSpeed}x", fontSize = tanweerTextSize(11f), color = WarmAmber, fontWeight = FontWeight.Bold)
                            }
                            IconButton(
                                onClick = { stopAudioPlayback() },
                                modifier = Modifier.size(28.dp)
                            ) {
                                Icon(Icons.Default.Close, contentDescription = stringResource(R.string.pdf_audio_stop_cd), tint = RubyRed, modifier = Modifier.size(16.dp))
                            }
                        }
                    }
                }

                // Pomodoro Pill Floating Badge (Point 47.4 & 47.5: Compact badge with hh:mm:ss)
                if (isPomodoroActive) {
                    val hrs = pomodoroSecondsLeft / 3600
                    val minutes = (pomodoroSecondsLeft % 3600) / 60
                    val seconds = pomodoroSecondsLeft % 60
                    val timeStr = if (hrs > 0) {
                        String.format(Locale.US, "%02d:%02d:%02d", hrs, minutes, seconds)
                    } else {
                        String.format(Locale.US, "%02d:%02d", minutes, seconds)
                    }
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(top = 56.dp, start = 16.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(if (isPomodoroBreak) EmeraldGreen.copy(alpha = 0.95f) else RubyRed.copy(alpha = 0.95f))
                            .clickable { isStudyToolsSheetOpen = true }
                            .padding(horizontal = 10.dp, vertical = 5.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(text = stringResource(if (isPomodoroBreak) R.string.pdf_pomodoro_break_pill else R.string.pdf_pomodoro_focus_pill), fontSize = tanweerTextSize(11f), color = TextOnAccent, fontWeight = FontWeight.Bold)
                            Text(text = timeStr, fontSize = tanweerTextSize(11f), color = TextOnAccent, fontWeight = FontWeight.Black)
                        }
                    }
                }

                // Top Reader App Bar
                AnimatedVisibility(
                    visible = isControlsVisible,
                    enter = slideInVertically { -it } + fadeIn(),
                    exit = slideOutVertically { -it } + fadeOut(),
                    modifier = Modifier.align(Alignment.TopCenter)
                ) {
                    TopReaderBar(
                        book = book,
                        currentPage = currentPageIndex + 1,
                        totalPages = totalPages,
                        sessionReadingSeconds = sessionReadingSeconds,
                        isDrawingMode = isDrawingMode,
                        showAnnotationsLayer = showAnnotationsLayer,
                        onBack = { closeReaderAfterSaving() },
                        onToggleDrawing = { isDrawingMode = !isDrawingMode },
                        onToggleAnnotationsLayer = { showAnnotationsLayer = !showAnnotationsLayer },
                        onOpenSettings = { isSettingsSheetOpen = true },
                        onOpenBookmarks = { isBookmarksSheetOpen = true },
                        onOpenNotes = { isNotesSheetOpen = true },
                        onOpenStudyTools = { isStudyToolsSheetOpen = true },
                        onOpenThumbnails = { isThumbnailsDrawerOpen = true },
                        onOpenBookInfo = { isBookInfoDialogOpen = true },
                        onOpenToc = { isTocDialogOpen = true },
                        onOpenSearch = { isBookSearchDialogOpen = true },
                        onOpenJumpPage = { isJumpPageDialogOpen = true }
                    )
                }

                // Bottom Reader Controls Bar & Quick Page Slider
                AnimatedVisibility(
                    visible = isControlsVisible,
                    enter = slideInVertically { it } + fadeIn(),
                    exit = slideOutVertically { it } + fadeOut(),
                    modifier = Modifier.align(Alignment.BottomCenter)
                ) {
                    BottomReaderBar(
                        currentPage = currentPageIndex + 1,
                        totalPages = totalPages,
                        zoomScale = zoomScale,
                        pageTurnMode = pageTurnMode,
                        readingTheme = readingTheme,
                        isAutoScrollActive = isAutoScrollActive,
                        isFocusRulerActive = isFocusRulerActive,
                        onPageChange = { targetPage ->
                            navigateToPage((targetPage - 1).coerceIn(0, totalPages - 1))
                        },
                        onPrevPage = {
                            if (currentPageIndex > 0) navigateToPage(currentPageIndex - 1)
                        },
                        onNextPage = {
                            if (currentPageIndex < totalPages - 1) navigateToPage(currentPageIndex + 1)
                        },
                        onOpenJumpDialog = { isJumpPageDialogOpen = true },
                        onResetZoom = {
                            zoomScale = 1f
                            panOffset = Offset.Zero
                        },
                        onRotate = {
                            rotationAngle = (rotationAngle + 90f) % 360f
                        },
                        onToggleAutoScroll = {
                            toggleAutoScroll()
                            Toast.makeText(
                                context,
                                context.getString(if (isAutoScrollActive) R.string.pdf_autoscroll_enabled_toast else R.string.pdf_autoscroll_disabled_toast),
                                Toast.LENGTH_SHORT
                            ).show()
                        },
                        onToggleFocusRuler = {
                            isFocusRulerActive = !isFocusRulerActive
                        }
                    )
                }

                // Floating Drawing Tools Toolbar
                AnimatedVisibility(
                    visible = isDrawingMode,
                    enter = slideInHorizontally { -it } + fadeIn(),
                    exit = slideOutHorizontally { -it } + fadeOut(),
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(horizontal = 12.dp)
                        .padding(bottom = if (isControlsVisible) 112.dp else 18.dp)
                ) {
                    DrawingToolsToolbar(
                        currentColor = currentPenColor,
                        currentWidth = currentPenWidth,
                        currentTool = currentDrawingTool,
                        currentLineType = currentLineType,
                        onColorSelect = { currentPenColor = it },
                        onWidthSelect = { currentPenWidth = it },
                        onToolSelect = { currentDrawingTool = it },
                        onLineTypeSelect = { currentLineType = it },
                        onUndo = {
                            val list = pageStrokesMap[currentPageIndex].orEmpty()
                            if (list.isNotEmpty()) {
                                pageStrokesMap[currentPageIndex] = list.dropLast(1)
                                saveCurrentPageStrokes()
                            }
                        },
                        onClearAll = {
                            val targetUserId = activeUserId
                            val targetEditionId = editionKey
                            val targetMutex = drawingPersistenceMutex
                            val pageToClear = currentPageIndex
                            pageStrokesMap[pageToClear] = emptyList()
                            coroutineScope.launch {
                                targetMutex.withLock {
                                    repository.clearBookDrawing(targetEditionId, pageToClear, userId = targetUserId)
                                }
                            }
                            Toast.makeText(context, context.getString(R.string.pdf_clear_drawings_toast), Toast.LENGTH_SHORT).show()
                        },
                        onCloseDrawing = { isDrawingMode = false }
                    )
                }

                // Thumbnails Grid Sheet
                if (isThumbnailsDrawerOpen) {
                    ModalBottomSheet(
                        onDismissRequest = { isThumbnailsDrawerOpen = false },
                        containerColor = MidnightSurface,
                        dragHandle = { BottomSheetDefaults.DragHandle(color = CyanAccent) }
                    ) {
                        ThumbnailsGridSheet(
                            pdfManager = pdfManager,
                            totalPages = totalPages,
                            currentPageIndex = currentPageIndex,
                            onSelectPage = { selectedPage ->
                                navigateToPage(selectedPage)
                                isThumbnailsDrawerOpen = false
                            }
                        )
                    }
                }

                // Settings & Customization Sheet
                if (isSettingsSheetOpen) {
                    ModalBottomSheet(
                        onDismissRequest = { isSettingsSheetOpen = false },
                        containerColor = MidnightSurface,
                        dragHandle = { BottomSheetDefaults.DragHandle(color = CyanAccent) }
                    ) {
                        ReaderSettingsSheet(
                            readingTheme = readingTheme,
                            pageTurnMode = pageTurnMode,
                            blueLightFilter = blueLightFilterWarmth,
                            brightnessOverlay = customBrightnessOverlay,
                            isKeepScreenAwake = isKeepScreenAwake,
                            isWatermarkEnabled = isWatermarkEnabled,
                            autoScrollSpeed = autoScrollSpeedSeconds,
                            onThemeSelect = { readingTheme = it },
                            onModeSelect = { pageTurnMode = it },
                            onBlueLightChange = { blueLightFilterWarmth = it },
                            onBrightnessChange = { customBrightnessOverlay = it },
                            onKeepScreenAwakeChange = { isKeepScreenAwake = it },
                            onWatermarkChange = { isWatermarkEnabled = it },
                            onAutoScrollSpeedChange = { autoScrollSpeedSeconds = it }
                        )
                    }
                }

                // Study Tools Hub Sheet (+20 Advanced Study Features)
                if (isStudyToolsSheetOpen) {
                    ModalBottomSheet(
                        onDismissRequest = { isStudyToolsSheetOpen = false },
                        containerColor = MidnightSurface,
                        dragHandle = { BottomSheetDefaults.DragHandle(color = WarmAmber) }
                    ) {
                        StudyToolsHubSheet(
                            isPomodoroActive = isPomodoroActive,
                            pomodoroSecondsLeft = pomodoroSecondsLeft,
                            isAudioPlaying = isAudioPlaying,
                            pagesRead = pagesReadCount,
                            sessionPagesRead = sessionUniquePages.size,
                            lifetimeUniquePages = persistedUniquePages.size,
                            autoScrolledPages = autoScrolledPageIndices.size,
                            targetGoal = targetPagesGoal,
                            sessionSeconds = sessionReadingSeconds,
                            humanReadingSeconds = sessionHumanReadingSeconds,
                            totalStudySeconds = lifetimeStudySeconds + sessionReadingSeconds,
                            currentPageIndex = currentPageIndex,
                            totalPages = totalPages,
                            isFocusRulerActive = isFocusRulerActive,
                            isAutoScrollActive = isAutoScrollActive,
                            isWhiteNoiseActive = isWhiteNoiseActive,
                            isEyeBreakActive = isEyeBreakActive,
                            currentTheme = readingTheme,
                            onTogglePomodoro = {
                                isPomodoroActive = !isPomodoroActive
                                if (isPomodoroActive) {
                                    pomodoroSecondsLeft = 25 * 60
                                    isPomodoroBreak = false
                                }
                            },
                            onToggleAudio = {
                                if (isAudioPlaying) {
                                    stopAudioPlayback()
                                } else {
                                    speakCurrentPage()
                                }
                            },
                            onSharePage = {
                                if (currentPageBitmap != null) {
                                    val bitmapToShare = currentPageBitmap!!
                                    val pageToShare = currentPageIndex
                                    persistReadingStateBeforeLeaving {
                                        sharePageSnapshot(context, bitmapToShare, pageToShare, book.title)
                                    }
                                } else {
                                    Toast.makeText(context, context.getString(R.string.pdf_share_preparing_toast), Toast.LENGTH_SHORT).show()
                                }
                            },
                            onOpenVocab = {
                                isStudyToolsSheetOpen = false
                                isVocabSheetOpen = true
                            },
                            onOpenNotes = {
                                isStudyToolsSheetOpen = false
                                isNotesSheetOpen = true
                            },
                            onOpenBookmarks = {
                                isStudyToolsSheetOpen = false
                                isBookmarksSheetOpen = true
                            },
                            onOpenJumpPage = {
                                isStudyToolsSheetOpen = false
                                isJumpPageDialogOpen = true
                            },
                            onOpenBookInfo = {
                                isStudyToolsSheetOpen = false
                                isBookInfoDialogOpen = true
                            },
                            onOpenDrawing = {
                                isStudyToolsSheetOpen = false
                                isDrawingMode = true
                            },
                            onToggleFocusRuler = {
                                isFocusRulerActive = !isFocusRulerActive
                            },
                            onToggleAutoScroll = {
                                toggleAutoScroll()
                            },
                            onToggleWhiteNoise = {
                                if (isWhiteNoiseActive) {
                                    focusNoisePlayer.stop()
                                    isWhiteNoiseActive = false
                                    Toast.makeText(context, context.getString(R.string.pdf_focus_sound_stopped_toast), Toast.LENGTH_SHORT).show()
                                } else {
                                    val started = focusNoisePlayer.start()
                                    if (started) {
                                        isWhiteNoiseActive = true
                                        Toast.makeText(context, context.getString(R.string.pdf_focus_sound_started_toast), Toast.LENGTH_SHORT).show()
                                    } else {
                                        Toast.makeText(context, context.getString(R.string.pdf_focus_sound_error_toast), Toast.LENGTH_LONG).show()
                                    }
                                }
                            },
                            onToggleEyeBreak = {
                                isEyeBreakActive = !isEyeBreakActive
                                Toast.makeText(
                                    context,
                                    context.getString(if (isEyeBreakActive) R.string.pdf_eye_break_enabled_toast else R.string.pdf_eye_break_disabled_toast),
                                    Toast.LENGTH_SHORT
                                ).show()
                            },
                            onSelectTheme = { theme ->
                                readingTheme = theme
                            },
                            onNightPreset = { warmth, brightness ->
                                blueLightFilterWarmth = warmth
                                customBrightnessOverlay = brightness
                            },
                            onExportMarkdown = {
                                exportNotesAsMarkdown()
                            },
                            onTagExamQuestion = { tag ->
                                tagExamQuestion(tag)
                            }
                        )
                    }
                }

                // Bookmarks Drawer
                if (isBookmarksSheetOpen) {
                    ModalBottomSheet(
                        onDismissRequest = { isBookmarksSheetOpen = false },
                        containerColor = MidnightSurface,
                        dragHandle = { BottomSheetDefaults.DragHandle(color = WarmAmber) }
                    ) {
                        BookmarksSheet(
                            bookmarks = bookmarksList,
                            onSelectBookmark = { page ->
                                navigateToPage(page)
                                isBookmarksSheetOpen = false
                            },
                            onDeleteBookmark = { id ->
                                coroutineScope.launch { repository.deleteBookmark(id) }
                            }
                        )
                    }
                }

                // Notes Drawer
                if (isNotesSheetOpen) {
                    ModalBottomSheet(
                        onDismissRequest = { isNotesSheetOpen = false },
                        containerColor = MidnightSurface,
                        dragHandle = { BottomSheetDefaults.DragHandle(color = CyanAccent) }
                    ) {
                        StudyNotesSheet(
                            currentPage = currentPageIndex,
                            notes = notesList,
                            onAddNote = { noteId, noteText ->
                                val targetUserId = activeUserId
                                val targetEditionId = editionKey
                                val pageIndexToSave = currentPageIndex
                                val savedNote = repository.addNote(
                                    bookId = targetEditionId,
                                    pageIndex = pageIndexToSave,
                                    noteText = noteText,
                                    noteId = noteId,
                                    userId = targetUserId,
                                    editionId = targetEditionId
                                )
                                withTimeout(5_000L) {
                                    snapshotFlow { notesList.any { it.id == savedNote.id } }.first { it }
                                }
                            },
                            onDeleteNote = { id ->
                                coroutineScope.launch { repository.deleteNote(id) }
                            }
                        )
                    }
                }

                // Vocabulary Sheet
                if (isVocabSheetOpen) {
                    ModalBottomSheet(
                        onDismissRequest = { isVocabSheetOpen = false },
                        containerColor = MidnightSurface,
                        dragHandle = { BottomSheetDefaults.DragHandle(color = CyanAccent) }
                    ) {
                        VocabularySheet(
                            currentPage = currentPageIndex,
                            vocabList = vocabList,
                            onAddVocab = { word, meaning ->
                                val targetUserId = activeUserId
                                val targetEditionId = editionKey
                                val pageIndexToSave = currentPageIndex
                                coroutineScope.launch {
                                    repository.addVocabulary(
                                        bookId = targetEditionId,
                                        word = word,
                                        meaning = meaning,
                                        pageIndex = pageIndexToSave,
                                        userId = targetUserId,
                                        editionId = targetEditionId
                                    )
                                }
                            },
                            onDeleteVocab = { id ->
                                coroutineScope.launch { repository.deleteVocabulary(id) }
                            }
                        )
                    }
                }

                // Jump to Page Dialog
                if (isJumpPageDialogOpen) {
                    JumpToPageDialog(
                        totalPages = totalPages,
                        currentPage = currentPageIndex + 1,
                        onJump = { targetPage ->
                            navigateToPage((targetPage - 1).coerceIn(0, totalPages - 1))
                            isJumpPageDialogOpen = false
                        },
                        onDismiss = { isJumpPageDialogOpen = false }
                    )
                }

                // Book Info Dialog
                if (isBookInfoDialogOpen) {
                    BookInfoDialog(
                        book = book,
                        totalPages = totalPages,
                        readingTimeSeconds = lifetimeStudySeconds + sessionReadingSeconds,
                        onDismiss = { isBookInfoDialogOpen = false }
                    )
                }

                // Table of Contents Dialog (graceful empty state for PDFs without embedded outlines)
                if (isTocDialogOpen) {
                    AlertDialog(
                        onDismissRequest = { isTocDialogOpen = false },
                        title = { Text(stringResource(R.string.reader_toc_title), fontWeight = FontWeight.Bold) },
                        text = { Text(stringResource(R.string.reader_toc_empty), color = TextSecondary) },
                        confirmButton = {
                            TextButton(onClick = {
                                isTocDialogOpen = false
                                isJumpPageDialogOpen = true
                            }) {
                                Text(stringResource(R.string.reader_jump_page_title), color = CyanAccent)
                            }
                        },
                        dismissButton = {
                            TextButton(onClick = { isTocDialogOpen = false }) {
                                Text(stringResource(R.string.common_cancel))
                            }
                        }
                    )
                }

                // In-Book Search Dialog (queries extracted pages; graceful note for image-only PDFs)
                if (isBookSearchDialogOpen) {
                    AlertDialog(
                        onDismissRequest = { isBookSearchDialogOpen = false },
                        title = { Text(stringResource(R.string.reader_search_hint), fontSize = tanweerTextSize(15f), fontWeight = FontWeight.Bold) },
                        text = {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedTextField(
                                    value = bookSearchQuery,
                                    onValueChange = { bookSearchQuery = it },
                                    singleLine = true,
                                    placeholder = { Text(stringResource(R.string.reader_search_hint)) },
                                    modifier = Modifier.fillMaxWidth()
                                )
                                Button(
                                    onClick = {
                                        val targetEditionId = editionKey
                                        val querySnapshot = bookSearchQuery
                                        coroutineScope.launch {
                                            bookSearchResults = repository.searchBookExtractedPages(targetEditionId, querySnapshot)
                                            hasPerformedBookSearch = true
                                        }
                                    },
                                    enabled = bookSearchQuery.trim().length >= 2,
                                    modifier = Modifier.align(Alignment.End)
                                ) {
                                    Text(stringResource(R.string.reader_jump_btn))
                                }
                                if (hasPerformedBookSearch && bookSearchResults.isEmpty()) {
                                    Text(
                                        text = stringResource(R.string.reader_search_empty),
                                        fontSize = tanweerTextSize(12f),
                                        color = TextSecondary
                                    )
                                } else if (bookSearchResults.isNotEmpty()) {
                                    LazyColumn(modifier = Modifier.heightIn(max = 220.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                        items(bookSearchResults, key = { it.id }) { hit ->
                                            Surface(
                                                color = GlassSurface,
                                                shape = RoundedCornerShape(10.dp),
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .clickable {
                                                        navigateToPage(hit.pageIndex)
                                                        isBookSearchDialogOpen = false
                                                    }
                                            ) {
                                                Column(modifier = Modifier.padding(10.dp)) {
                                                    Text(
                                                        text = stringResource(R.string.pdf_reader_page_count, hit.pageIndex + 1, totalPages),
                                                        fontSize = tanweerTextSize(11f),
                                                        color = CyanAccent,
                                                        fontWeight = FontWeight.Bold
                                                    )
                                                    Text(
                                                        text = hit.extractedText.take(120),
                                                        fontSize = tanweerTextSize(11f),
                                                        color = TextSecondary,
                                                        maxLines = 2,
                                                        overflow = TextOverflow.Ellipsis
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        },
                        confirmButton = {
                            TextButton(onClick = { isBookSearchDialogOpen = false }) {
                                Text(stringResource(R.string.common_cancel))
                            }
                        }
                    )
                }
            }
        }
    }
}

// -------------------------------------------------------------
// TOP READER APP BAR
// Keep the title and reading metadata in a flexible column. Secondary actions live
// in an overflow menu so compact phones never have to squeeze six 34dp buttons.
@Composable
fun TopReaderBar(
    book: BookItem,
    currentPage: Int,
    totalPages: Int,
    sessionReadingSeconds: Long,
    isDrawingMode: Boolean,
    showAnnotationsLayer: Boolean = true,
    onBack: () -> Unit,
    onToggleDrawing: () -> Unit,
    onToggleAnnotationsLayer: () -> Unit = {},
    onOpenSettings: () -> Unit,
    onOpenBookmarks: () -> Unit,
    onOpenNotes: () -> Unit,
    onOpenStudyTools: () -> Unit,
    onOpenThumbnails: () -> Unit,
    onOpenBookInfo: () -> Unit,
    onOpenToc: () -> Unit = {},
    onOpenSearch: () -> Unit = {},
    onOpenJumpPage: () -> Unit = {}
) {
    var isToolsMenuExpanded by remember { mutableStateOf(false) }
    val backContentDescription = stringResource(R.string.pdf_reader_back_to_library)
    val moreToolsContentDescription = stringResource(R.string.pdf_reader_more_tools)
    val lifecycleOwner = LocalLifecycleOwner.current
    val context = LocalContext.current
    // Robolectric has no real EGL surface; use the same visual language in its Compose preview.
    val orbView = if (Build.FINGERPRINT.startsWith("robolectric", ignoreCase = true)) null
        else remember(context) { ReaderActionOrbView(context) }

    DisposableEffect(orbView, lifecycleOwner) {
        if (orbView == null) {
            onDispose { }
        } else {
            val observer = LifecycleEventObserver { _, event ->
                when (event) {
                    Lifecycle.Event.ON_RESUME -> orbView.onResume()
                    Lifecycle.Event.ON_PAUSE -> orbView.onPause()
                    else -> Unit
                }
            }
            lifecycleOwner.lifecycle.addObserver(observer)
            if (lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) orbView.onResume()
            onDispose {
                lifecycleOwner.lifecycle.removeObserver(observer)
                orbView.onPause()
            }
        }
    }
    val hrs = sessionReadingSeconds / 3600
    val mins = (sessionReadingSeconds % 3600) / 60
    val secs = sessionReadingSeconds % 60
    val timeFormatted = if (hrs > 0) {
        String.format(Locale.US, "%02d:%02d:%02d", hrs, mins, secs)
    } else {
        String.format(Locale.US, "%02d:%02d", mins, secs)
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .background(
                Brush.verticalGradient(
                    colors = listOf(Color(0xF0070B14), Color(0xCC070B14), Color.Transparent)
                )
            )
            .padding(horizontal = 12.dp, vertical = 8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            IconButton(
                onClick = onBack,
                modifier = Modifier.size(48.dp)
                    .semantics(mergeDescendants = true) { contentDescription = backContentDescription }
                    .clip(CircleShape)
                    .background(GlassSurface)
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = null,
                    tint = CyanAccent
                )
            }

            Column(
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .clickable { onOpenBookInfo() },
                verticalArrangement = Arrangement.Center
            ) {
                Text(
                    text = book.title,
                    fontSize = tanweerTextSize(13f),
                    fontWeight = FontWeight.Bold,
                    color = TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = stringResource(R.string.pdf_reader_page_count, currentPage, totalPages),
                        fontSize = tanweerTextSize(11f),
                        color = CyanAccent,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(text = "•", fontSize = tanweerTextSize(11f), color = TextMuted)
                    Text(
                        text = "⏱ $timeFormatted",
                        modifier = Modifier.weight(1f),
                        fontSize = tanweerTextSize(11f),
                        color = WarmAmber,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Box {
                Box(
                    modifier = Modifier
                        .size(50.dp)
                        .clip(CircleShape)
                        .background(Brush.radialGradient(listOf(Color(0x5537DFFF), Color(0x222D4B9A), Color.Transparent)))
                        .border(1.dp, Brush.sweepGradient(listOf(CyanAccent, PurpleAccent, WarmAmber, CyanAccent)), CircleShape)
                        .clickable { isToolsMenuExpanded = true }
                        .semantics(mergeDescendants = true) { contentDescription = moreToolsContentDescription },
                    contentAlignment = Alignment.Center
                ) {
                    if (orbView != null) {
                        AndroidView(
                            factory = { orbView },
                            update = { it.setExpanded(isToolsMenuExpanded) },
                            modifier = Modifier.size(47.dp)
                        )
                    } else {
                        ReaderOrbCanvasFallback(Modifier.size(47.dp))
                    }
                }

                DropdownMenu(
                    expanded = isToolsMenuExpanded,
                    onDismissRequest = { isToolsMenuExpanded = false },
                    modifier = Modifier.width(292.dp),
                    shape = RoundedCornerShape(26.dp),
                    containerColor = Color.Transparent,
                    tonalElevation = 0.dp,
                    shadowElevation = 18.dp
                ) {
                    Column(
                        modifier = Modifier
                            .clip(RoundedCornerShape(26.dp))
                            .background(Brush.linearGradient(listOf(Color(0xF51A2A43), Color(0xF70B1423), Color(0xF51E1638))))
                            .border(1.dp, Brush.linearGradient(listOf(CyanAccent.copy(alpha = 0.8f), PurpleAccent.copy(alpha = 0.7f))), RoundedCornerShape(26.dp))
                            .padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Box(
                                modifier = Modifier.size(38.dp).clip(RoundedCornerShape(13.dp))
                                    .background(Brush.linearGradient(listOf(CyanAccent.copy(alpha = 0.28f), PurpleAccent.copy(alpha = 0.24f)))),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(Icons.Default.AutoAwesome, contentDescription = null, tint = CyanAccent, modifier = Modifier.size(21.dp))
                            }
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(stringResource(R.string.pdf_reader_nexus_title), color = TextPrimary, fontWeight = FontWeight.Bold)
                                Text(stringResource(R.string.pdf_reader_nexus_subtitle), color = TextSecondary, fontSize = tanweerTextSize(10f))
                            }
                            Box(Modifier.size(7.dp).clip(CircleShape).background(EmeraldGreen))
                        }
                        HorizontalDivider(color = CyanAccent.copy(alpha = 0.2f), thickness = 1.dp)
                        DropdownMenuItem(
                            leadingIcon = { Icon(Icons.Default.AutoStories, contentDescription = null, tint = CyanAccent) },
                            text = { Column { Text(stringResource(R.string.pdf_reader_study_tools), color = TextPrimary, fontWeight = FontWeight.SemiBold); Text(stringResource(R.string.pdf_reader_study_tools_hint), color = TextMuted, fontSize = tanweerTextSize(10f)) } },
                            trailingIcon = { Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = null, tint = TextMuted, modifier = Modifier.size(16.dp)) },
                            onClick = { isToolsMenuExpanded = false; onOpenStudyTools() },
                            modifier = Modifier.clip(RoundedCornerShape(16.dp)).heightIn(min = 56.dp)
                        )
                        DropdownMenuItem(
                            leadingIcon = { Icon(Icons.Default.Gesture, contentDescription = null, tint = PurpleAccent) },
                            text = { Column { Text(stringResource(if (isDrawingMode) R.string.pdf_reader_disable_drawing else R.string.pdf_reader_enable_drawing), color = TextPrimary, fontWeight = FontWeight.SemiBold); Text(stringResource(R.string.pdf_reader_drawing_hint), color = TextMuted, fontSize = tanweerTextSize(10f)) } },
                            trailingIcon = { Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = null, tint = TextMuted, modifier = Modifier.size(16.dp)) },
                            onClick = { isToolsMenuExpanded = false; onToggleDrawing() },
                            modifier = Modifier.clip(RoundedCornerShape(16.dp)).heightIn(min = 56.dp)
                        )
                        DropdownMenuItem(
                            leadingIcon = { Icon(Icons.Default.GridView, contentDescription = null, tint = WarmAmber) },
                            text = { Text(stringResource(R.string.pdf_reader_thumbnails), color = TextPrimary, fontWeight = FontWeight.SemiBold) },
                            onClick = { isToolsMenuExpanded = false; onOpenThumbnails() },
                            modifier = Modifier.clip(RoundedCornerShape(16.dp)).heightIn(min = 48.dp)
                        )
                        DropdownMenuItem(
                            leadingIcon = { Icon(Icons.Default.BookmarkBorder, contentDescription = null, tint = CyanAccent) },
                            text = { Text(stringResource(R.string.pdf_reader_bookmarks), color = TextPrimary, fontWeight = FontWeight.SemiBold) },
                            onClick = { isToolsMenuExpanded = false; onOpenBookmarks() },
                            modifier = Modifier.clip(RoundedCornerShape(16.dp)).heightIn(min = 48.dp)
                        )
                        DropdownMenuItem(
                            leadingIcon = { Icon(Icons.Default.StickyNote2, contentDescription = null, tint = PurpleAccent) },
                            text = { Text(stringResource(R.string.pdf_reader_notes), color = TextPrimary, fontWeight = FontWeight.SemiBold) },
                            onClick = { isToolsMenuExpanded = false; onOpenNotes() },
                            modifier = Modifier.clip(RoundedCornerShape(16.dp)).heightIn(min = 48.dp)
                        )
                        DropdownMenuItem(
                            leadingIcon = { Icon(Icons.Default.Tune, contentDescription = null, tint = WarmAmber) },
                            text = { Text(stringResource(R.string.pdf_reader_settings), color = TextPrimary, fontWeight = FontWeight.SemiBold) },
                            onClick = { isToolsMenuExpanded = false; onOpenSettings() },
                            modifier = Modifier.clip(RoundedCornerShape(16.dp)).heightIn(min = 48.dp)
                        )
                        DropdownMenuItem(
                            leadingIcon = { Icon(if (showAnnotationsLayer) Icons.Default.Visibility else Icons.Default.VisibilityOff, contentDescription = null, tint = CyanAccent) },
                            text = { Text(stringResource(R.string.reader_toggle_annotations_cd), color = TextPrimary, fontWeight = FontWeight.SemiBold) },
                            onClick = { isToolsMenuExpanded = false; onToggleAnnotationsLayer() },
                            modifier = Modifier.clip(RoundedCornerShape(16.dp)).heightIn(min = 48.dp)
                        )
                        DropdownMenuItem(
                            leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, tint = CyanAccent) },
                            text = { Text(stringResource(R.string.reader_search_hint), color = TextPrimary, fontWeight = FontWeight.SemiBold) },
                            onClick = { isToolsMenuExpanded = false; onOpenSearch() },
                            modifier = Modifier.clip(RoundedCornerShape(16.dp)).heightIn(min = 48.dp)
                        )
                        DropdownMenuItem(
                            leadingIcon = { Icon(Icons.Default.FormatListBulleted, contentDescription = null, tint = WarmAmber) },
                            text = { Text(stringResource(R.string.reader_toc_title), color = TextPrimary, fontWeight = FontWeight.SemiBold) },
                            onClick = { isToolsMenuExpanded = false; onOpenToc() },
                            modifier = Modifier.clip(RoundedCornerShape(16.dp)).heightIn(min = 48.dp)
                        )
                        DropdownMenuItem(
                            leadingIcon = { Icon(Icons.Default.Tag, contentDescription = null, tint = PurpleAccent) },
                            text = { Text(stringResource(R.string.reader_jump_page_title), color = TextPrimary, fontWeight = FontWeight.SemiBold) },
                            onClick = { isToolsMenuExpanded = false; onOpenJumpPage() },
                            modifier = Modifier.clip(RoundedCornerShape(16.dp)).heightIn(min = 48.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ReaderOrbCanvasFallback(modifier: Modifier = Modifier) {
    val transition = rememberInfiniteTransition(label = "reader-orb-preview")
    val rotation by transition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(5200, easing = LinearEasing)),
        label = "reader-orb-preview-rotation"
    )
    val pulse by transition.animateFloat(
        initialValue = 0.82f,
        targetValue = 1.08f,
        animationSpec = infiniteRepeatable(tween(1300, easing = FastOutSlowInEasing), repeatMode = RepeatMode.Reverse),
        label = "reader-orb-preview-pulse"
    )
    Canvas(modifier = modifier) {
        val center = Offset(size.width / 2f, size.height / 2f)
        val radius = size.minDimension * 0.39f
        drawCircle(CyanAccent.copy(alpha = 0.12f), radius = radius * pulse, center = center)
        drawCircle(CyanAccent.copy(alpha = 0.7f), radius = radius, center = center, style = androidx.compose.ui.graphics.drawscope.Stroke(1.3.dp.toPx()))
        val radians = Math.toRadians(rotation.toDouble())
        val purple = Offset(center.x + kotlin.math.cos(radians).toFloat() * radius, center.y + kotlin.math.sin(radians).toFloat() * radius * 0.58f)
        val amberRadians = Math.toRadians((-rotation * 0.74f + 125f).toDouble())
        val amber = Offset(center.x + kotlin.math.cos(amberRadians).toFloat() * radius * 0.84f, center.y + kotlin.math.sin(amberRadians).toFloat() * radius * 0.78f)
        drawCircle(PurpleAccent, radius = 3.2.dp.toPx(), center = purple)
        drawCircle(WarmAmber, radius = 2.8.dp.toPx(), center = amber)
        drawCircle(Color.White, radius = 4.8.dp.toPx(), center = center)
    }
}

// -------------------------------------------------------------
// BOTTOM READER CONTROLS BAR
// -------------------------------------------------------------
@Composable
fun BottomReaderBar(
    currentPage: Int,
    totalPages: Int,
    zoomScale: Float,
    pageTurnMode: PageTurnMode,
    readingTheme: ReadingTheme,
    isAutoScrollActive: Boolean,
    isFocusRulerActive: Boolean,
    onPageChange: (Int) -> Unit,
    onPrevPage: () -> Unit,
    onNextPage: () -> Unit,
    onOpenJumpDialog: () -> Unit,
    onResetZoom: () -> Unit,
    onRotate: () -> Unit,
    onToggleAutoScroll: () -> Unit,
    onToggleFocusRuler: () -> Unit
) {
    val jumpToPageDescription = stringResource(R.string.pdf_reader_jump_to_page)
    val previousPageDescription = stringResource(R.string.pdf_reader_previous_page)
    val nextPageDescription = stringResource(R.string.pdf_reader_next_page)
    val resetZoomDescription = stringResource(R.string.pdf_reader_reset_zoom)
    val rotatePageDescription = stringResource(R.string.pdf_reader_rotate_page)
    val focusRulerDescription = stringResource(R.string.pdf_reader_focus_ruler)
    val autoScrollDescription = stringResource(R.string.pdf_reader_auto_scroll)

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .background(
                Brush.verticalGradient(
                    colors = listOf(Color.Transparent, Color(0xCC070B14), Color(0xF0070B14))
                )
            )
            .padding(horizontal = 12.dp, vertical = 8.dp)
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            // Page scrubber: navigation controls use full 48dp touch targets.
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                IconButton(
                    onClick = onPrevPage,
                    enabled = currentPage > 1,
                    modifier = Modifier.size(48.dp)
                        .semantics(mergeDescendants = true) { contentDescription = previousPageDescription }
                        .clip(CircleShape)
                        .background(GlassSurface)
                ) {
                    Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = null, tint = CyanAccent, modifier = Modifier.size(20.dp))
                }

                Slider(
                    value = currentPage.toFloat().coerceIn(1f, totalPages.coerceAtLeast(1).toFloat()),
                    onValueChange = { onPageChange(it.toInt().coerceIn(1, totalPages.coerceAtLeast(1))) },
                    valueRange = 1f..totalPages.coerceAtLeast(1).toFloat(),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .padding(horizontal = 8.dp),
                    colors = SliderDefaults.colors(
                        thumbColor = CyanAccent,
                        activeTrackColor = CyanAccent,
                        inactiveTrackColor = GlassBorderSubtle
                    )
                )

                IconButton(
                    onClick = onNextPage,
                    enabled = currentPage < totalPages,
                    modifier = Modifier.size(48.dp)
                        .semantics(mergeDescendants = true) { contentDescription = nextPageDescription }
                        .clip(CircleShape)
                        .background(GlassSurface)
                ) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null, tint = CyanAccent, modifier = Modifier.size(20.dp))
                }
            }

            // The page jump remains prominent; all auxiliary actions keep a minimum
            // 48dp target and fit without a hidden horizontal-scroll dependency.
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(GlassSurface)
                        .clickable { onOpenJumpDialog() }
                        .semantics(mergeDescendants = true) {
                            contentDescription = jumpToPageDescription
                        }
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = stringResource(R.string.pdf_reader_page_jump_label, currentPage, totalPages),
                        fontSize = tanweerTextSize(12f),
                        fontWeight = FontWeight.Bold,
                        color = CyanAccent,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                if (zoomScale > 1.05f) {
                    IconButton(
                        onClick = onResetZoom,
                        modifier = Modifier.size(48.dp)
                            .semantics(mergeDescendants = true) { contentDescription = resetZoomDescription }
                            .clip(CircleShape)
                            .background(CyanGlow)
                    ) {
                        Icon(Icons.Default.ZoomOutMap, contentDescription = null, tint = CyanAccent, modifier = Modifier.size(20.dp))
                    }
                }

                IconButton(
                    onClick = onRotate,
                    modifier = Modifier.size(48.dp)
                        .semantics(mergeDescendants = true) { contentDescription = rotatePageDescription }
                        .clip(CircleShape)
                        .background(GlassSurface)
                ) {
                    Icon(Icons.Default.RotateRight, contentDescription = null, tint = TextPrimary, modifier = Modifier.size(20.dp))
                }

                IconButton(
                    onClick = onToggleFocusRuler,
                    modifier = Modifier.size(48.dp)
                        .semantics(mergeDescendants = true) { contentDescription = focusRulerDescription }
                        .clip(CircleShape)
                        .background(if (isFocusRulerActive) CyanGlow else GlassSurface)
                ) {
                    Icon(
                        Icons.Default.LinearScale,
                        contentDescription = null,
                        tint = if (isFocusRulerActive) CyanAccent else TextPrimary,
                        modifier = Modifier.size(20.dp)
                    )
                }

                IconButton(
                    onClick = onToggleAutoScroll,
                    modifier = Modifier.size(48.dp)
                        .semantics(mergeDescendants = true) { contentDescription = autoScrollDescription }
                        .clip(CircleShape)
                        .background(if (isAutoScrollActive) AmberGlow else GlassSurface)
                ) {
                    Icon(
                        Icons.Default.FastForward,
                        contentDescription = null,
                        tint = if (isAutoScrollActive) WarmAmber else TextPrimary,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
        }
    }
}

// -------------------------------------------------------------
// STUDY TOOLS HUB SHEET (+20 PRO STUDY FEATURES)
// -------------------------------------------------------------
@Composable
fun StudyToolsHubSheet(
    isPomodoroActive: Boolean,
    pomodoroSecondsLeft: Int,
    isAudioPlaying: Boolean,
    pagesRead: Int,
    sessionPagesRead: Int,
    lifetimeUniquePages: Int,
    autoScrolledPages: Int,
    targetGoal: Int,
    sessionSeconds: Long,
    humanReadingSeconds: Long,
    totalStudySeconds: Long,
    currentPageIndex: Int,
    totalPages: Int,
    isFocusRulerActive: Boolean,
    isAutoScrollActive: Boolean,
    isWhiteNoiseActive: Boolean,
    isEyeBreakActive: Boolean,
    currentTheme: ReadingTheme,
    onTogglePomodoro: () -> Unit,
    onToggleAudio: () -> Unit,
    onSharePage: () -> Unit,
    onOpenVocab: () -> Unit,
    onOpenNotes: () -> Unit,
    onOpenBookmarks: () -> Unit,
    onOpenJumpPage: () -> Unit,
    onOpenBookInfo: () -> Unit,
    onOpenDrawing: () -> Unit,
    onToggleFocusRuler: () -> Unit,
    onToggleAutoScroll: () -> Unit,
    onToggleWhiteNoise: () -> Unit,
    onToggleEyeBreak: () -> Unit,
    onSelectTheme: (ReadingTheme) -> Unit,
    onNightPreset: (Float, Float) -> Unit,
    onExportMarkdown: () -> Unit,
    onTagExamQuestion: (String) -> Unit
) {
    val scrollState = rememberScrollState()

    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = minOf(maxHeight * 0.88f, 720.dp))
                .verticalScroll(scrollState)
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Compact header that remains readable on narrow phones.
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(
                    text = stringResource(R.string.pdf_hub_header),
                    fontSize = tanweerTextSize(14f),
                    fontWeight = FontWeight.Bold,
                    color = CyanAccent
                )
                Text(
                    text = stringResource(R.string.pdf_hub_subtitle, currentPageIndex + 1, totalPages),
                    fontSize = tanweerTextSize(11f),
                    color = TextSecondary,
                    fontWeight = FontWeight.Medium
                )
            }

        // TOOL 1 & 2: Daily Reading Goal & Live Velocity Calculator
        GlassCard(modifier = Modifier.fillMaxWidth(), backgroundColor = MidnightSurface) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text(text = stringResource(R.string.pdf_hub_goal_title), fontSize = tanweerTextSize(13f), fontWeight = FontWeight.Bold, color = TextPrimary)
                        Text(text = stringResource(R.string.pdf_stats_daily_progress, pagesRead, targetGoal), fontSize = tanweerTextSize(11f), color = TextSecondary)
                    }
                    Text(
                        text = "${((pagesRead.toFloat() / targetGoal.coerceAtLeast(1)) * 100).toInt()}%",
                        fontSize = tanweerTextSize(18f),
                        fontWeight = FontWeight.Black,
                        color = EmeraldGreen
                    )
                }
                GlassProgressBar(
                    progress = (pagesRead.toFloat() / targetGoal.coerceAtLeast(1).toFloat()).coerceIn(0f, 1f),
                    primaryColor = EmeraldGreen
                )

                // Reading velocity analytics
                val velocityPerHour = ReadingPageActivityPolicy.pagesPerHour(sessionPagesRead, humanReadingSeconds)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = stringResource(R.string.pdf_stats_reading_speed, velocityPerHour),
                        fontSize = tanweerTextSize(10f),
                        color = CyanAccent,
                        fontWeight = FontWeight.Medium
                    )
                    Text(
                        text = stringResource(R.string.pdf_hub_session_time, (sessionSeconds / 60).toInt(), (totalStudySeconds / 3600).toInt()),
                        fontSize = tanweerTextSize(10f),
                        color = WarmAmber,
                        fontWeight = FontWeight.Medium
                    )
                }
                Text(
                    text = stringResource(R.string.pdf_stats_session_pages, sessionPagesRead),
                    fontSize = tanweerTextSize(10f),
                    color = TextSecondary
                )
                Text(
                    text = stringResource(R.string.pdf_stats_auto_pages, autoScrolledPages),
                    fontSize = tanweerTextSize(10f),
                    color = WarmAmber
                )
                Text(
                    text = stringResource(R.string.pdf_stats_lifetime_pages, lifetimeUniquePages),
                    fontSize = tanweerTextSize(10f),
                    color = TextSecondary
                )
            }
        }



        // SECTION 1: Focus & Flow (Tools 3, 4, 5, 6)
        Text(text = stringResource(R.string.pdf_hub_focus_section), fontSize = tanweerTextSize(13f), fontWeight = FontWeight.Bold, color = WarmAmber)
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            // TOOL 3: Pomodoro Timer
            GlassCard(
                modifier = Modifier
                    .weight(1f)
                    .clickable { onTogglePomodoro() },
                backgroundColor = if (isPomodoroActive) RubyRed.copy(alpha = 0.25f) else GlassSurface,
                borderColor = if (isPomodoroActive) RubyRed else GlassBorderSubtle
            ) {
                Column(
                    modifier = Modifier.padding(10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(text = "🍅", fontSize = tanweerTextSize(22f))
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = if (isPomodoroActive) {
                            stringResource(
                                R.string.pdf_hub_pomodoro_active,
                                String.format(Locale.US, "%02d:%02d", pomodoroSecondsLeft / 60, pomodoroSecondsLeft % 60)
                            )
                        } else {
                            stringResource(R.string.pdf_hub_pomodoro_start)
                        },
                        fontSize = tanweerTextSize(11f),
                        fontWeight = FontWeight.Bold,
                        color = if (isPomodoroActive) RubyRed else TextPrimary,
                        textAlign = TextAlign.Center
                    )
                }
            }

            // TOOL 4: TTS Reader
            GlassCard(
                modifier = Modifier
                    .weight(1f)
                    .clickable { onToggleAudio() },
                backgroundColor = if (isAudioPlaying) CyanGlow else GlassSurface,
                borderColor = if (isAudioPlaying) CyanAccent else GlassBorderSubtle
            ) {
                Column(
                    modifier = Modifier.padding(10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(text = "🎙️", fontSize = tanweerTextSize(22f))
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = stringResource(if (isAudioPlaying) R.string.pdf_hub_tts_stop else R.string.pdf_hub_tts_start),
                        fontSize = tanweerTextSize(11f),
                        fontWeight = FontWeight.Bold,
                        color = if (isAudioPlaying) CyanAccent else TextPrimary,
                        textAlign = TextAlign.Center
                    )
                }
            }
        }

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            // TOOL 5: Focus Reading Ruler
            GlassCard(
                modifier = Modifier
                    .weight(1f)
                    .clickable { onToggleFocusRuler() },
                backgroundColor = if (isFocusRulerActive) EmeraldGreen.copy(alpha = 0.2f) else GlassSurface,
                borderColor = if (isFocusRulerActive) EmeraldGreen else GlassBorderSubtle
            ) {
                Column(
                    modifier = Modifier.padding(10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(text = "📏", fontSize = tanweerTextSize(22f))
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = stringResource(if (isFocusRulerActive) R.string.pdf_hub_ruler_hide else R.string.pdf_hub_ruler_show),
                        fontSize = tanweerTextSize(11f),
                        fontWeight = FontWeight.Bold,
                        color = if (isFocusRulerActive) EmeraldGreen else TextPrimary,
                        textAlign = TextAlign.Center
                    )
                }
            }

            // TOOL 6: Auto-Scroll Hands-Free
            GlassCard(
                modifier = Modifier
                    .weight(1f)
                    .clickable { onToggleAutoScroll() },
                backgroundColor = if (isAutoScrollActive) AmberGlow else GlassSurface,
                borderColor = if (isAutoScrollActive) WarmAmber else GlassBorderSubtle
            ) {
                Column(
                    modifier = Modifier.padding(10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(text = "⏱️", fontSize = tanweerTextSize(22f))
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = stringResource(if (isAutoScrollActive) R.string.pdf_hub_autoscroll_stop else R.string.pdf_hub_autoscroll_start),
                        fontSize = tanweerTextSize(11f),
                        fontWeight = FontWeight.Bold,
                        color = if (isAutoScrollActive) WarmAmber else TextPrimary,
                        textAlign = TextAlign.Center
                    )
                }
            }
        }

        // SECTION 2: Memory & Knowledge Mastery (Tools 7, 8, 9, 10)
        Text(text = stringResource(R.string.pdf_hub_memory_section), fontSize = tanweerTextSize(13f), fontWeight = FontWeight.Bold, color = CyanAccent)
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            // TOOL 7: Vocabulary & Lexicon
            GlassCard(
                modifier = Modifier
                    .weight(1f)
                    .clickable { onOpenVocab() },
                backgroundColor = GlassSurface
            ) {
                Column(
                    modifier = Modifier.padding(10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(text = "📖", fontSize = tanweerTextSize(22f))
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(text = stringResource(R.string.pdf_hub_vocab_tool), fontSize = tanweerTextSize(11f), fontWeight = FontWeight.Bold, color = TextPrimary, textAlign = TextAlign.Center)
                }
            }

            // TOOL 8: Formula & Notes Scratchpad
            GlassCard(
                modifier = Modifier
                    .weight(1f)
                    .clickable { onOpenNotes() },
                backgroundColor = GlassSurface
            ) {
                Column(
                    modifier = Modifier.padding(10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(text = "📝", fontSize = tanweerTextSize(22f))
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(text = stringResource(R.string.pdf_hub_notes_tool), fontSize = tanweerTextSize(11f), fontWeight = FontWeight.Bold, color = TextPrimary, textAlign = TextAlign.Center)
                }
            }
        }

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            // TOOL 9: Bookmarks Manager
            GlassCard(
                modifier = Modifier
                    .weight(1f)
                    .clickable { onOpenBookmarks() },
                backgroundColor = GlassSurface
            ) {
                Column(
                    modifier = Modifier.padding(10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(text = "🔖", fontSize = tanweerTextSize(22f))
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(text = stringResource(R.string.pdf_hub_bookmarks_tool), fontSize = tanweerTextSize(11f), fontWeight = FontWeight.Bold, color = TextPrimary, textAlign = TextAlign.Center)
                }
            }

            // TOOL 10: Freehand Pen & Highlighters
            GlassCard(
                modifier = Modifier
                    .weight(1f)
                    .clickable { onOpenDrawing() },
                backgroundColor = GlassSurface
            ) {
                Column(
                    modifier = Modifier.padding(10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(text = "✏️", fontSize = tanweerTextSize(22f))
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(text = stringResource(R.string.pdf_hub_drawing_tool), fontSize = tanweerTextSize(11f), fontWeight = FontWeight.Bold, color = TextPrimary, textAlign = TextAlign.Center)
                }
            }
        }

        // TOOL 11: Quick Exam & Ministerial Question Tagger
        Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(text = stringResource(R.string.pdf_hub_tag_heading), fontSize = tanweerTextSize(12f), color = TextSecondary, fontWeight = FontWeight.Medium)
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(
                    R.string.pdf_tag_exam_important to RubyRed,
                    R.string.pdf_tag_ministerial to WarmAmber,
                    R.string.pdf_tag_night_review to CyanAccent,
                    R.string.pdf_tag_key_def to EmeraldGreen
                ).forEach { (tagRes, tagColor) ->
                    val tag = stringResource(tagRes)
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(8.dp))
                            .background(tagColor.copy(alpha = 0.15f))
                            .border(0.5.dp, tagColor.copy(alpha = 0.6f), RoundedCornerShape(8.dp))
                            .clickable { onTagExamQuestion(tag) }
                            .padding(vertical = 7.dp, horizontal = 4.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = tag,
                            fontSize = tanweerTextSize(9f),
                            fontWeight = FontWeight.Bold,
                            color = tagColor,
                            textAlign = TextAlign.Center,
                            maxLines = 2
                        )
                    }
                }
            }
        }

        // SECTION 3: Export & Sharing (Tools 12, 13, 14, 15)
        Text(text = stringResource(R.string.pdf_hub_export_section), fontSize = tanweerTextSize(13f), fontWeight = FontWeight.Bold, color = EmeraldGreen)
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            // TOOL 12: Snapshot Share
            GlassCard(
                modifier = Modifier
                    .weight(1f)
                    .clickable { onSharePage() },
                backgroundColor = GlassSurface
            ) {
                Row(
                    modifier = Modifier.padding(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center
                ) {
                    Text(text = "📸", fontSize = tanweerTextSize(18f))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(text = stringResource(R.string.pdf_hub_share_snapshot), fontSize = tanweerTextSize(11f), fontWeight = FontWeight.Bold, color = TextPrimary)
                }
            }

            // TOOL 13: Markdown Export
            GlassCard(
                modifier = Modifier
                    .weight(1f)
                    .clickable { onExportMarkdown() },
                backgroundColor = GlassSurface
            ) {
                Row(
                    modifier = Modifier.padding(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center
                ) {
                    Text(text = "📋", fontSize = tanweerTextSize(18f))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(text = stringResource(R.string.pdf_hub_export_markdown), fontSize = tanweerTextSize(11f), fontWeight = FontWeight.Bold, color = TextPrimary)
                }
            }
        }

        // SECTION 4: Reading Themes & Eye Health (Tools 14, 15, 16, 17, 18)
        Text(text = stringResource(R.string.pdf_hub_themes_section), fontSize = tanweerTextSize(13f), fontWeight = FontWeight.Bold, color = Color(0xFFFFB74D))

        // TOOL 14: Six Reading Paper Themes
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            ReadingTheme.values().forEach { theme ->
                val isSelected = currentTheme == theme
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(theme.backgroundColor)
                        .border(1.5.dp, if (isSelected) CyanAccent else GlassBorderSubtle, RoundedCornerShape(10.dp))
                        .clickable { onSelectTheme(theme) }
                        .padding(horizontal = 10.dp, vertical = 6.dp)
                ) {
                    Text(
                        text = stringResource(theme.shortTitleRes),
                        fontSize = tanweerTextSize(11f),
                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                        color = theme.textColor
                    )
                }
            }
        }

        // TOOL 15: Fast Lighting Warmth Presets
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            GlassButton(text = stringResource(R.string.pdf_preset_natural), onClick = { onNightPreset(0f, 0f) }, size = GlassButtonSize.COMPACT, modifier = Modifier.weight(1f))
            GlassButton(text = stringResource(R.string.pdf_preset_candle), onClick = { onNightPreset(0.25f, -0.1f) }, size = GlassButtonSize.COMPACT, modifier = Modifier.weight(1f))
            GlassButton(text = stringResource(R.string.pdf_preset_dark_room), onClick = { onNightPreset(0.4f, -0.3f) }, size = GlassButtonSize.COMPACT, modifier = Modifier.weight(1f))
        }

        // TOOL 16 & 17: Eye Break Reminder & Soundscapes White Noise
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            // TOOL 16: 20-20-20 Rule Reminder
            GlassCard(
                modifier = Modifier
                    .weight(1f)
                    .clickable { onToggleEyeBreak() },
                backgroundColor = if (isEyeBreakActive) Color(0x3300E676) else GlassSurface,
                borderColor = if (isEyeBreakActive) EmeraldGreen else GlassBorderSubtle
            ) {
                Row(
                    modifier = Modifier.padding(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(text = "👁️", fontSize = tanweerTextSize(18f))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = stringResource(if (isEyeBreakActive) R.string.pdf_hub_eye_active else R.string.pdf_hub_eye_start),
                        fontSize = tanweerTextSize(10f),
                        fontWeight = FontWeight.Bold,
                        color = if (isEyeBreakActive) EmeraldGreen else TextPrimary
                    )
                }
            }

            // TOOL 17: White Noise & Soundscapes
            GlassCard(
                modifier = Modifier
                    .weight(1f)
                    .clickable { onToggleWhiteNoise() },
                backgroundColor = if (isWhiteNoiseActive) Color(0x3300E5FF) else GlassSurface,
                borderColor = if (isWhiteNoiseActive) CyanAccent else GlassBorderSubtle
            ) {
                Row(
                    modifier = Modifier.padding(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(text = "🎧", fontSize = tanweerTextSize(18f))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = stringResource(if (isWhiteNoiseActive) R.string.pdf_hub_noise_active else R.string.pdf_hub_noise_start),
                        fontSize = tanweerTextSize(10f),
                        fontWeight = FontWeight.Bold,
                        color = if (isWhiteNoiseActive) CyanAccent else TextPrimary
                    )
                }
            }
        }

        // SECTION 5: Navigation & Book Info (Tools 18, 19, 20)
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            // TOOL 18: Direct Page Jump
            GlassCard(
                modifier = Modifier
                    .weight(1f)
                    .clickable { onOpenJumpPage() },
                backgroundColor = GlassSurface
            ) {
                Row(
                    modifier = Modifier.padding(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center
                ) {
                    Text(text = "🚀", fontSize = tanweerTextSize(18f))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(text = stringResource(R.string.pdf_hub_jump_card), fontSize = tanweerTextSize(11f), fontWeight = FontWeight.Bold, color = TextPrimary)
                }
            }

            // TOOL 19 & 20: Book Card & Syllabus Details
            GlassCard(
                modifier = Modifier
                    .weight(1f)
                    .clickable { onOpenBookInfo() },
                backgroundColor = GlassSurface
            ) {
                Row(
                    modifier = Modifier.padding(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center
                ) {
                    Text(text = "ℹ️", fontSize = tanweerTextSize(18f))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(text = stringResource(R.string.pdf_hub_info_card), fontSize = tanweerTextSize(11f), fontWeight = FontWeight.Bold, color = TextPrimary)
                }
            }
        }
        }
    }
}

// -------------------------------------------------------------
// DRAWING TOOLS FLOATING TOOLBAR
// -------------------------------------------------------------
@Composable
fun DrawingToolsToolbar(
    currentColor: Color,
    currentWidth: Float,
    currentTool: DrawingToolType,
    currentLineType: DrawingLineType,
    onColorSelect: (Color) -> Unit,
    onWidthSelect: (Float) -> Unit,
    onToolSelect: (DrawingToolType) -> Unit,
    onLineTypeSelect: (DrawingLineType) -> Unit,
    onUndo: () -> Unit,
    onClearAll: () -> Unit,
    onCloseDrawing: () -> Unit
) {
    var isPaletteExpanded by remember { mutableStateOf(false) }
    var areBrushSettingsExpanded by remember { mutableStateOf(false) }
    val penColors = listOf(
        Color(0xFF00D8FF), Color(0xFF2563EB), Color(0xFF7C3AED), Color(0xFFEC4899),
        Color(0xFFEF4444), Color(0xFFF97316), Color(0xFFFACC15), Color(0xFF22C55E),
        Color(0xFF14B8A6), Color(0xFF111827), Color.White
    )
    val toolLabels = mapOf(
        DrawingToolType.PEN to R.string.pdf_drawing_pen,
        DrawingToolType.PENCIL to R.string.pdf_drawing_pencil,
        DrawingToolType.MARKER to R.string.pdf_drawing_marker,
        DrawingToolType.HIGHLIGHTER to R.string.pdf_drawing_highlighter,
        DrawingToolType.ERASER to R.string.pdf_drawing_eraser
    )
    val toolIcons = mapOf(
        DrawingToolType.PEN to Icons.Default.Create,
        DrawingToolType.PENCIL to Icons.Default.Edit,
        DrawingToolType.MARKER to Icons.Default.Brush,
        DrawingToolType.HIGHLIGHTER to Icons.Default.Highlight,
        DrawingToolType.ERASER to Icons.Default.Backspace
    )

    Column(
        modifier = Modifier
            .widthIn(max = 520.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(24.dp))
            .background(Brush.linearGradient(listOf(Color(0xF8121C2B), Color(0xEE08111F), Color(0xF0182338))))
            .border(1.dp, Brush.linearGradient(listOf(CyanAccent.copy(alpha = 0.8f), PurpleAccent.copy(alpha = 0.65f))), RoundedCornerShape(24.dp))
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            IconButton(onClick = onCloseDrawing, modifier = Modifier.size(36.dp).clip(CircleShape).background(GlassSurface)) {
                Icon(Icons.Default.Close, contentDescription = stringResource(R.string.pdf_drawing_close), tint = TextSecondary, modifier = Modifier.size(17.dp))
            }
            VerticalDivider(modifier = Modifier.height(24.dp), color = GlassBorderSubtle)
            DrawingToolType.entries.forEach { tool ->
                IconButton(
                    onClick = { onToolSelect(tool) },
                    modifier = Modifier.size(36.dp).clip(CircleShape)
                        .background(if (currentTool == tool) CyanAccent.copy(alpha = 0.24f) else Color.Transparent)
                        .border(if (currentTool == tool) 1.dp else 0.dp, if (currentTool == tool) CyanAccent else Color.Transparent, CircleShape)
                ) {
                    Icon(
                        imageVector = toolIcons.getValue(tool),
                        contentDescription = stringResource(toolLabels.getValue(tool)),
                        tint = if (currentTool == tool) CyanAccent else TextPrimary,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp)
        ) {
            IconButton(
                onClick = { isPaletteExpanded = !isPaletteExpanded; areBrushSettingsExpanded = false },
                modifier = Modifier.size(36.dp).clip(CircleShape).background(if (isPaletteExpanded) PurpleAccent.copy(alpha = 0.2f) else GlassSurface)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(Icons.Default.Palette, contentDescription = stringResource(R.string.pdf_drawing_colors), tint = TextPrimary, modifier = Modifier.size(18.dp))
                    Box(Modifier.align(Alignment.BottomEnd).padding(end = 2.dp, bottom = 1.dp).size(9.dp).clip(CircleShape).background(currentColor).border(1.dp, Color.White, CircleShape))
                }
            }
            IconButton(
                onClick = { areBrushSettingsExpanded = !areBrushSettingsExpanded; isPaletteExpanded = false },
                modifier = Modifier.size(36.dp).clip(CircleShape).background(if (areBrushSettingsExpanded) PurpleAccent.copy(alpha = 0.2f) else GlassSurface)
            ) {
                Icon(Icons.Default.Tune, contentDescription = stringResource(R.string.pdf_drawing_brush_settings), tint = TextPrimary, modifier = Modifier.size(18.dp))
            }
            Spacer(Modifier.weight(1f))
            IconButton(onClick = onUndo, modifier = Modifier.size(36.dp).clip(CircleShape).background(GlassSurface)) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.pdf_drawing_undo), tint = TextSecondary, modifier = Modifier.size(17.dp))
            }
            IconButton(onClick = onClearAll, modifier = Modifier.size(36.dp).clip(CircleShape).background(RubyRed.copy(alpha = 0.12f))) {
                Icon(Icons.Default.DeleteOutline, contentDescription = stringResource(R.string.pdf_drawing_clear_page), tint = RubyRed, modifier = Modifier.size(17.dp))
            }
        }

        AnimatedVisibility(visible = isPaletteExpanded, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
            Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Text(stringResource(R.string.pdf_drawing_colors), color = TextSecondary, fontSize = tanweerTextSize(10f), fontWeight = FontWeight.SemiBold)
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(9.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    penColors.forEach { color ->
                        Box(
                            modifier = Modifier.size(27.dp).clip(CircleShape).background(color)
                                .border(if (currentColor == color) 2.dp else 1.dp, if (currentColor == color) Color.White else GlassBorderSubtle, CircleShape)
                                .clickable { onColorSelect(color) }
                        )
                    }
                }
            }
        }

        AnimatedVisibility(visible = areBrushSettingsExpanded, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
            Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(stringResource(R.string.pdf_drawing_stroke_width), color = TextSecondary, fontSize = tanweerTextSize(10f))
                    Slider(
                        value = currentWidth.coerceIn(1f, 18f),
                        onValueChange = onWidthSelect,
                        valueRange = 1f..18f,
                        modifier = Modifier.weight(1f),
                    )
                    Text(String.format(Locale.US, "%.0f", currentWidth), color = CyanAccent, fontWeight = FontWeight.Bold, fontSize = tanweerTextSize(11f))
                }
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(stringResource(R.string.pdf_drawing_line_type), color = TextSecondary, fontSize = tanweerTextSize(10f))
                    FilterChip(
                        selected = currentLineType == DrawingLineType.SOLID,
                        onClick = { onLineTypeSelect(DrawingLineType.SOLID) },
                        label = { Text(stringResource(R.string.pdf_drawing_line_solid)) }
                    )
                    FilterChip(
                        selected = currentLineType == DrawingLineType.DASHED,
                        onClick = { onLineTypeSelect(DrawingLineType.DASHED) },
                        label = { Text(stringResource(R.string.pdf_drawing_line_dashed)) }
                    )
                    FilterChip(
                        selected = currentLineType == DrawingLineType.DOTTED,
                        onClick = { onLineTypeSelect(DrawingLineType.DOTTED) },
                        label = { Text(stringResource(R.string.pdf_drawing_line_dotted)) }
                    )
                }
            }
        }
    }
}

// -------------------------------------------------------------
// THUMBNAILS GRID SHEET
// -------------------------------------------------------------
@Composable
fun ThumbnailsGridSheet(
    pdfManager: PdfBookManager,
    totalPages: Int,
    currentPageIndex: Int,
    onSelectPage: (Int) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(16.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = stringResource(R.string.pdf_thumbs_title),
                fontSize = tanweerTextSize(16f),
                fontWeight = FontWeight.Bold,
                color = CyanAccent
            )
            GlassPill(text = stringResource(R.string.pdf_thumbs_count_pill, totalPages), color = WarmAmber, bgColor = AmberGlow)
        }

        Spacer(modifier = Modifier.height(14.dp))

        LazyVerticalGrid(
            columns = GridCells.Adaptive(minSize = 100.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 480.dp)
        ) {
            items(totalPages) { pageIdx ->
                val isCurrent = pageIdx == currentPageIndex
                var thumbBitmap by remember(pageIdx) { mutableStateOf<Bitmap?>(null) }

                LaunchedEffect(pageIdx) {
                    thumbBitmap = pdfManager.renderPage(pageIdx, targetWidth = 240, targetHeight = 340)
                }

                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier
                        .clip(RoundedCornerShape(12.dp))
                        .background(if (isCurrent) CyanGlow else GlassSurface)
                        .border(
                            1.5.dp,
                            if (isCurrent) CyanAccent else GlassBorderSubtle,
                            RoundedCornerShape(12.dp)
                        )
                        .clickable { onSelectPage(pageIdx) }
                        .padding(6.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(130.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(Color.White),
                        contentAlignment = Alignment.Center
                    ) {
                        if (thumbBitmap != null) {
                            androidx.compose.foundation.Image(
                                bitmap = thumbBitmap!!.asImageBitmap(),
                                contentDescription = stringResource(R.string.pdf_page_number_label, pageIdx + 1),
                                modifier = Modifier.fillMaxSize()
                            )
                        } else {
                            CircularProgressIndicator(
                                modifier = Modifier.size(24.dp),
                                color = CyanAccent,
                                strokeWidth = 2.dp
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(6.dp))

                    Text(
                        text = stringResource(R.string.pdf_page_number_label, pageIdx + 1),
                        fontSize = tanweerTextSize(12f),
                        fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Medium,
                        color = if (isCurrent) CyanAccent else TextPrimary
                    )
                }
            }
        }
    }
}

// -------------------------------------------------------------
// SETTINGS & READING CUSTOMIZATION SHEET
// -------------------------------------------------------------
@Composable
fun ReaderSettingsSheet(
    readingTheme: ReadingTheme,
    pageTurnMode: PageTurnMode,
    blueLightFilter: Float,
    brightnessOverlay: Float,
    isKeepScreenAwake: Boolean,
    isWatermarkEnabled: Boolean,
    autoScrollSpeed: Int,
    onThemeSelect: (ReadingTheme) -> Unit,
    onModeSelect: (PageTurnMode) -> Unit,
    onBlueLightChange: (Float) -> Unit,
    onBrightnessChange: (Float) -> Unit,
    onKeepScreenAwakeChange: (Boolean) -> Unit,
    onWatermarkChange: (Boolean) -> Unit,
    onAutoScrollSpeedChange: (Int) -> Unit
) {
    LazyColumn(
        modifier = Modifier
            .fillMaxWidth()
            .padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        item {
            Text(
                text = stringResource(R.string.pdf_settings_sheet_title),
                fontSize = tanweerTextSize(17f),
                fontWeight = FontWeight.Bold,
                color = CyanAccent
            )
        }

        // Themes
        item {
            Text(text = stringResource(R.string.pdf_settings_theme_label), fontSize = tanweerTextSize(13f), color = TextSecondary)
            Spacer(modifier = Modifier.height(8.dp))
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(ReadingTheme.values()) { theme ->
                    val isSelected = readingTheme == theme
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(12.dp))
                            .background(if (isSelected) CyanGlow else GlassSurface)
                            .border(1.dp, if (isSelected) CyanAccent else GlassBorderSubtle, RoundedCornerShape(12.dp))
                            .clickable { onThemeSelect(theme) }
                            .padding(horizontal = 12.dp, vertical = 8.dp)
                    ) {
                        Text(
                            text = stringResource(theme.titleRes),
                            fontSize = tanweerTextSize(12f),
                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                            color = if (isSelected) CyanAccent else TextPrimary
                        )
                    }
                }
            }
        }

        // Page Turn Transition Mode
        item {
            Text(text = stringResource(R.string.pdf_settings_turn_mode_label), fontSize = tanweerTextSize(13f), color = TextSecondary)
            Spacer(modifier = Modifier.height(8.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(12.dp))
                        .background(if (pageTurnMode == PageTurnMode.CANVAS_CURL_3D) CyanGlow else GlassSurface)
                        .border(1.dp, if (pageTurnMode == PageTurnMode.CANVAS_CURL_3D) CyanAccent else GlassBorderSubtle, RoundedCornerShape(12.dp))
                        .clickable { onModeSelect(PageTurnMode.CANVAS_CURL_3D) }
                        .padding(vertical = 10.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(text = stringResource(R.string.pdf_settings_mode_3d), fontSize = tanweerTextSize(12f), fontWeight = FontWeight.Bold, color = TextPrimary)
                }
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(12.dp))
                        .background(if (pageTurnMode == PageTurnMode.HORIZONTAL_SLIDE) CyanGlow else GlassSurface)
                        .border(1.dp, if (pageTurnMode == PageTurnMode.HORIZONTAL_SLIDE) CyanAccent else GlassBorderSubtle, RoundedCornerShape(12.dp))
                        .clickable { onModeSelect(PageTurnMode.HORIZONTAL_SLIDE) }
                        .padding(vertical = 10.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(text = stringResource(R.string.pdf_settings_mode_slide), fontSize = tanweerTextSize(12f), fontWeight = FontWeight.Bold, color = TextPrimary)
                }
            }
        }

        // Blue Light Filter Slider
        item {
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(text = stringResource(R.string.pdf_settings_blue_light), fontSize = tanweerTextSize(13f), color = TextSecondary)
                    Text(text = "${(blueLightFilter * 200).toInt()}%", fontSize = tanweerTextSize(13f), color = WarmAmber, fontWeight = FontWeight.Bold)
                }
                Slider(
                    value = blueLightFilter,
                    onValueChange = onBlueLightChange,
                    valueRange = 0f..0.45f,
                    colors = SliderDefaults.colors(thumbColor = WarmAmber, activeTrackColor = WarmAmber)
                )
            }
        }

        // Custom Brightness Slider
        item {
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(text = stringResource(R.string.pdf_settings_brightness), fontSize = tanweerTextSize(13f), color = TextSecondary)
                    Text(text = "${(brightnessOverlay * 100).toInt()}%", fontSize = tanweerTextSize(13f), color = CyanAccent, fontWeight = FontWeight.Bold)
                }
                Slider(
                    value = brightnessOverlay,
                    onValueChange = onBrightnessChange,
                    valueRange = -0.4f..0.4f,
                    colors = SliderDefaults.colors(thumbColor = CyanAccent, activeTrackColor = CyanAccent)
                )
            }
        }

        // Keep Screen Awake & Watermark Toggles
        item {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text(text = stringResource(R.string.pdf_settings_keep_awake), fontSize = tanweerTextSize(13f), color = TextPrimary)
                Switch(
                    checked = isKeepScreenAwake,
                    onCheckedChange = onKeepScreenAwakeChange,
                    colors = SwitchDefaults.colors(checkedThumbColor = CyanAccent, checkedTrackColor = CyanGlow)
                )
            }
        }

        item {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text(text = stringResource(R.string.pdf_settings_watermark), fontSize = tanweerTextSize(13f), color = TextPrimary)
                Switch(
                    checked = isWatermarkEnabled,
                    onCheckedChange = onWatermarkChange,
                    colors = SwitchDefaults.colors(checkedThumbColor = CyanAccent, checkedTrackColor = CyanGlow)
                )
            }
        }
    }
}

// -------------------------------------------------------------
// BOOKMARKS SHEET
// -------------------------------------------------------------
@Composable
fun BookmarksSheet(
    bookmarks: List<PageBookmark>,
    onSelectBookmark: (Int) -> Unit,
    onDeleteBookmark: (String) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(18.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(text = stringResource(R.string.pdf_bookmarks_sheet_title), fontSize = tanweerTextSize(16f), fontWeight = FontWeight.Bold, color = WarmAmber)
            GlassPill(text = stringResource(R.string.pdf_bookmarks_count_pill, bookmarks.size), color = WarmAmber, bgColor = AmberGlow)
        }

        Spacer(modifier = Modifier.height(14.dp))

        if (bookmarks.isEmpty()) {
            EmptyStateGlass(
                title = stringResource(R.string.pdf_bookmarks_empty_title),
                subtitle = stringResource(R.string.pdf_bookmarks_empty_sub),
                icon = "🔖"
            )
        } else {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(bookmarks, key = { it.id }) { bm ->
                    GlassCard(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onSelectBookmark(bm.pageIndex) },
                        backgroundColor = MidnightSurface
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(text = "🔖", fontSize = tanweerTextSize(18f))
                                Spacer(modifier = Modifier.width(10.dp))
                                Column {
                                    Text(text = bm.title, fontSize = tanweerTextSize(14f), fontWeight = FontWeight.Bold, color = TextPrimary)
                                    Text(text = stringResource(R.string.pdf_bookmarks_jump_sub, bm.pageIndex + 1), fontSize = tanweerTextSize(11f), color = CyanAccent)
                                }
                            }
                            IconButton(onClick = { onDeleteBookmark(bm.id) }) {
                                Icon(Icons.Default.DeleteOutline, contentDescription = stringResource(R.string.pdf_bookmarks_delete_cd), tint = RubyRed)
                            }
                        }
                    }
                }
            }
        }
    }
}

// -------------------------------------------------------------
// STUDY NOTES SHEET
// -------------------------------------------------------------
@Composable
fun StudyNotesSheet(
    currentPage: Int,
    notes: List<PageStudyNote>,
    onAddNote: suspend (String, String) -> Unit,
    onDeleteNote: (String) -> Unit
) {
    val context = LocalContext.current
    var newNoteText by remember { mutableStateOf("") }
    var pendingNoteId by remember { mutableStateOf<String?>(null) }
    var isSavingNote by remember { mutableStateOf(false) }
    var saveError by remember { mutableStateOf<String?>(null) }
    val saveScope = rememberCoroutineScope()
    val currentPageNotes = notes.filter { it.pageIndex == currentPage }.distinctBy { it.id }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(text = stringResource(R.string.pdf_notes_sheet_title, currentPage + 1), fontSize = tanweerTextSize(16f), fontWeight = FontWeight.Bold, color = CyanAccent)
            GlassPill(text = stringResource(R.string.pdf_notes_count_pill, currentPageNotes.size), color = CyanAccent, bgColor = CyanGlow)
        }

        // Add Note Input
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            GlassTextField(
                value = newNoteText,
                onValueChange = { updatedText ->
                    if (!isSavingNote) {
                        if (updatedText != newNoteText) pendingNoteId = null
                        newNoteText = updatedText
                        saveError = null
                    }
                },
                label = "",
                placeholder = stringResource(R.string.pdf_notes_placeholder),
                isError = saveError != null,
                errorMessage = saveError,
                modifier = Modifier.weight(1f)
            )
            Spacer(modifier = Modifier.width(8.dp))
            GlassButton(
                text = stringResource(if (isSavingNote) R.string.pdf_notes_saving_btn else R.string.pdf_notes_save_btn),
                enabled = newNoteText.isNotBlank() && !isSavingNote,
                onClick = {
                    val noteToSave = newNoteText.trim()
                    if (noteToSave.isNotEmpty() && !isSavingNote) {
                        val requestId = pendingNoteId ?: "note_${java.util.UUID.randomUUID()}".also {
                            pendingNoteId = it
                        }
                        saveScope.launch {
                            isSavingNote = true
                            saveError = null
                            try {
                                onAddNote(requestId, noteToSave)
                                newNoteText = ""
                                pendingNoteId = null
                            } catch (error: Exception) {
                                if (error is CancellationException && error !is TimeoutCancellationException) throw error
                                saveError = context.getString(R.string.pdf_notes_save_error)
                            } finally {
                                isSavingNote = false
                            }
                        }
                    }
                },
                modifier = Modifier.height(48.dp)
            )
        }

        if (currentPageNotes.isEmpty()) {
            EmptyStateGlass(
                title = stringResource(R.string.pdf_notes_empty_title),
                subtitle = stringResource(R.string.pdf_notes_empty_sub),
                icon = "💡"
            )
        } else {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(currentPageNotes, key = { it.id }) { note ->
                    GlassCard(modifier = Modifier.fillMaxWidth(), backgroundColor = MidnightSurface) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.Top
                        ) {
                            Text(text = note.noteText, fontSize = tanweerTextSize(13f), color = TextPrimary, modifier = Modifier.weight(1f))
                            IconButton(onClick = { onDeleteNote(note.id) }, modifier = Modifier.size(28.dp)) {
                                Icon(Icons.Default.DeleteOutline, contentDescription = stringResource(R.string.pdf_delete_cd), tint = RubyRed, modifier = Modifier.size(16.dp))
                            }
                        }
                    }
                }
            }
        }
    }
}

// -------------------------------------------------------------
// VOCABULARY GLOSSARY SHEET
// -------------------------------------------------------------
@Composable
fun VocabularySheet(
    currentPage: Int,
    vocabList: List<PageVocabulary>,
    onAddVocab: (String, String) -> Unit,
    onDeleteVocab: (String) -> Unit
) {
    var word by remember { mutableStateOf("") }
    var meaning by remember { mutableStateOf("") }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(text = stringResource(R.string.pdf_vocab_sheet_title), fontSize = tanweerTextSize(16f), fontWeight = FontWeight.Bold, color = CyanAccent)
            GlassPill(text = stringResource(R.string.pdf_vocab_count_pill, vocabList.size), color = WarmAmber, bgColor = AmberGlow)
        }

        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            GlassTextField(value = word, onValueChange = { word = it }, label = stringResource(R.string.pdf_vocab_word_label), placeholder = stringResource(R.string.pdf_vocab_word_placeholder))
            GlassTextField(value = meaning, onValueChange = { meaning = it }, label = stringResource(R.string.pdf_vocab_meaning_label), placeholder = stringResource(R.string.pdf_vocab_meaning_placeholder))
            GlassButton(
                text = stringResource(R.string.pdf_vocab_add_btn),
                enabled = word.isNotBlank() && meaning.isNotBlank(),
                onClick = {
                    onAddVocab(word.trim(), meaning.trim())
                    word = ""
                    meaning = ""
                },
                modifier = Modifier.fillMaxWidth()
            )
        }

        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(vocabList, key = { it.id }) { item ->
                GlassCard(modifier = Modifier.fillMaxWidth(), backgroundColor = MidnightSurface) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(text = item.word, fontSize = tanweerTextSize(14f), fontWeight = FontWeight.Bold, color = CyanAccent)
                            Text(text = item.meaning, fontSize = tanweerTextSize(12f), color = TextPrimary)
                        }
                        IconButton(onClick = { onDeleteVocab(item.id) }) {
                            Icon(Icons.Default.DeleteOutline, contentDescription = stringResource(R.string.pdf_delete_cd), tint = RubyRed)
                        }
                    }
                }
            }
        }
    }
}

// -------------------------------------------------------------
// JUMP TO PAGE DIALOG
// -------------------------------------------------------------
@Composable
fun JumpToPageDialog(
    totalPages: Int,
    currentPage: Int,
    onJump: (Int) -> Unit,
    onDismiss: () -> Unit
) {
    var targetPageText by remember { mutableStateOf("$currentPage") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(text = stringResource(R.string.pdf_jump_dialog_title), fontSize = tanweerTextSize(17f), fontWeight = FontWeight.Bold, color = CyanAccent)
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(text = stringResource(R.string.pdf_jump_dialog_prompt, totalPages), fontSize = tanweerTextSize(13f), color = TextSecondary)
                GlassTextField(
                    value = targetPageText,
                    onValueChange = { targetPageText = it.filter { char -> char.isDigit() } },
                    label = "",
                    placeholder = stringResource(R.string.pdf_jump_dialog_placeholder)
                )
            }
        },
        confirmButton = {
            GlassButton(
                text = stringResource(R.string.pdf_jump_dialog_btn),
                onClick = {
                    val page = targetPageText.toIntOrNull() ?: currentPage
                    onJump(page)
                }
            )
        },
        dismissButton = {
            GlassOutlinedButton(text = stringResource(R.string.pdf_jump_dialog_cancel), onClick = onDismiss)
        },
        containerColor = MidnightSurface
    )
}

// -------------------------------------------------------------
// BOOK INFO DIALOG
// -------------------------------------------------------------
@Composable
fun BookInfoDialog(
    book: BookItem,
    totalPages: Int,
    readingTimeSeconds: Long,
    onDismiss: () -> Unit
) {
    val minutes = readingTimeSeconds / 60
    val secs = readingTimeSeconds % 60
    val timeFormatted = String.format(Locale.US, "%02d:%02d", minutes, secs)

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(text = stringResource(R.string.pdf_info_dialog_title), fontSize = tanweerTextSize(17f), fontWeight = FontWeight.Bold, color = CyanAccent)
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(text = stringResource(R.string.pdf_info_title, book.title), fontSize = tanweerTextSize(14f), fontWeight = FontWeight.Bold, color = TextPrimary)
                Text(text = stringResource(R.string.pdf_info_subject, book.subjectName), fontSize = tanweerTextSize(13f), color = CyanAccent)
                Text(text = stringResource(R.string.pdf_info_grade, SchoolHierarchy.getGradeName(book.gradeId)), fontSize = tanweerTextSize(13f), color = TextSecondary)
                Text(text = stringResource(R.string.pdf_info_edition, book.edition ?: stringResource(R.string.pdf_info_edition_default)), fontSize = tanweerTextSize(13f), color = TextSecondary)
                Text(text = stringResource(R.string.pdf_info_total_pages, totalPages), fontSize = tanweerTextSize(13f), color = TextSecondary)
                Text(text = stringResource(R.string.pdf_info_file_size, book.fileSizeMb.toString()), fontSize = tanweerTextSize(13f), color = TextSecondary)
                Text(text = stringResource(R.string.pdf_info_study_time, timeFormatted), fontSize = tanweerTextSize(13f), color = WarmAmber, fontWeight = FontWeight.Bold)
            }
        },
        confirmButton = {
            GlassButton(text = stringResource(R.string.pdf_info_close), onClick = onDismiss)
        },
        containerColor = MidnightSurface
    )
}

// Helper to share page snapshot
private fun sharePageSnapshot(context: Context, bitmap: Bitmap, pageIndex: Int, bookTitle: String) {
    try {
        val cachePath = File(context.cacheDir, "images").apply { mkdirs() }
        val file = File(cachePath, "page_${pageIndex + 1}_snapshot.png")
        val stream = FileOutputStream(file)
        bitmap.compress(Bitmap.CompressFormat.PNG, 95, stream)
        stream.flush()
        stream.close()

        val contentUri: Uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = "image/png"
            putExtra(Intent.EXTRA_STREAM, contentUri)
            putExtra(Intent.EXTRA_TEXT, context.getString(R.string.pdf_share_page_text, bookTitle, pageIndex + 1))
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(shareIntent, context.getString(R.string.pdf_share_page_chooser)))
    } catch (e: Exception) {
        Toast.makeText(
            context,
            context.getString(R.string.pdf_share_page_error, e.localizedMessage ?: context.getString(R.string.pdf_share_unexpected_error)),
            Toast.LENGTH_SHORT
        ).show()
    }
}
