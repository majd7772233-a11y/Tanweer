package com.magd.tanweer.ui.screens.pdf

import androidx.compose.ui.graphics.Color

/** Immutable brush settings captured once when a drawing gesture begins. */
data class DrawingStrokeStyle(
    val color: Color,
    val strokeWidth: Float,
    val isHighlighter: Boolean,
    val tool: DrawingToolType = if (isHighlighter) DrawingToolType.HIGHLIGHTER else DrawingToolType.PEN,
    val lineType: DrawingLineType = DrawingLineType.SOLID,
)

/** Converts the selected drawing tool and line profile into its persisted stroke style. */
object DrawingStrokeStylePolicy {
    fun capture(
        currentPenColor: Color,
        currentPenWidth: Float,
        isHighlighter: Boolean,
    ): DrawingStrokeStyle = capture(
        currentPenColor = currentPenColor,
        currentPenWidth = currentPenWidth,
        tool = if (isHighlighter) DrawingToolType.HIGHLIGHTER else DrawingToolType.PEN,
        lineType = DrawingLineType.SOLID,
    )

    fun capture(
        currentPenColor: Color,
        currentPenWidth: Float,
        tool: DrawingToolType,
        lineType: DrawingLineType,
    ): DrawingStrokeStyle {
        val safeWidth = currentPenWidth.coerceIn(1f, 36f)
        return when (tool) {
            DrawingToolType.PEN -> DrawingStrokeStyle(currentPenColor, safeWidth, false, tool, lineType)
            DrawingToolType.PENCIL -> DrawingStrokeStyle(currentPenColor.copy(alpha = 0.78f), safeWidth * 0.78f, false, tool, lineType)
            DrawingToolType.MARKER -> DrawingStrokeStyle(currentPenColor.copy(alpha = 0.72f), safeWidth * 1.65f, false, tool, lineType)
            DrawingToolType.HIGHLIGHTER -> DrawingStrokeStyle(currentPenColor.copy(alpha = 0.38f), safeWidth * 2.6f, true, tool, DrawingLineType.SOLID)
            DrawingToolType.ERASER -> DrawingStrokeStyle(Color.Transparent, safeWidth, false, tool, DrawingLineType.SOLID)
        }
    }
}
