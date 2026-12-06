package com.magd.tanweer.ui.screens.pdf

import androidx.compose.ui.geometry.Offset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DrawingInteractionPolicyTest {
    @Test
    fun inverseTransformReturnsPagePointAtDefaultZoom() {
        val pagePoint = Offset(120f, 240f)
        val screenPoint = DrawingCoordinatePolicy.toScreenCoordinates(pagePoint, 400f, 800f, 1f, Offset.Zero, 0f)
        assertEquals(pagePoint, DrawingCoordinatePolicy.toPageCoordinates(screenPoint, 400f, 800f, 1f, Offset.Zero, 0f))
    }

    @Test
    fun inverseTransformCompensatesForZoomAndPan() {
        val pagePoint = Offset(120f, 240f)
        val pan = Offset(34f, -28f)
        val screenPoint = DrawingCoordinatePolicy.toScreenCoordinates(pagePoint, 400f, 800f, 2.5f, pan, 0f)
        val mapped = DrawingCoordinatePolicy.toPageCoordinates(screenPoint, 400f, 800f, 2.5f, pan, 0f)
        assertEquals(pagePoint.x, mapped.x, 0.001f)
        assertEquals(pagePoint.y, mapped.y, 0.001f)
    }

    @Test
    fun inverseTransformCompensatesForZoomPanAndRotation() {
        val pagePoint = Offset(86f, 315f)
        val pan = Offset(-22f, 41f)
        val screenPoint = DrawingCoordinatePolicy.toScreenCoordinates(pagePoint, 500f, 700f, 1.8f, pan, 27f)
        val mapped = DrawingCoordinatePolicy.toPageCoordinates(screenPoint, 500f, 700f, 1.8f, pan, 27f)
        assertEquals(pagePoint.x, mapped.x, 0.001f)
        assertEquals(pagePoint.y, mapped.y, 0.001f)
    }

    @Test
    fun eraserSplitsOnlyTheTouchedStrokeAndPreservesItsUntouchedSegments() {
        val crossed = DrawnStroke(listOf(Offset(0f, 0f), Offset(100f, 0f)), androidx.compose.ui.graphics.Color.Red, 4f)
        val untouched = DrawnStroke(listOf(Offset(0f, 50f), Offset(100f, 50f)), androidx.compose.ui.graphics.Color.Blue, 4f)
        val remaining = DrawingErasePolicy.eraseAt(listOf(crossed, untouched), Offset(50f, 2f), 5f)
        assertEquals(3, remaining.size)
        assertEquals(0f, remaining[0].points.first().x, 0.001f)
        assertTrue(remaining[0].points.last().x < 50f)
        assertTrue(remaining[1].points.first().x > 50f)
        assertEquals(100f, remaining[1].points.last().x, 0.001f)
        assertEquals(untouched, remaining[2])
    }

    @Test
    fun eraserRemovesSinglePointStrokeWhenTouched() {
        val dot = DrawnStroke(listOf(Offset(12f, 12f)), androidx.compose.ui.graphics.Color.Red, 4f)
        val remaining = DrawingErasePolicy.eraseAt(listOf(dot), Offset(14f, 12f), 3f)
        assertTrue(remaining.isEmpty())
    }
}
