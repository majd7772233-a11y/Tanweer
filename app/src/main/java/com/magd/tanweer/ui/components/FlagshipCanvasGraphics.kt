package com.magd.tanweer.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.magd.tanweer.ui.theme.CyanAccent
import com.magd.tanweer.ui.theme.ElectricBlue
import com.magd.tanweer.ui.theme.EmeraldGreen
import com.magd.tanweer.ui.theme.GlassBorderSubtle
import com.magd.tanweer.ui.theme.GlassSurface
import com.magd.tanweer.ui.theme.MidnightSurface
import com.magd.tanweer.ui.theme.PurpleAccent
import com.magd.tanweer.ui.theme.RubyRed
import com.magd.tanweer.ui.theme.WarmAmber
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Multi-color glassmorphic card with an upper luminous spectral highlight and subtle Canvas halo.
 */
@Composable
fun ColorfulGlassCard(
    accentColor: Color,
    secondaryColor: Color = accentColor,
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 22.dp,
    onClick: (() -> Unit)? = null,
    contentPadding: Dp = 16.dp,
    content: @Composable BoxScope.() -> Unit
) {
    val shape = RoundedCornerShape(cornerRadius)
    val base = modifier
        .clip(shape)
        .background(
            brush = Brush.linearGradient(
                colors = listOf(
                    accentColor.copy(alpha = 0.14f),
                    GlassSurface,
                    MidnightSurface.copy(alpha = 0.94f),
                    secondaryColor.copy(alpha = 0.10f)
                )
            )
        )
        .border(
            border = BorderStroke(
                1.dp,
                Brush.linearGradient(
                    colors = listOf(
                        accentColor.copy(alpha = 0.65f),
                        secondaryColor.copy(alpha = 0.30f),
                        GlassBorderSubtle
                    )
                )
            ),
            shape = shape
        )

    val interactive = if (onClick != null) base.clickable(onClick = onClick) else base

    Box(modifier = interactive) {
        Canvas(modifier = Modifier.matchParentSize()) {
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(accentColor.copy(alpha = 0.16f), Color.Transparent),
                    center = Offset(size.width * 0.12f, size.height * 0.12f),
                    radius = size.maxDimension * 0.55f
                ),
                radius = size.maxDimension * 0.55f,
                center = Offset(size.width * 0.12f, size.height * 0.12f)
            )
        }
        Box(
            modifier = Modifier.padding(contentPadding),
            content = content
        )
    }
}

/**
 * Animated spectral Canvas constellation backdrop behind the About OpenGL prism stage.
 */
@Composable
fun AboutAuroraCanvasBackdrop(modifier: Modifier = Modifier) {
    val infiniteTransition = rememberInfiniteTransition(label = "about-aurora")
    val phase by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 14000, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "aurora-angle"
    )

    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val cx = w / 2f
        val cy = h / 2f

        // Layered chromatic radial nebulas
        val blobs = listOf(
            Triple(Offset(w * 0.18f, h * 0.25f), ElectricBlue, 0.24f),
            Triple(Offset(w * 0.82f, h * 0.24f), EmeraldGreen, 0.20f),
            Triple(Offset(w * 0.22f, h * 0.78f), WarmAmber, 0.18f),
            Triple(Offset(w * 0.80f, h * 0.76f), RubyRed, 0.18f)
        )
        blobs.forEach { (center, color, alpha) ->
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(color.copy(alpha = alpha), Color.Transparent),
                    center = center,
                    radius = w * 0.48f
                ),
                radius = w * 0.48f,
                center = center
            )
        }

        // Precision orbital grid arcs
        rotate(degrees = phase * 0.25f, pivot = Offset(cx, cy)) {
            drawArc(
                brush = Brush.sweepGradient(
                    listOf(CyanAccent, ElectricBlue, EmeraldGreen, WarmAmber, RubyRed, CyanAccent)
                ),
                startAngle = 0f,
                sweepAngle = 290f,
                useCenter = false,
                topLeft = Offset(cx - h * 0.40f, cy - h * 0.40f),
                size = Size(h * 0.80f, h * 0.80f),
                style = Stroke(width = 1.6.dp.toPx(), cap = StrokeCap.Round)
            )
        }
        rotate(degrees = -phase * 0.35f, pivot = Offset(cx, cy)) {
            drawArc(
                color = PurpleAccent.copy(alpha = 0.45f),
                startAngle = 35f,
                sweepAngle = 210f,
                useCenter = false,
                topLeft = Offset(cx - h * 0.33f, cy - h * 0.33f),
                size = Size(h * 0.66f, h * 0.66f),
                style = Stroke(width = 1.2.dp.toPx(), cap = StrokeCap.Round)
            )
        }
    }
}

