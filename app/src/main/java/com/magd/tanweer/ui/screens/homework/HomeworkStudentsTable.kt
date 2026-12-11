package com.magd.tanweer.ui.screens.homework

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.magd.tanweer.R
import com.magd.tanweer.data.model.HomeworkV2StatusLabels
import com.magd.tanweer.data.model.StudentPerformanceTableRow
import com.magd.tanweer.data.model.TeacherStudentsTableResponse
import com.magd.tanweer.ui.components.GlassCard
import com.magd.tanweer.ui.components.GlassOutlinedButton
import com.magd.tanweer.ui.theme.*

@Composable
fun HomeworkStudentsTableSection(
    tableResponse: TeacherStudentsTableResponse?,
    isLoading: Boolean,
    query: String,
    selectedTierFilter: String?,
    sortBy: String,
    sortDir: String,
    onQueryChange: (String) -> Unit,
    onTierFilterChange: (String?) -> Unit,
    onSortChange: (col: String) -> Unit,
    onPageChange: (nextPage: Int) -> Unit,
    onStudentClicked: ((StudentPerformanceTableRow) -> Unit)? = null
) {
    val hScroll = rememberScrollState()

    GlassCard(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("teacher_students_table"),
        backgroundColor = MidnightSurface,
        borderColor = CyanAccent.copy(alpha = 0.4f)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                text = stringResource(R.string.hw_table_title),
                color = CyanAccent,
                fontWeight = FontWeight.Bold,
                fontSize = tanweerTextSize(14f)
            )

            OutlinedTextField(
                value = query,
                onValueChange = onQueryChange,
                placeholder = { Text(stringResource(R.string.hw_table_search_placeholder)) },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("students_table_search")
            )

            val allLabel = stringResource(R.string.common_all)
            val excellentLabel = stringResource(R.string.hw_tier_excellent)
            val veryGoodLabel = stringResource(R.string.hw_tier_very_good)
            val goodLabel = stringResource(R.string.hw_tier_good)
            val passLabel = stringResource(R.string.hw_tier_pass)
            val weakLabel = stringResource(R.string.hw_tier_weak)
            val incompleteLabel = stringResource(R.string.hw_tier_incomplete)
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                val tiers = listOf(
                    null to allLabel,
                    "EXCELLENT" to excellentLabel,
                    "VERY_GOOD" to veryGoodLabel,
                    "GOOD" to goodLabel,
                    "PASS" to passLabel,
                    "WEAK" to weakLabel,
                    "INCOMPLETE_EVALUATION" to incompleteLabel
                )
                items(tiers) { (tier, label) ->
                    FilterChip(
                        selected = selectedTierFilter == tier,
                        onClick = { onTierFilterChange(tier) },
                        label = { Text(label) }
                    )
                }
            }

            if (isLoading && tableResponse == null) {
                Box(modifier = Modifier.fillMaxWidth().padding(20.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = CyanAccent)
                }
            } else {
                val rows = tableResponse?.rows.orEmpty()
                if (rows.isEmpty()) {
                    Text(
                        text = stringResource(R.string.hw_table_empty),
                        color = TextMuted,
                        fontSize = tanweerTextSize(12f),
                        modifier = Modifier.padding(vertical = 12.dp)
                    )
                } else {
                    // Sticky Name Column + Horizontally Scrollable Metric Columns
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .border(1.dp, GlassBorderSubtle, RoundedCornerShape(10.dp))
                    ) {
                        // Sticky First Column: Student Name
                        Column(
                            modifier = Modifier
                                .width(136.dp)
                                .background(MidnightBackground)
                        ) {
                            SortHeaderCell(
                                label = stringResource(R.string.hw_table_col_student),
                                active = sortBy == "fullName",
                                dir = sortDir,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(48.dp)
                                    .testTag("sort_col_fullName")
                            ) { onSortChange("fullName") }

                            HorizontalDivider(color = GlassBorderSubtle)

                            rows.forEach { r ->
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(52.dp)
                                        .clickable(enabled = onStudentClicked != null) { onStudentClicked?.invoke(r) }
                                        .padding(horizontal = 8.dp),
                                    contentAlignment = Alignment.CenterStart
                                ) {
                                    Text(
                                        text = r.fullName,
                                        color = TextPrimary,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = tanweerTextSize(12f),
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                HorizontalDivider(color = GlassBorderSubtle.copy(alpha = 0.5f))
                            }
                        }

                        // Horizontally Scrollable Metrics
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .horizontalScroll(hScroll)
                        ) {
                            Row(
                                modifier = Modifier
                                    .height(48.dp)
                                    .background(GlassSurface),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                SortHeaderCell(
                                    label = stringResource(R.string.hw_table_col_avg),
                                    active = sortBy == "averagePercentage",
                                    dir = sortDir,
                                    modifier = Modifier.width(86.dp).fillMaxHeight().testTag("sort_col_average")
                                ) { onSortChange("averagePercentage") }
                                StaticHeaderCell(stringResource(R.string.hw_table_col_tier), Modifier.width(96.dp))
                                SortHeaderCell(
                                    label = stringResource(R.string.hw_table_col_completion),
                                    active = sortBy == "completionRate",
                                    dir = sortDir,
                                    modifier = Modifier.width(78.dp).fillMaxHeight()
                                ) { onSortChange("completionRate") }
                                StaticHeaderCell(stringResource(R.string.hw_table_col_submitted), Modifier.width(68.dp))
                                SortHeaderCell(
                                    label = stringResource(R.string.hw_table_col_late),
                                    active = sortBy == "lateCount",
                                    dir = sortDir,
                                    modifier = Modifier.width(72.dp).fillMaxHeight()
                                ) { onSortChange("lateCount") }
                                SortHeaderCell(
                                    label = stringResource(R.string.hw_table_col_missing),
                                    active = sortBy == "missingCount",
                                    dir = sortDir,
                                    modifier = Modifier.width(72.dp).fillMaxHeight()
                                ) { onSortChange("missingCount") }
                                StaticHeaderCell(stringResource(R.string.hw_table_col_lessons), Modifier.width(86.dp))
                            }

                            HorizontalDivider(color = GlassBorderSubtle)

                            rows.forEach { r ->
                                val avgText = r.averagePercentage?.let { "${it.toInt()}%" } ?: "N/A"
                                val tierText = HomeworkV2StatusLabels.gradeTierLabel(r.gradeTier)
                                val compText = r.completionRate?.let { "${it.toInt()}%" } ?: "—"
                                val lessonText = if (r.totalLessonsCount > 0) {
                                    "${r.lessonsCompletedCount}/${r.totalLessonsCount}"
                                } else "—"

                                val tierColor = when (r.gradeTier) {
                                    "EXCELLENT" -> EmeraldGreen
                                    "VERY_GOOD" -> CyanAccent
                                    "GOOD" -> ElectricBlue
                                    "PASS" -> WarmAmber
                                    "WEAK" -> RubyRed
                                    else -> TextMuted
                                }

                                Row(
                                    modifier = Modifier.height(52.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    MetricCell(avgText, tierColor, Modifier.width(86.dp))
                                    MetricCell(tierText, tierColor, Modifier.width(96.dp))
                                    MetricCell(compText, TextPrimary, Modifier.width(78.dp))
                                    MetricCell("${r.submittedCount}/${r.assignedCount}", CyanAccent, Modifier.width(68.dp))
                                    MetricCell("${r.lateCount}", if (r.lateCount > 0) WarmAmber else TextSecondary, Modifier.width(72.dp))
                                    MetricCell("${r.missingCount}", if (r.missingCount > 0) RubyRed else TextSecondary, Modifier.width(72.dp))
                                    MetricCell(lessonText, EmeraldGreen, Modifier.width(86.dp))
                                }
                                HorizontalDivider(color = GlassBorderSubtle.copy(alpha = 0.5f))
                            }
                        }
                    }

                    // Pagination Controls
                    val page = tableResponse?.page ?: 1
                    val totalPages = tableResponse?.totalPages ?: 1
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        GlassOutlinedButton(
                            text = stringResource(R.string.common_previous),
                            enabled = page > 1 && !isLoading,
                            onClick = { onPageChange(page - 1) }
                        )
                        Text(
                            text = stringResource(R.string.hw_table_page_summary, page, totalPages, tableResponse?.totalCount ?: rows.size),
                            color = TextSecondary,
                            fontSize = tanweerTextSize(11f)
                        )
                        GlassOutlinedButton(
                            text = stringResource(R.string.common_next),
                            enabled = page < totalPages && !isLoading,
                            onClick = { onPageChange(page + 1) }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SortHeaderCell(
    label: String,
    active: Boolean,
    dir: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val sortContentDesc = stringResource(R.string.hw_table_sort_cd, label)
    Row(
        modifier = modifier
            .minimumInteractiveComponentSize()
            .clickable(onClick = onClick)
            .semantics { contentDescription = sortContentDesc }
            .padding(horizontal = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center
    ) {
        Text(
            text = label,
            color = if (active) CyanAccent else TextSecondary,
            fontWeight = FontWeight.Bold,
            fontSize = tanweerTextSize(11f),
            maxLines = 1
        )
        if (active) {
            Icon(
                imageVector = if (dir.equals("asc", ignoreCase = true)) Icons.Default.ArrowUpward else Icons.Default.ArrowDownward,
                contentDescription = null,
                tint = CyanAccent,
                modifier = Modifier.size(14.dp)
            )
        }
    }
}

@Composable
private fun StaticHeaderCell(label: String, modifier: Modifier = Modifier) {
    Box(modifier = modifier.padding(horizontal = 6.dp), contentAlignment = Alignment.Center) {
        Text(label, color = TextSecondary, fontWeight = FontWeight.Bold, fontSize = tanweerTextSize(11f), maxLines = 1)
    }
}

@Composable
private fun MetricCell(text: String, color: Color, modifier: Modifier = Modifier) {
    Box(modifier = modifier.padding(horizontal = 6.dp), contentAlignment = Alignment.Center) {
        Text(text, color = color, fontWeight = FontWeight.SemiBold, fontSize = tanweerTextSize(11f), maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
