package com.magd.tanweer.ui.screens

import android.graphics.Bitmap
import android.net.Uri
import com.magd.tanweer.util.ProcessedPageResult
import java.util.UUID

data class LessonScanPage(
    val id: String = UUID.randomUUID().toString(),
    val uri: Uri? = null,
    val rawBitmap: Bitmap? = null,
    val processedResult: ProcessedPageResult? = null,
    val displayBitmap: Bitmap? = null,
    val rotation: Float = 0f,
    val autoEnhance: Boolean = true,
    val blackAndWhite: Boolean = false,
    val cropInsetFraction: Float = 0f,
    val isProcessing: Boolean = false
)
