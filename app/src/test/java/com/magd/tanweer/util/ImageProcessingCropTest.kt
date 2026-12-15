package com.magd.tanweer.util

import android.graphics.Bitmap
import androidx.test.core.app.ApplicationProvider
import android.content.Context
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ImageProcessingCropTest {
    @Test
    fun symmetricCropIsAppliedBeforeImageIsSaved() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val original = Bitmap.createBitmap(1000, 600, Bitmap.Config.ARGB_8888)

        val result = ImageProcessingUtils.loadAndProcessImage(
            context = context,
            uri = null,
            rawBitmap = original,
            autoEnhance = false,
            contrast = 1f,
            brightness = 0f,
            maxDimension = 2048,
            quality = 90,
            cropInsetFraction = 0.1f
        )

        assertNotNull(result)
        assertEquals(800, result!!.width)
        assertEquals(480, result.height)
        ImageProcessingUtils.deleteProcessedDraftFile(context, result.file.absolutePath)
        original.recycle()
    }

    @Test
    fun cropAmountIsClampedToTheSupportedSafeRange() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val original = Bitmap.createBitmap(1000, 600, Bitmap.Config.ARGB_8888)

        val result = ImageProcessingUtils.loadAndProcessImage(
            context = context,
            uri = null,
            rawBitmap = original,
            autoEnhance = false,
            contrast = 1f,
            brightness = 0f,
            maxDimension = 2048,
            quality = 90,
            cropInsetFraction = 0.9f
        )

        assertNotNull(result)
        assertEquals(440, result!!.width)
        assertEquals(264, result.height)
        ImageProcessingUtils.deleteProcessedDraftFile(context, result.file.absolutePath)
        original.recycle()
    }
}