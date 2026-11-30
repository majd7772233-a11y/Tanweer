package com.magd.tanweer.ui.screens.pdf

import androidx.compose.ui.geometry.Offset
import kotlin.math.cos
import kotlin.math.sin

/** Maps screen-space pointer input into the same page-space used by the transformed PDF canvas. */
object DrawingCoordinatePolicy {
    fun toPageCoordinates(
        screenPosition: Offset,
        viewportWidth: Float,
        viewportHeight: Float,
        zoomScale: Float,
        panOffset: Offset,
        rotationDegrees: Float,
    ): Offset {
        val center = Offset(viewportWidth / 2f, viewportHeight / 2f)
        val scale = zoomScale.coerceAtLeast(0.0001f)
        val translated = screenPosition - panOffset - center
        val unscaled = translated / scale
        val radians = Math.toRadians(-rotationDegrees.toDouble())
        val cosine = cos(radians).toFloat()
        val sine = sin(radians).toFloat()
        return Offset(
            x = unscaled.x * cosine - unscaled.y * sine,
            y = unscaled.x * sine + unscaled.y * cosine,
        ) + center
    }

    fun toScreenCoordinates(
        pagePosition: Offset,
        viewportWidth: Float,
        viewportHeight: Float,
        zoomScale: Float,
        panOffset: Offset,
        rotationDegrees: Float,
    ): Offset {
        val center = Offset(viewportWidth / 2f, viewportHeight / 2f)
        val local = pagePosition - center
        val radians = Math.toRadians(rotationDegrees.toDouble())
        val cosine = cos(radians).toFloat()
        val sine = sin(radians).toFloat()
        val rotated = Offset(
            x = local.x * cosine - local.y * sine,
            y = local.x * sine + local.y * cosine,
        )
        return rotated * zoomScale.coerceAtLeast(0.0001f) + center + panOffset
    }
}

/** Splits freehand paths around the eraser circle and preserves every untouched segment. */
object DrawingErasePolicy {
    fun eraseAt(
        strokes: List<DrawnStroke>,
        eraserCenter: Offset,
        eraserRadius: Float,
    ): List<DrawnStroke> {
        val radius = eraserRadius.coerceAtLeast(0f)
        val radiusSquared = radius * radius
        return buildList {
            strokes.forEach { stroke ->
                if (stroke.points.isEmpty()) return@forEach
                if (stroke.points.size == 1) {
                    if (distanceSquared(stroke.points.first(), eraserCenter) > radiusSquared) add(stroke)
                    return@forEach
                }
                addAll(eraseStroke(stroke, eraserCenter, radius, radiusSquared))
            }
        }
    }

    private fun eraseStroke(
        stroke: DrawnStroke,
        center: Offset,
        radius: Float,
        radiusSquared: Float,
    ): List<DrawnStroke> {
        val fragments = mutableListOf<List<Offset>>()
        var activeFragment = mutableListOf<Offset>()
        var didErase = false

        fun finishFragment() {
            if (activeFragment.size >= 2) fragments += activeFragment.toList()
            activeFragment = mutableListOf()
        }

        for ((start, end) in stroke.points.zipWithNext()) {
            val cuts = mutableListOf(0f, 1f)
            cuts += segmentCircleIntersections(start, end, center, radius)
            val orderedCuts = cuts.distinct().sorted()
            for (index in 0 until orderedCuts.lastIndex) {
                val t0 = orderedCuts[index]
                val t1 = orderedCuts[index + 1]
                if (t1 - t0 <= 0.00001f) continue
                val midpoint = pointOnSegment(start, end, (t0 + t1) / 2f)
                if (distanceSquared(midpoint, center) <= radiusSquared) {
                    didErase = true
                    finishFragment()
                    continue
                }

                val outsideStart = pointOnSegment(start, end, t0)
                val outsideEnd = pointOnSegment(start, end, t1)
                if (activeFragment.isEmpty()) {
                    activeFragment.add(outsideStart)
                } else if (distanceSquared(activeFragment.last(), outsideStart) > 0.01f) {
                    finishFragment()
                    activeFragment.add(outsideStart)
                }
                if (distanceSquared(activeFragment.last(), outsideEnd) > 0.0001f) {
                    activeFragment.add(outsideEnd)
                }
            }
        }
        finishFragment()

        if (!didErase) return listOf(stroke)
        return fragments.map { points -> stroke.copy(points = points) }
    }

    private fun segmentCircleIntersections(
        start: Offset,
        end: Offset,
        center: Offset,
        radius: Float,
    ): List<Float> {
        val direction = end - start
        val relative = start - center
        val a = direction.x * direction.x + direction.y * direction.y
        if (a <= 0.000001f) return emptyList()
        val b = 2f * (relative.x * direction.x + relative.y * direction.y)
        val c = relative.x * relative.x + relative.y * relative.y - radius * radius
        val discriminant = b * b - 4f * a * c
        if (discriminant <= 0f) return emptyList()
        val root = kotlin.math.sqrt(discriminant)
        return listOf((-b - root) / (2f * a), (-b + root) / (2f * a))
            .filter { it > 0f && it < 1f }
    }

    private fun pointOnSegment(start: Offset, end: Offset, fraction: Float): Offset =
        start + (end - start) * fraction

    private fun distanceSquared(first: Offset, second: Offset): Float {
        val delta = first - second
        return delta.x * delta.x + delta.y * delta.y
    }
}