/**
 * Custom Canvas geometric emblem used in PrivacyScreen, SimulationsScreen, Groups, and Private Chats.
 */
@Composable
fun CanvasShieldEmblem(
    modifier: Modifier = Modifier,
    primaryColor: Color = EmeraldGreen,
    secondaryColor: Color = CyanAccent
) {
    val infiniteTransition = rememberInfiniteTransition(label = "shield-pulse")
    val pulse by infiniteTransition.animateFloat(
        initialValue = 0.92f,
        targetValue = 1.06f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 2200),
            repeatMode = RepeatMode.Reverse
        ),
        label = "shield-scale"
    )

    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val cx = w / 2f
        val cy = h / 2f

        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(primaryColor.copy(alpha = 0.30f), Color.Transparent),
                center = Offset(cx, cy),
                radius = size.minDimension * 0.56f * pulse
            ),
            radius = size.minDimension * 0.56f * pulse,
            center = Offset(cx, cy)
        )

        val shield = Path().apply {
            moveTo(cx, h * 0.10f)
            lineTo(w * 0.84f, h * 0.24f)
            quadraticTo(w * 0.84f, h * 0.64f, cx, h * 0.90f)
            quadraticTo(w * 0.16f, h * 0.64f, w * 0.16f, h * 0.24f)
            close()
        }
        drawPath(
            path = shield,
            brush = Brush.linearGradient(
                colors = listOf(primaryColor.copy(alpha = 0.34f), secondaryColor.copy(alpha = 0.24f))
            )
        )
        drawPath(
            path = shield,
            brush = Brush.linearGradient(listOf(primaryColor, secondaryColor)),
            style = Stroke(width = 2.2.dp.toPx())
        )
        // Check/lock trace
        val check = Path().apply {
            moveTo(w * 0.36f, h * 0.50f)
            lineTo(w * 0.47f, h * 0.62f)
            lineTo(w * 0.66f, h * 0.38f)
        }
        drawPath(
            path = check,
            color = primaryColor,
            style = Stroke(width = 2.8.dp.toPx(), cap = StrokeCap.Round)
        )
    }
}

/**
 * Animated orbital atom Canvas graphic for the interactive Simulations Lab hero banner.
 */
