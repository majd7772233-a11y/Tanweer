package com.magd.tanweer.ui.screens.homework

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.magd.tanweer.R
import com.magd.tanweer.data.model.GradeDistributionBucket
import com.magd.tanweer.data.model.HomeworkV2StatusLabels
import com.magd.tanweer.data.model.SubjectAnalyticsBreakdown
import com.magd.tanweer.ui.components.GlassCard
import com.magd.tanweer.ui.components.GlassPill
import com.magd.tanweer.ui.theme.*
import kotlin.math.max

/**
 * Interactive 2D Grade Distribution & Subject Performance Compose Canvas Charts.
 * Strictly renders N/A for ungraded evaluations rather than coercing null to 0.
 */
@Composable
fun GradeDistributionChartCard(
    buckets: List<GradeDistributionBucket>,
    selectedTier: String?,
    onBucketTapped: (GradeDistributionBucket) -> Unit
) {
    val tierColors = mapOf(
        "EXCELLENT" to EmeraldGreen,
        "VERY_GOOD" to CyanAccent,
        "GOOD" to ElectricBlue,
        "PASS" to WarmAmber,
        "WEAK" to RubyRed,
        "INCOMPLETE_EVALUATION" to TextMuted
    )

    GlassCard(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("grade_distribution_chart"),
        backgroundColor = MidnightSurface,
        borderColor = CyanAccent.copy(alpha = 0.45f)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(stringResource(R.string.hw_charts_grade_dist_title), color = CyanAccent, fontWeight = FontWeight.Bold, fontSize = tanweerTextSize(13f))
                if (selectedTier != null) {
                    GlassPill(
                        text = HomeworkV2StatusLabels.gradeTierLabel(selectedTier),
                        color = tierColors[selectedTier] ?: CyanAccent,
                        bgColor = GlassSurface
                    )
                }
            }

            if (buckets.isEmpty()) {
                Text(stringResource(R.string.hw_charts_grade_dist_empty), color = TextMuted, fontSize = tanweerTextSize(12f))
            } else {
                val maxCount = max(1, buckets.maxOfOrNull { it.count } ?: 1)

                Canvas(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(170.dp)
                        .pointerInput(buckets) {
                            detectTapGestures { offset ->
                                val colWidth = size.width.toFloat() / buckets.size.coerceAtLeast(1)
                                val tappedIdx = (offset.x / colWidth).toInt().coerceIn(0, buckets.lastIndex)
                                onBucketTapped(buckets[tappedIdx])
                            }
                        }
                ) {
                    val count = buckets.size
                    val slotW = size.width / count
                    val barW = (slotW * 0.56f).coerceAtMost(56.dp.toPx())
                    val topPad = 14.dp.toPx()
                    val bottomPad = 10.dp.toPx()
                    val chartH = (size.height - topPad - bottomPad).coerceAtLeast(12f)

                    // Subtle baseline
                    drawLine(
                        color = GlassBorderSubtle,
                        start = Offset(0f, topPad + chartH),
                        end = Offset(size.width, topPad + chartH),
                        strokeWidth = 1.5.dp.toPx()
                    )

                    buckets.forEachIndexed { idx, bucket ->
                        val ratio = bucket.count.toFloat() / maxCount.toFloat()
                        val barH = if (bucket.count == 0) 4.dp.toPx() else (chartH * ratio).coerceAtLeast(10.dp.toPx())
                        val left = idx * slotW + (slotW - barW) / 2f
                        val top = topPad + (chartH - barH)
                        val baseColor = tierColors[bucket.tier] ?: CyanAccent
                        val isSelected = selectedTier == bucket.tier
                        val drawColor = if (selectedTier == null || isSelected) baseColor else baseColor.copy(alpha = 0.38f)

                        drawRoundRect(
                            color = drawColor,
                            topLeft = Offset(left, top),
                            size = Size(barW, barH),
                            cornerRadius = CornerRadius(8.dp.toPx(), 8.dp.toPx())
                        )
                    }
                }

                // Accessible Legend & Tap Targets (minimum touch area + crisp Arabic labels)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    buckets.forEach { bucket ->
                        val color = tierColors[bucket.tier] ?: CyanAccent
                        Column(
                            modifier = Modifier.weight(1f),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Text(
                                text = "${bucket.count}",
                                color = color,
                                fontWeight = FontWeight.Black,
                                fontSize = tanweerTextSize(12f)
                            )
                            Text(
                                text = bucket.displayLabel,
                                color = TextSecondary,
                                fontSize = tanweerTextSize(9f),
                                textAlign = TextAlign.Center,
                                maxLines = 2
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun SubjectBreakdownChartCard(
    subjects: List<SubjectAnalyticsBreakdown>
) {
    GlassCard(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("subject_performance_chart"),
        backgroundColor = MidnightSurface,
        borderColor = ElectricBlue.copy(alpha = 0.45f)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(stringResource(R.string.hw_charts_subject_perf_title), color = ElectricBlue, fontWeight = FontWeight.Bold, fontSize = tanweerTextSize(13f))

            if (subjects.isEmpty()) {
                Text(stringResource(R.string.hw_charts_subject_perf_empty), color = TextMuted, fontSize = tanweerTextSize(12f))
            } else {
                subjects.forEach { item ->
                    val pct = item.averagePercentage
                    val barFraction = ((pct ?: 0.0) / 100.0).toFloat().coerceIn(0f, 1f)
                    val barColor = when {
                        pct == null -> TextMuted
                        pct >= 80.0 -> EmeraldGreen
                        pct >= 65.0 -> CyanAccent
                        pct >= 50.0 -> WarmAmber
                        else -> RubyRed
                    }

                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = stringResource(
                                    R.string.hw_charts_subject_row_meta,
                                    item.subjectName,
                                    item.homeworksCount,
                                    item.submittedCount,
                                    item.expectedDenominator
                                ),
                                color = TextPrimary,
                                fontSize = tanweerTextSize(12f),
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = if (pct == null) stringResource(R.string.hw_charts_ungraded) else "${pct.toInt()}%",
                                color = barColor,
                                fontWeight = FontWeight.Bold,
                                fontSize = tanweerTextSize(12f)
                            )
                        }

                        Canvas(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(12.dp)
                                .clip(RoundedCornerShape(6.dp))
                        ) {
                            drawRoundRect(
                                color = GlassSurface,
                                size = size,
                                cornerRadius = CornerRadius(6.dp.toPx(), 6.dp.toPx())
                            )
                            if (pct != null && barFraction > 0f) {
                                drawRoundRect(
                                    color = barColor,
                                    size = Size(size.width * barFraction, size.height),
                                    cornerRadius = CornerRadius(6.dp.toPx(), 6.dp.toPx())
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
