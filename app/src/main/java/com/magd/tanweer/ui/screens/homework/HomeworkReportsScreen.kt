package com.magd.tanweer.ui.screens.homework

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.magd.tanweer.R
import com.magd.tanweer.data.model.*
import com.magd.tanweer.ui.TanweerViewModel
import com.magd.tanweer.ui.components.*
import com.magd.tanweer.ui.theme.*
import kotlinx.coroutines.launch

@Composable
fun HomeworkReportsScreen(
    viewModel: TanweerViewModel,
    initialHomeworkId: String? = null,
    onClose: () -> Unit
) {
    val scope = rememberCoroutineScope()
    var selectedGroupId by rememberSaveable { mutableStateOf<String?>(null) }
    var selectedSubjectId by rememberSaveable { mutableStateOf<String?>(null) }
    var selectedHomeworkId by rememberSaveable { mutableStateOf(initialHomeworkId) }

    var overviewResponse by remember { mutableStateOf<TeacherReportsOverviewResponse?>(null) }
    var homeworkDetailAnalytics by remember { mutableStateOf<HomeworkAnalyticsDetailResponse?>(null) }
    var isLoadingOverview by remember { mutableStateOf(true) }
    var overviewError by remember { mutableStateOf<String?>(null) }

    // Table states
    var tableResponse by remember { mutableStateOf<TeacherStudentsTableResponse?>(null) }
    var isLoadingTable by remember { mutableStateOf(false) }
    var tableQuery by rememberSaveable { mutableStateOf("") }
    var tableTierFilter by rememberSaveable { mutableStateOf<String?>(null) }
    var tableSortBy by rememberSaveable { mutableStateOf("averagePercentage") }
    var tableSortDir by rememberSaveable { mutableStateOf("desc") }
    var tablePage by rememberSaveable { mutableIntStateOf(1) }

    val context = LocalContext.current
    var selectedBucketModal by remember { mutableStateOf<GradeDistributionBucket?>(null) }
    var showPolicyDialog by remember { mutableStateOf(false) }
    var editingPolicyId by remember { mutableStateOf<String?>(null) }
    var policyName by remember { mutableStateOf(context.getString(R.string.hw_reports_default_policy_name)) }
    var excellentMinStr by remember { mutableStateOf("90") }
    var veryGoodMinStr by remember { mutableStateOf("80") }
    var goodMinStr by remember { mutableStateOf("65") }
    var passMinStr by remember { mutableStateOf("50") }
    var isSavingPolicy by remember { mutableStateOf(false) }

    fun loadOverview() {
        scope.launch {
            isLoadingOverview = true
            overviewError = null
            val res = viewModel.homeworkV2Repository.getTeacherReportsOverview(
                groupId = selectedGroupId,
                subjectId = selectedSubjectId,
                homeworkId = selectedHomeworkId
            )
            isLoadingOverview = false
            res.onSuccess { overviewResponse = it }
                .onFailure { overviewError = it.message ?: context.getString(R.string.hw_reports_load_error) }

            if (!selectedHomeworkId.isNullOrBlank()) {
                val hwRes = viewModel.homeworkV2Repository.getTeacherHomeworkAnalytics(selectedHomeworkId!!)
                hwRes.onSuccess { homeworkDetailAnalytics = it }
            } else {
                homeworkDetailAnalytics = null
            }
        }
    }

    fun loadStudentsTable(page: Int = tablePage) {
        scope.launch {
            isLoadingTable = true
            val res = viewModel.homeworkV2Repository.getTeacherStudentsTable(
                groupId = selectedGroupId,
                subjectId = selectedSubjectId,
                gradeTier = tableTierFilter,
                query = tableQuery.trim().ifBlank { null },
                sortBy = tableSortBy,
                sortDir = tableSortDir,
                page = page,
                pageSize = 10
            )
            isLoadingTable = false
            res.onSuccess {
                tableResponse = it
                tablePage = it.page
            }
        }
    }

    LaunchedEffect(selectedGroupId, selectedSubjectId, selectedHomeworkId) {
        loadOverview()
        loadStudentsTable(1)
    }

    LaunchedEffect(tableTierFilter, tableSortBy, tableSortDir) {
        loadStudentsTable(1)
    }

    BackHandler {
        onClose()
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MidnightBackground)
            .testTag("teacher_reports_screen")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(MidnightSurface)
                .padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onClose, modifier = Modifier.minimumInteractiveComponentSize()) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.common_back), tint = CyanAccent)
                }
                Column {
                    Text(stringResource(R.string.hw_reports_title), color = TextPrimary, fontWeight = FontWeight.Bold, fontSize = tanweerTextSize(15f))
                    Text(stringResource(R.string.hw_reports_subtitle), color = TextSecondary, fontSize = tanweerTextSize(11f))
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(
                    onClick = {
                        scope.launch {
                            viewModel.homeworkV2Repository.getGradingPolicies(selectedGroupId)
                                .onSuccess { res ->
                                    val p = res.activePolicy
                                    editingPolicyId = p.id.takeIf { it != "policy_default" && it.isNotBlank() && p.groupId == selectedGroupId }
                                    policyName = p.name
                                    excellentMinStr = p.excellentMin.toInt().toString()
                                    veryGoodMinStr = p.veryGoodMin.toInt().toString()
                                    goodMinStr = p.goodMin.toInt().toString()
                                    passMinStr = p.passMin.toInt().toString()
                                }
                        }
                        showPolicyDialog = true
                    },
                    modifier = Modifier.minimumInteractiveComponentSize().testTag("reports_open_grading_policy_btn")
                ) {
                    Icon(Icons.Default.Tune, contentDescription = stringResource(R.string.hw_v2_grading_policy_title), tint = WarmAmber)
                }
                IconButton(
                    onClick = {
                        loadOverview()
                        loadStudentsTable(tablePage)
                    },
                    modifier = Modifier.minimumInteractiveComponentSize()
                ) {
                    Icon(Icons.Default.Refresh, contentDescription = stringResource(R.string.hw_reports_refresh_cd), tint = CyanAccent)
                }
            }
        }

        if (isLoadingOverview && overviewResponse == null) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = CyanAccent)
            }
            return
        }

        if (overviewError != null && overviewResponse == null) {
            Box(modifier = Modifier.fillMaxSize().padding(16.dp), contentAlignment = Alignment.Center) {
                EmptyStateGlass(
                    title = stringResource(R.string.hw_reports_error_title),
                    subtitle = overviewError!!,
                    icon = "📊",
                    actionButtonText = stringResource(R.string.common_retry),
                    onActionClick = { loadOverview() }
                )
            }
            return
        }

        val data = overviewResponse
        val metrics = data?.overview ?: ReportsOverviewMetrics()
        val assignments = data?.assignments.orEmpty()
        val uniqueGroups = remember(assignments) { assignments.distinctBy { it.groupId } }
        val uniqueSubjects = remember(assignments, selectedGroupId) {
            assignments
                .filter { selectedGroupId == null || it.groupId == selectedGroupId }
                .distinctBy { it.subjectId }
        }

        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp),
            contentPadding = PaddingValues(top = 12.dp, bottom = 36.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Filters Row
            item {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    item {
                        FilterChip(
                            selected = selectedGroupId == null,
                            onClick = { selectedGroupId = null },
                            label = { Text(stringResource(R.string.hw_reports_all_groups)) }
                        )
                    }
                    items(uniqueGroups, key = { it.groupId }) { g ->
                        FilterChip(
                            selected = selectedGroupId == g.groupId,
                            onClick = { selectedGroupId = if (selectedGroupId == g.groupId) null else g.groupId },
                            label = { Text(g.groupName) }
                        )
                    }
                    items(uniqueSubjects, key = { it.subjectId }) { s ->
                        FilterChip(
                            selected = selectedSubjectId == s.subjectId,
                            onClick = { selectedSubjectId = if (selectedSubjectId == s.subjectId) null else s.subjectId },
                            label = { Text("${s.subjectIcon ?: "📘"} ${s.subjectName}") }
                        )
                    }
                    if (!selectedHomeworkId.isNullOrBlank()) {
                        item {
                            FilterChip(
                                selected = true,
                                onClick = { selectedHomeworkId = null },
                                label = { Text(stringResource(R.string.hw_reports_clear_hw_filter)) }
                            )
                        }
                    }
                }
            }

            // KPI Summary Cards
            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        ReportKpiBox(
                            title = stringResource(R.string.hw_reports_kpi_submission_rate),
                            value = metrics.submissionRate?.let { "${it.toInt()}%" } ?: "N/A",
                            subtitle = stringResource(R.string.hw_reports_kpi_submission_sub, metrics.submittedCount, metrics.expectedSubmissionsDenominator),
                            color = CyanAccent,
                            modifier = Modifier.weight(1f)
                        )
                        ReportKpiBox(
                            title = stringResource(R.string.hw_reports_kpi_avg_score),
                            value = metrics.averagePercentage?.let { "${it.toInt()}%" } ?: "N/A",
                            subtitle = stringResource(R.string.hw_reports_kpi_avg_sub, metrics.gradedCount, metrics.pendingReviewCount),
                            color = EmeraldGreen,
                            modifier = Modifier.weight(1f)
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        ReportKpiBox(
                            title = stringResource(R.string.hw_reports_kpi_ontime_late),
                            value = "${metrics.onTimeCount} / ${metrics.lateCount}",
                            subtitle = stringResource(R.string.hw_reports_kpi_ontime_sub, metrics.missingCount, metrics.activeStudentsCount),
                            color = WarmAmber,
                            modifier = Modifier.weight(1f)
                        )
                        ReportKpiBox(
                            title = stringResource(R.string.hw_reports_kpi_lesson_progress),
                            value = metrics.lessonCompletionRate?.let { "${it.toInt()}%" } ?: "N/A",
                            subtitle = stringResource(R.string.hw_reports_kpi_lesson_sub),
                            color = ElectricBlue,
                            modifier = Modifier.weight(1f)
                        )
                    }
                    GlassCard(modifier = Modifier.fillMaxWidth(), backgroundColor = GlassSurface) {
                        Text(
                            text = metrics.lessonProgressDisclaimer?.takeIf { it.isNotBlank() }
                                ?: stringResource(R.string.hw_v2_lesson_progress_disclaimer),
                            color = TextMuted,
                            fontSize = tanweerTextSize(10.5f)
                        )
                    }
                }
            }

            // Per-Homework Question Difficulty (if drilled into a specific homework)
            if (homeworkDetailAnalytics != null) {
                val hwAna = homeworkDetailAnalytics!!
                item {
                    GlassCard(
                        modifier = Modifier.fillMaxWidth(),
                        backgroundColor = MidnightSurface,
                        borderColor = WarmAmber.copy(alpha = 0.55f)
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = stringResource(R.string.hw_reports_hw_detail_title, hwAna.homework?.title ?: ""),
                                    color = WarmAmber,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = tanweerTextSize(14f),
                                    modifier = Modifier.weight(1f)
                                )
                                hwAna.homework?.versionNumber?.let { ver ->
                                    GlassPill(
                                        text = stringResource(R.string.hw_v2_version_badge, ver),
                                        color = CyanAccent,
                                        bgColor = CyanAccent.copy(alpha = 0.14f)
                                    )
                                }
                            }
                            Text(
                                text = stringResource(
                                    R.string.hw_reports_hw_detail_summary,
                                    hwAna.summary.submittedCount,
                                    hwAna.summary.totalStudents,
                                    hwAna.summary.missingCount,
                                    hwAna.summary.minPercentage?.toInt()?.toString() ?: "N/A",
                                    hwAna.summary.maxPercentage?.toInt()?.toString() ?: "N/A"
                                ),
                                color = TextSecondary,
                                fontSize = tanweerTextSize(12f)
                            )
                            if (!hwAna.gradingPolicySource.isNullOrBlank()) {
                                Text(
                                    text = stringResource(R.string.hw_reports_policy_source, hwAna.gradingPolicySource, hwAna.thresholds.name),
                                    color = TextMuted,
                                    fontSize = tanweerTextSize(11f)
                                )
                            }
                            if (hwAna.questionAnalytics.isNotEmpty()) {
                                Text(stringResource(R.string.hw_reports_q_difficulty_title), color = CyanAccent, fontWeight = FontWeight.Bold, fontSize = tanweerTextSize(12f))
                                hwAna.questionAnalytics.forEach { q ->
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Text(
                                            text = stringResource(R.string.hw_quiz_review_q_prefix, q.sortOrder + 1, q.promptText.take(40)),
                                            color = TextPrimary,
                                            fontSize = tanweerTextSize(11f),
                                            modifier = Modifier.weight(1f)
                                        )
                                        Text(
                                            text = q.correctRate?.let { stringResource(R.string.hw_reports_q_correct_rate, it.toInt()) } ?: "N/A",
                                            color = if ((q.correctRate ?: 100.0) < 50.0) RubyRed else EmeraldGreen,
                                            fontWeight = FontWeight.Bold,
                                            fontSize = tanweerTextSize(11f)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Interactive 2D Charts
            item {
                GradeDistributionChartCard(
                    buckets = data?.gradeDistribution.orEmpty(),
                    selectedTier = tableTierFilter,
                    onBucketTapped = { bucket ->
                        selectedBucketModal = bucket
                        tableTierFilter = if (tableTierFilter == bucket.tier) null else bucket.tier
                    }
                )
            }

            item {
                SubjectBreakdownChartCard(subjects = data?.subjectBreakdown.orEmpty())
            }

            // Cohort Insights (Top 5, Bottom 5, Trend, High Missing)
            if (data != null) {
                if (data.topStudents.isNotEmpty()) {
                    item {
                        CohortInsightCard(stringResource(R.string.hw_reports_top_students_title), data.topStudents, EmeraldGreen)
                    }
                }
                if (data.bottomStudents.isNotEmpty()) {
                    item {
                        CohortInsightCard(stringResource(R.string.hw_reports_bottom_students_title), data.bottomStudents, RubyRed)
                    }
                }
                if (data.improvedStudents.isNotEmpty() || data.decliningStudents.isNotEmpty()) {
                    item {
                        GlassCard(modifier = Modifier.fillMaxWidth(), backgroundColor = MidnightSurface) {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(stringResource(R.string.hw_reports_trend_title), color = CyanAccent, fontWeight = FontWeight.Bold, fontSize = tanweerTextSize(13f))
                                data.improvedStudents.take(3).forEach { st ->
                                    Text(
                                        text = stringResource(R.string.hw_reports_trend_improved, st.fullName, st.trendDelta?.toInt() ?: 0),
                                        color = EmeraldGreen,
                                        fontSize = tanweerTextSize(12f)
                                    )
                                }
                                data.decliningStudents.take(3).forEach { st ->
                                    Text(
                                        text = stringResource(R.string.hw_reports_trend_declining, st.fullName, st.trendDelta?.toInt() ?: 0),
                                        color = WarmAmber,
                                        fontSize = tanweerTextSize(12f)
                                    )
                                }
                            }
                        }
                    }
                }
                if (data.highMissingStudents.isNotEmpty()) {
                    item {
                        CohortInsightCard(stringResource(R.string.hw_reports_high_missing_title), data.highMissingStudents, WarmAmber, showMissing = true)
                    }
                }
            }

            // Comprehensive Sticky-Name Paginated & Sortable Students Table
            item {
                HomeworkStudentsTableSection(
                    tableResponse = tableResponse,
                    isLoading = isLoadingTable,
                    query = tableQuery,
                    selectedTierFilter = tableTierFilter,
                    sortBy = tableSortBy,
                    sortDir = tableSortDir,
                    onQueryChange = { q ->
                        tableQuery = q
                        loadStudentsTable(1)
                    },
                    onTierFilterChange = { tier ->
                        tableTierFilter = tier
                    },
                    onSortChange = { col ->
                        if (tableSortBy == col) {
                            tableSortDir = if (tableSortDir == "desc") "asc" else "desc"
                        } else {
                            tableSortBy = col
                            tableSortDir = "desc"
                        }
                    },
                    onPageChange = { nextPage ->
                        loadStudentsTable(nextPage)
                    }
                )
            }
        }
    }

    if (selectedBucketModal != null) {
        val b = selectedBucketModal!!
        AlertDialog(
            onDismissRequest = { selectedBucketModal = null },
            containerColor = MidnightSurface,
            title = { Text(stringResource(R.string.hw_reports_bucket_title, b.displayLabel), color = CyanAccent, fontWeight = FontWeight.Bold) },
            text = {
                Column(
                    modifier = Modifier.fillMaxWidth().heightIn(max = 320.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = stringResource(R.string.hw_reports_bucket_body, b.count),
                        color = TextPrimary,
                        fontSize = tanweerTextSize(13f)
                    )
                    if (b.students.isNotEmpty()) {
                        b.students.forEach { st ->
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text("• ${st.fullName}", color = TextSecondary, fontSize = tanweerTextSize(12f))
                                Text(
                                    text = st.averagePercentage?.let { "${it.toInt()}%" } ?: "N/A",
                                    color = CyanAccent,
                                    fontSize = tanweerTextSize(12f),
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { selectedBucketModal = null }) {
                    Text(stringResource(R.string.common_ok), color = CyanAccent)
                }
            }
        )
    }

    if (showPolicyDialog) {
        AlertDialog(
            onDismissRequest = { if (!isSavingPolicy) showPolicyDialog = false },
            containerColor = MidnightSurface,
            title = { Text(stringResource(R.string.hw_v2_grading_policy_title), color = WarmAmber, fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = policyName,
                        onValueChange = { policyName = it },
                        label = { Text(stringResource(R.string.hw_reports_policy_name_label)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = excellentMinStr,
                            onValueChange = { excellentMinStr = it.filter(Char::isDigit) },
                            label = { Text(stringResource(R.string.hw_reports_policy_ex_label)) },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedTextField(
                            value = veryGoodMinStr,
                            onValueChange = { veryGoodMinStr = it.filter(Char::isDigit) },
                            label = { Text(stringResource(R.string.hw_reports_policy_vg_label)) },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = goodMinStr,
                            onValueChange = { goodMinStr = it.filter(Char::isDigit) },
                            label = { Text(stringResource(R.string.hw_reports_policy_gd_label)) },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedTextField(
                            value = passMinStr,
                            onValueChange = { passMinStr = it.filter(Char::isDigit) },
                            label = { Text(stringResource(R.string.hw_reports_policy_ps_label)) },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                    }
                    Text(
                        text = stringResource(R.string.hw_reports_policy_hint),
                        color = TextMuted,
                        fontSize = tanweerTextSize(10.5f)
                    )
                }
            },
            confirmButton = {
                Button(
                    enabled = !isSavingPolicy,
                    onClick = {
                        val ex = excellentMinStr.toDoubleOrNull()
                        val vg = veryGoodMinStr.toDoubleOrNull()
                        val gd = goodMinStr.toDoubleOrNull()
                        val ps = passMinStr.toDoubleOrNull()
                        if (ex == null || vg == null || gd == null || ps == null ||
                            ex > 100 || ps < 0 || !(ex > vg && vg > gd && gd > ps)
                        ) {
                            Toast.makeText(context, context.getString(R.string.hw_reports_policy_invalid), Toast.LENGTH_LONG).show()
                            return@Button
                        }
                        isSavingPolicy = true
                        scope.launch {
                            val res = viewModel.homeworkV2Repository.upsertGradingPolicy(
                                policyId = editingPolicyId,
                                req = UpsertGradingPolicyRequest(
                                    groupId = selectedGroupId,
                                    name = policyName.trim().ifBlank { context.getString(R.string.hw_reports_default_policy_name) },
                                    excellentMin = ex,
                                    veryGoodMin = vg,
                                    goodMin = gd,
                                    passMin = ps,
                                    isActive = true
                                )
                            )
                            isSavingPolicy = false
                            res.onSuccess {
                                Toast.makeText(context, it.message ?: context.getString(R.string.hw_reports_policy_saved), Toast.LENGTH_SHORT).show()
                                showPolicyDialog = false
                                loadOverview()
                                loadStudentsTable(1)
                            }.onFailure { err ->
                                Toast.makeText(context, err.message ?: context.getString(R.string.hw_reports_policy_save_error), Toast.LENGTH_LONG).show()
                            }
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = WarmAmber, contentColor = TextOnAccent)
                ) {
                    Text(if (isSavingPolicy) stringResource(R.string.hw_reports_saving_policy) else stringResource(R.string.hw_reports_save_policy))
                }
            },
            dismissButton = {
                TextButton(enabled = !isSavingPolicy, onClick = { showPolicyDialog = false }) {
                    Text(stringResource(R.string.common_cancel), color = TextSecondary)
                }
            }
        )
    }
}

@Composable
private fun ReportKpiBox(
    title: String,
    value: String,
    subtitle: String,
    color: Color,
    modifier: Modifier = Modifier
) {
    GlassCard(
        modifier = modifier,
        backgroundColor = MidnightSurface,
        borderColor = color.copy(alpha = 0.4f)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, color = TextSecondary, fontSize = tanweerTextSize(11f))
            Text(value, color = color, fontWeight = FontWeight.Black, fontSize = tanweerTextSize(20f))
            Text(subtitle, color = TextMuted, fontSize = tanweerTextSize(10f))
        }
    }
}

@Composable
private fun CohortInsightCard(
    title: String,
    students: List<StudentCohortItem>,
    accentColor: Color,
    showMissing: Boolean = false
) {
    GlassCard(
        modifier = Modifier.fillMaxWidth(),
        backgroundColor = MidnightSurface,
        borderColor = accentColor.copy(alpha = 0.45f)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(title, color = accentColor, fontWeight = FontWeight.Bold, fontSize = tanweerTextSize(13f))
            students.forEach { s ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(s.fullName, color = TextPrimary, fontSize = tanweerTextSize(12f), modifier = Modifier.weight(1f))
                    Text(
                        text = if (showMissing) stringResource(R.string.hw_reports_missing_count, s.missingCount)
                        else s.averagePercentage?.let { "${it.toInt()}%" } ?: "N/A",
                        color = accentColor,
                        fontWeight = FontWeight.Bold,
                        fontSize = tanweerTextSize(12f)
                    )
                }
            }
        }
    }
}