@Composable
fun CanvasScienceAtomGraphic(
    modifier: Modifier = Modifier,
    primaryColor: Color = CyanAccent,
    accentColors: List<Color> = listOf(ElectricBlue, EmeraldGreen, WarmAmber, RubyRed)
) {
    val infiniteTransition = rememberInfiniteTransition(label = "atom-orbit")
    val spin by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 7000, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "atom-spin"
    )

    Canvas(modifier = modifier) {
        val cx = size.width / 2f
        val cy = size.height / 2f
        val rx = size.minDimension * 0.42f
        val ry = size.minDimension * 0.17f

        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(primaryColor.copy(alpha = 0.28f), Color.Transparent),
                center = Offset(cx, cy),
                radius = size.minDimension * 0.5f
            ),
            radius = size.minDimension * 0.5f,
            center = Offset(cx, cy)
        )

        val tilts = listOf(0f, 60f, -60f)
        tilts.forEachIndexed { idx, deg ->
            val orbitColor = accentColors[idx % accentColors.size]
            rotate(degrees = deg + spin * (if (idx % 2 == 0) 0.35f else -0.25f), pivot = Offset(cx, cy)) {
                drawOval(
                    color = orbitColor.copy(alpha = 0.65f),
                    topLeft = Offset(cx - rx, cy - ry),
                    size = Size(rx * 2f, ry * 2f),
                    style = Stroke(width = 1.6.dp.toPx())
                )
            }
            val theta = ((spin + idx * 120f) * PI / 180.0).toFloat()
            val rotRad = (deg * PI / 180.0).toFloat()
            val px = cos(theta) * rx
            val py = sin(theta) * ry
            val worldX = cx + px * cos(rotRad) - py * sin(rotRad)
            val worldY = cy + px * sin(rotRad) + py * cos(rotRad)
            drawCircle(color = orbitColor, radius = 3.5.dp.toPx(), center = Offset(worldX, worldY))
        }

        drawCircle(
            brush = Brush.radialGradient(listOf(Color.White, primaryColor)),
            radius = 5.5.dp.toPx(),
            center = Offset(cx, cy)
        )
    }
}

/**
 * Flowing dual-wave + chromatic orb Canvas banner header for Groups & Private Chats screens.
 */
@Composable
fun CanvasCommunityWaveBackdrop(
    primaryColor: Color,
    secondaryColor: Color,
    accentColor: Color = WarmAmber,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height

        drawRoundRect(
            brush = Brush.linearGradient(
                colors = listOf(
                    primaryColor.copy(alpha = 0.20f),
                    MidnightSurface.copy(alpha = 0.92f),
                    secondaryColor.copy(alpha = 0.16f)
                )
            ),
            cornerRadius = CornerRadius(22.dp.toPx())
        )

        val wave1 = Path().apply {
            moveTo(0f, h * 0.78f)
            cubicTo(w * 0.28f, h * 0.56f, w * 0.68f, h * 0.96f, w, h * 0.64f)
            lineTo(w, h)
            lineTo(0f, h)
            close()
        }
        drawPath(
            path = wave1,
            brush = Brush.horizontalGradient(
                listOf(primaryColor.copy(alpha = 0.18f), secondaryColor.copy(alpha = 0.12f))
            )
        )

        drawCircle(
            brush = Brush.radialGradient(
                listOf(accentColor.copy(alpha = 0.25f), Color.Transparent),
                center = Offset(w * 0.88f, h * 0.22f),
                radius = h * 0.65f
            ),
            radius = h * 0.65f,
            center = Offset(w * 0.88f, h * 0.22f)
        )
    }
}

/**
 * Compact geometric Canvas medallion badge (hexagon or star) for list/card headers.
 */
@Composable
fun CanvasHexMedallion(
    color: Color,
    modifier: Modifier = Modifier.size(40.dp),
    content: @Composable BoxScope.() -> Unit
) {
    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        Canvas(modifier = Modifier.matchParentSize()) {
            val cx = size.width / 2f
            val cy = size.height / 2f
            val r = size.minDimension * 0.46f
            val hex = Path().apply {
                for (i in 0 until 6) {
                    val angle = (PI / 3.0 * i - PI / 6.0).toFloat()
                    val x = cx + cos(angle) * r
                    val y = cy + sin(angle) * r
                    if (i == 0) moveTo(x, y) else lineTo(x, y)
                }
                close()
            }
            drawPath(
                path = hex,
                brush = Brush.linearGradient(
                    colors = listOf(color.copy(alpha = 0.28f), color.copy(alpha = 0.10f))
                )
            )
            drawPath(
                path = hex,
                color = color.copy(alpha = 0.72f),
                style = Stroke(width = 1.4.dp.toPx())
            )
        }
        content()
    }
}
