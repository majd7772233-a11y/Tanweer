package com.magd.tanweer.ui.screens.homework

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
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

    var selectedBucketModal by remember { mutableStateOf<GradeDistributionBucket?>(null) }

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
                .onFailure { overviewError = it.message ?: "تعذر تحميل التقارير" }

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
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "رجوع", tint = CyanAccent)
                }
                Column {
                    Text("التقارير والتحليلات الذكية 📊", color = TextPrimary, fontWeight = FontWeight.Bold, fontSize = tanweerTextSize(15f))
                    Text("إحصاءات دقيقة للواجبات والمستوى وتقدّم الدروس", color = TextSecondary, fontSize = tanweerTextSize(11f))
                }
            }
            IconButton(
                onClick = {
                    loadOverview()
                    loadStudentsTable(tablePage)
                },
                modifier = Modifier.minimumInteractiveComponentSize()
            ) {
                Icon(Icons.Default.Refresh, contentDescription = "تحديث التقارير", tint = CyanAccent)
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
                    title = "تعذر تحميل التقارير",
                    subtitle = overviewError!!,
                    icon = "📊",
                    actionButtonText = "إعادة المحاولة",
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
                            label = { Text("كل الشعب") }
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
                                label = { Text("عرض كل الواجبات ✕") }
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
                            title = "نسبة التسليم",
                            value = metrics.submissionRate?.let { "${it.toInt()}%" } ?: "N/A",
                            subtitle = "${metrics.submittedCount} من ${metrics.expectedSubmissionsDenominator}",
                            color = CyanAccent,
                            modifier = Modifier.weight(1f)
                        )
                        ReportKpiBox(
                            title = "متوسط الدرجات",
                            value = metrics.averagePercentage?.let { "${it.toInt()}%" } ?: "N/A",
                            subtitle = "${metrics.gradedCount} مقيّم • ${metrics.pendingReviewCount} مراجعة",
                            color = EmeraldGreen,
                            modifier = Modifier.weight(1f)
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        ReportKpiBox(
                            title = "في الموعد / متأخر",
                            value = "${metrics.onTimeCount} / ${metrics.lateCount}",
                            subtitle = "فائت: ${metrics.missingCount} • طلبة: ${metrics.activeStudentsCount}",
                            color = WarmAmber,
                            modifier = Modifier.weight(1f)
                        )
                        ReportKpiBox(
                            title = "تقدم قراءة الدروس",
                            value = metrics.lessonCompletionRate?.let { "${it.toInt()}%" } ?: "N/A",
                            subtitle = "مؤشر منفصل عن الدرجات",
                            color = ElectricBlue,
                            modifier = Modifier.weight(1f)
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
                            Text(
                                text = "تحليل الواجب: ${hwAna.homework?.title ?: ""}",
                                color = WarmAmber,
                                fontWeight = FontWeight.Bold,
                                fontSize = tanweerTextSize(14f)
                            )
                            Text(
                                text = "المسلّم: ${hwAna.summary.submittedCount}/${hwAna.summary.totalStudents} • الفائت: ${hwAna.summary.missingCount} • أدنى/أعلى: ${hwAna.summary.minPercentage?.toInt() ?: "N/A"}% - ${hwAna.summary.maxPercentage?.toInt() ?: "N/A"}%",
                                color = TextSecondary,
                                fontSize = tanweerTextSize(12f)
                            )
                            if (hwAna.questionAnalytics.isNotEmpty()) {
                                Text("صعوبة الأسئلة:", color = CyanAccent, fontWeight = FontWeight.Bold, fontSize = tanweerTextSize(12f))
                                hwAna.questionAnalytics.forEach { q ->
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Text(
                                            text = "س${q.sortOrder + 1}: ${q.promptText.take(40)}",
                                            color = TextPrimary,
                                            fontSize = tanweerTextSize(11f),
                                            modifier = Modifier.weight(1f)
                                        )
                                        Text(
                                            text = q.correctRate?.let { "صحيح ${it.toInt()}%" } ?: "N/A",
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
                        CohortInsightCard("أفضل 5 طلاب أداءً 🏆", data.topStudents, EmeraldGreen)
                    }
                }
                if (data.bottomStudents.isNotEmpty()) {
                    item {
                        CohortInsightCard("طلبة بحاجة لدعم أكاديمي 🎯", data.bottomStudents, RubyRed)
                    }
                }
                if (data.improvedStudents.isNotEmpty() || data.decliningStudents.isNotEmpty()) {
                    item {
                        GlassCard(modifier = Modifier.fillMaxWidth(), backgroundColor = MidnightSurface) {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("مقارنة التحسن والتراجع", color = CyanAccent, fontWeight = FontWeight.Bold, fontSize = tanweerTextSize(13f))
                                data.improvedStudents.take(3).forEach { st ->
                                    Text(
                                        text = "⬆️ تحسن: ${st.fullName} (+${st.trendDelta?.toInt() ?: 0}%)",
                                        color = EmeraldGreen,
                                        fontSize = tanweerTextSize(12f)
                                    )
                                }
                                data.decliningStudents.take(3).forEach { st ->
                                    Text(
                                        text = "⬇️ تراجع: ${st.fullName} (${st.trendDelta?.toInt() ?: 0}%)",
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
                        CohortInsightCard("طلبة لديهم واجبات فائتة متكررة ⚠️", data.highMissingStudents, WarmAmber, showMissing = true)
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
            title = { Text("تفاصيل فئة: ${b.label}", color = CyanAccent, fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    text = "عدد الطلبة في هذه الفئة: ${b.count} طالب.\nتمت تصفية جدول الطلبة بالأسفل لعرض طلبة هذه الفئة.",
                    color = TextPrimary,
                    fontSize = tanweerTextSize(13f)
                )
            },
            confirmButton = {
                TextButton(onClick = { selectedBucketModal = null }) {
                    Text("حسناً", color = CyanAccent)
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
                        text = if (showMissing) "فائت: ${s.missingCount}"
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
