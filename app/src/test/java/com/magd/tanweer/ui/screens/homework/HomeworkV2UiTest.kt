package com.magd.tanweer.ui.screens.homework

import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.magd.tanweer.data.model.*
import com.magd.tanweer.ui.theme.TanweerTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "ar")
class HomeworkV2UiTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun studentHomeworkCardDistinguishesApprovedGradeFromPendingReview() {
        val gradedCard = StudentHomeworkCardV2(
            id = "hw_graded",
            groupId = "class_11_B",
            subjectId = "sub_math",
            subjectName = "الرياضيات",
            title = "المتتاليات الحسابية",
            dueDate = "2026-12-20",
            kind = "INTERACTIVE",
            studentStatus = "GRADED",
            totalPoints = 10.0,
            approvedScore = 9.0,
            approvedPercentage = 90.0,
            gradeVisible = true
        )
        val pendingCard = StudentHomeworkCardV2(
            id = "hw_pending",
            groupId = "class_11_B",
            subjectId = "sub_arabic",
            subjectName = "اللغة العربية",
            title = "تلخيص النص الأدبي",
            dueDate = "2026-12-22",
            kind = "NOTEBOOK",
            studentStatus = "SUBMITTED",
            totalPoints = 10.0,
            gradeVisible = false
        )

        composeRule.setContent {
            TanweerTheme(fontScale = 1.3f) {
                androidx.compose.foundation.layout.Column {
                    StudentHomeworkCardItem(card = gradedCard, onClick = {})
                    StudentHomeworkCardItem(card = pendingCard, onClick = {})
                }
            }
        }

        composeRule.onNodeWithText("الدرجة: 9.0 / 10.0 (90%)").assertIsDisplayed()
        composeRule.onNodeWithText("بانتظار مراجعة المعلم").assertIsDisplayed()
    }

    @Test
    fun quizAttemptReceiptHidesUnapprovedScoreAndShowsWaitingMessage() {
        composeRule.setContent {
            TanweerTheme {
                HomeworkAttemptReceiptView(
                    homeworkTitle = "واجب النحو والتطبيق",
                    result = SubmitAttemptV2Response(
                        success = true,
                        attemptId = "att_1",
                        status = "NEEDS_REVIEW",
                        gradeVisible = false,
                        finalScore = null,
                        message = "تم حفظ التسليم وبانتظار مراجعة واعتماد المعلم."
                    ),
                    onDone = {}
                )
            }
        }

        composeRule.onNodeWithTag("homework_attempt_summary").assertIsDisplayed()
        composeRule.onNodeWithText("تم استلام تسليمك بنجاح").assertIsDisplayed()
        composeRule.onNodeWithText("تم حفظ التسليم وبانتظار مراجعة واعتماد المعلم.").assertIsDisplayed()
    }

    @Test
    fun teacherQuestionEditorShowsOnlySubjectAllowedScopedTypes() {
        var addedQuestions: List<QuestionAuthorInput> = emptyList()

        composeRule.setContent {
            TanweerTheme {
                HomeworkQuestionsStepEditor(
                    subjectId = "sub_quran",
                    questions = emptyList(),
                    onQuestionsChanged = { addedQuestions = it },
                    onPreviewQuestion = {}
                )
            }
        }

        composeRule.onNodeWithTag("add_q_type_MCQ").assertIsDisplayed()
        composeRule.onNodeWithTag("add_q_type_QURAN_MEANING").assertIsDisplayed().performClick()
        assertEquals(0, composeRule.onAllNodesWithTag("add_q_type_TRANSLATION").fetchSemanticsNodes().size)
        assertEquals(0, composeRule.onAllNodesWithTag("add_q_type_HISTORY_DATE").fetchSemanticsNodes().size)
        assertEquals(0, composeRule.onAllNodesWithTag("add_q_type_HADITH_MEANING").fetchSemanticsNodes().size)

        composeRule.runOnIdle {
            assertEquals(1, addedQuestions.size)
            assertEquals("QURAN_MEANING", addedQuestions.first().questionType)
        }
    }

    @Test
    fun analyticsChartsAndStickyStudentsTableRenderNaForUngradedAndSortControls() {
        val buckets = listOf(
            GradeDistributionBucket(tier = "EXCELLENT", label = "ممتاز", count = 3),
            GradeDistributionBucket(tier = "INCOMPLETE_EVALUATION", label = "غير مكتمل", count = 2)
        )
        val table = TeacherStudentsTableResponse(
            page = 1,
            totalPages = 2,
            totalCount = 15,
            rows = listOf(
                StudentPerformanceTableRow(
                    studentId = "stu_1",
                    fullName = "أحمد سالم",
                    groupId = "class_11_B",
                    groupName = "11-ب",
                    assignedCount = 4,
                    submittedCount = 4,
                    averagePercentage = 92.0,
                    gradeTier = "EXCELLENT",
                    lessonsCompletedCount = 3,
                    totalLessonsCount = 5
                ),
                StudentPerformanceTableRow(
                    studentId = "stu_2",
                    fullName = "زياد محمود",
                    groupId = "class_11_B",
                    groupName = "11-ب",
                    assignedCount = 4,
                    submittedCount = 1,
                    averagePercentage = null,
                    gradeTier = "INCOMPLETE_EVALUATION",
                    lessonsCompletedCount = 1,
                    totalLessonsCount = 5
                )
            )
        )

        var lastSortedCol = ""
        composeRule.setContent {
            TanweerTheme(fontScale = 1.3f) {
                androidx.compose.foundation.layout.Column(
                    modifier = Modifier.verticalScroll(rememberScrollState())
                ) {
                    GradeDistributionChartCard(buckets = buckets, selectedTier = null, onBucketTapped = {})
                    HomeworkStudentsTableSection(
                        tableResponse = table,
                        isLoading = false,
                        query = "",
                        selectedTierFilter = null,
                        sortBy = "averagePercentage",
                        sortDir = "desc",
                        onQueryChange = {},
                        onTierFilterChange = {},
                        onSortChange = { lastSortedCol = it },
                        onPageChange = {}
                    )
                }
            }
        }

        composeRule.onNodeWithTag("grade_distribution_chart").assertIsDisplayed()
        composeRule.onNodeWithTag("teacher_students_table").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("أحمد سالم").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("زياد محمود").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("N/A").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("sort_col_fullName").performScrollTo().performClick()

        composeRule.runOnIdle {
            assertEquals("fullName", lastSortedCol)
        }
    }
}
