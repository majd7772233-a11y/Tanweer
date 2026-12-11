package com.magd.tanweer.data.model

import android.app.NotificationManager
import android.content.Context
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import com.magd.tanweer.data.notifications.TanweerNotificationManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class HomeworkV2PipelineTest {

    @Test
    fun `question mapper round-trips all 9 question types accurately`() {
        val inputs = listOf(
            QuestionAuthorInput(
                id = "q_tf",
                questionType = HomeworkV2QuestionType.TRUE_FALSE.apiValue,
                promptText = "الماء مركب من هيدروجين وأكسجين",
                explanationText = "H2O",
                points = 2.0,
                options = listOf(
                    QuestionOptionAuthorInput(id = "tf_true", text = "صح"),
                    QuestionOptionAuthorInput(id = "tf_false", text = "خطأ")
                ),
                answerMode = "BOOLEAN",
                answerKey = AnswerKeyAuthorInput(booleanValue = true, correctOptionIds = listOf("tf_true"))
            ),
            QuestionAuthorInput(
                id = "q_fb",
                questionType = HomeworkV2QuestionType.FILL_BLANK.apiValue,
                promptText = "عاصمة مصر هي ____",
                points = 2.0,
                answerMode = "BLANKS",
                answerKey = AnswerKeyAuthorInput(blanks = listOf(listOf("القاهرة", "القاهره"))),
                acceptedAlternates = listOf("مدينة القاهرة")
            ),
            QuestionAuthorInput(
                id = "q_mcq",
                questionType = HomeworkV2QuestionType.MCQ.apiValue,
                promptText = "اختر الأعداد الأولية",
                points = 3.0,
                options = listOf(
                    QuestionOptionAuthorInput(id = "opt_1", text = "2"),
                    QuestionOptionAuthorInput(id = "opt_2", text = "3"),
                    QuestionOptionAuthorInput(id = "opt_3", text = "4")
                ),
                answerMode = "OPTION_MULTI",
                answerKey = AnswerKeyAuthorInput(correctOptionIds = listOf("opt_1", "opt_2"))
            ),
            QuestionAuthorInput(
                id = "q_match",
                questionType = HomeworkV2QuestionType.MATCHING.apiValue,
                promptText = "صل العنصر برمزه",
                points = 4.0,
                options = listOf(
                    QuestionOptionAuthorInput(id = "l1", text = "الذهب", rightId = "r1", rightText = "Au"),
                    QuestionOptionAuthorInput(id = "l2", text = "الفضة", rightId = "r2", rightText = "Ag")
                ),
                answerMode = "MATCHING_PAIRS"
            ),
            QuestionAuthorInput(
                id = "q_order",
                questionType = HomeworkV2QuestionType.ORDERING.apiValue,
                promptText = "رتب الخطوات",
                points = 3.0,
                orderingItems = listOf(
                    QuestionOptionAuthorInput(id = "o1", text = "أولاً"),
                    QuestionOptionAuthorInput(id = "o2", text = "ثانياً"),
                    QuestionOptionAuthorInput(id = "o3", text = "ثالثاً")
                ),
                answerMode = "ORDERED_LIST"
            ),
            QuestionAuthorInput(
                id = "q_hist",
                questionType = HomeworkV2QuestionType.HISTORY_DATE.apiValue,
                promptText = "متى كانت غزوة بدر؟",
                points = 2.0,
                answerMode = "HISTORICAL_YEAR",
                answerKey = AnswerKeyAuthorInput(expectedYear = 2, toleranceYears = 0, era = "هـ"),
                acceptedAlternates = listOf("2 هـ", "السنة الثانية للهجرة")
            ),
            QuestionAuthorInput(
                id = "q_trans",
                questionType = HomeworkV2QuestionType.TRANSLATION.apiValue,
                promptText = "Translate: Knowledge is light",
                points = 3.0,
                answerMode = "TEXT_RUBRIC",
                answerKey = AnswerKeyAuthorInput(acceptedTexts = listOf("العلم نور", "المعرفة نور")),
                rubricPoints = listOf(RubricPointInput(id = "rb_1", label = "معنى العلم", keywords = listOf("علم", "معرفة"), points = 1.5)),
                acceptedAlternates = listOf("إن العلم نور")
            ),
            QuestionAuthorInput(
                id = "q_quran",
                questionType = HomeworkV2QuestionType.QURAN_MEANING.apiValue,
                promptText = "ما معنى كلمة (الغاسق)؟",
                points = 2.0,
                answerMode = "TEXT_RUBRIC",
                answerKey = AnswerKeyAuthorInput(acceptedTexts = listOf("الليل إذا أظلم")),
                rubricPoints = listOf(RubricPointInput(id = "rb_q", label = "دلالة الليل والظلام", keywords = listOf("الليل", "أظلم"), points = 2.0))
            ),
            QuestionAuthorInput(
                id = "q_hadith",
                questionType = HomeworkV2QuestionType.HADITH_MEANING.apiValue,
                promptText = "اشرح المقصود بـ (إنما الأعمال بالنيات)",
                points = 4.0,
                answerMode = "TEXT_RUBRIC",
                answerKey = AnswerKeyAuthorInput(acceptedTexts = listOf("قبول العمل مرتبط بالإخلاص والقصد")),
                rubricPoints = listOf(
                    RubricPointInput(id = "rb_h1", label = "شرط الإخلاص", keywords = listOf("إخلاص", "نية"), points = 2.0),
                    RubricPointInput(id = "rb_h2", label = "أثر النية في الثواب", keywords = listOf("ثواب", "قبول"), points = 2.0)
                )
            )
        )

        val payloads = inputs.mapIndexed { idx, q -> HomeworkQuestionMapper.toServerPayload(q, idx + 1) }
        val roundTripped = payloads.map(HomeworkQuestionMapper::fromServerPayload)

        assertEquals(9, roundTripped.size)
        assertEquals(true, roundTripped[0].answerKey.booleanValue)
        assertEquals("H2O", roundTripped[0].explanationText)
        assertEquals(listOf("القاهرة", "القاهره"), roundTripped[1].answerKey.blanks.first())
        assertEquals(listOf("opt_1", "opt_2"), roundTripped[2].answerKey.correctOptionIds)
        assertEquals("OPTION_MULTI", roundTripped[2].answerMode)
        assertEquals(listOf(mapOf("leftId" to "l1", "rightId" to "r1"), mapOf("leftId" to "l2", "rightId" to "r2")), roundTripped[3].answerKey.pairs)
        assertEquals(listOf("o1", "o2", "o3"), roundTripped[4].answerKey.orderedItemIds)
        assertEquals(3, roundTripped[4].orderingItems.size)
        assertEquals(2, roundTripped[5].answerKey.expectedYear)
        assertEquals("هـ", roundTripped[5].answerKey.era)
        assertTrue(roundTripped[6].answerKey.acceptedTexts.contains("العلم نور"))
        assertEquals(1, roundTripped[6].rubricPoints.size)
        assertEquals("الليل إذا أظلم", roundTripped[7].answerKey.acceptedTexts.first())
        assertEquals(2, roundTripped[8].rubricPoints.size)
    }

    @Test
    fun `attempt answer wire mapper and saved draft extraction preserve structured answers`() {
        val tfQuestion = SanitizedStudentQuestionV2(
            id = "q_tf",
            questionType = "TRUE_FALSE",
            promptText = "سؤال صح وخطأ",
            options = listOf(
                StudentOptionV2(id = "opt_t", optionKey = "true", optionText = "صح"),
                StudentOptionV2(id = "opt_f", optionKey = "false", optionText = "خطأ")
            ),
            savedDraft = ServerSavedQuestionDraftWrapper(
                selectedIds = listOf("opt_f"),
                payload = ServerSavedDraftQuestionPayload(booleanValue = false, selectedIds = listOf("opt_f"))
            )
        )
        val matchingQuestion = SanitizedStudentQuestionV2(
            id = "q_m",
            questionType = "MATCHING",
            promptText = "صل",
            savedDraft = ServerSavedQuestionDraftWrapper(
                payload = ServerSavedDraftQuestionPayload(
                    pairs = listOf(mapOf("leftId" to "l1", "rightId" to "r2"))
                )
            )
        )
        val orderingQuestion = SanitizedStudentQuestionV2(
            id = "q_o",
            questionType = "ORDERING",
            promptText = "رتب",
            items = listOf(OrderingItemV2("a", "أ"), OrderingItemV2("b", "ب")),
            savedDraft = ServerSavedQuestionDraftWrapper(
                payload = ServerSavedDraftQuestionPayload(orderedIds = listOf("b", "a"))
            )
        )

        val response = AttemptStartV2Response(
            questions = listOf(tfQuestion, matchingQuestion, orderingQuestion),
            savedDraftAnswers = emptyMap()
        )
        val merged = response.mergedSavedDraftAnswers()
        assertEquals(false, merged["q_tf"]?.booleanValue)
        assertEquals(mapOf("l1" to "r2"), merged["q_m"]?.pairs)
        assertEquals(listOf("b", "a"), merged["q_o"]?.orderedItemIds)

        val wire = AttemptAnswerWireMapper.toWireItems(
            drafts = listOf(
                SavedQuestionDraftV2(questionId = "q_tf", booleanValue = true),
                merged.getValue("q_m"),
                merged.getValue("q_o")
            ),
            questions = listOf(tfQuestion, matchingQuestion, orderingQuestion)
        )
        assertEquals(listOf("opt_t"), wire[0].payload.selectedIds)
        assertEquals(true, wire[0].payload.booleanValue)
        assertEquals(listOf(mapOf("leftId" to "l1", "rightId" to "r2")), wire[1].payload.pairs)
        assertEquals(listOf("b", "a"), wire[2].payload.orderedIds)
    }

    @Test
    fun `zero-page lessons stay non-completed under honest reading-only policy`() {
        val progress = ContentProgressItem(
            contentId = "lesson_text_only",
            studentId = "student_1",
            groupId = "g1",
            progressPercent = 0.0,
            viewedPagesCount = 0,
            totalPagesCount = 0,
            isCompleted = false,
            progressStage = "OPENED",
            completionPolicy = "READING_ONLY_NO_PAGES"
        )
        assertFalse(progress.isCompleted)
        assertNull(progress.lastVerifiedPageId)
        assertEquals(
            "درس للقراءة (بلا صفحات)",
            HomeworkV2StatusLabels.lessonProgressStageLabel(progress.progressStage, progress.completionPolicy)
        )
    }

    @Test
    fun `notification manager registers all homework v2 push channels`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        TanweerNotificationManager.initChannel(context)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            assertNotNull(nm.getNotificationChannel(TanweerNotificationManager.CHANNEL_ID))
            assertNotNull(nm.getNotificationChannel(TanweerNotificationManager.CHANNEL_HOMEWORK_UPDATES))
            assertNotNull(nm.getNotificationChannel(TanweerNotificationManager.CHANNEL_HOMEWORK_REMINDERS))
            assertNotNull(nm.getNotificationChannel(TanweerNotificationManager.CHANNEL_HOMEWORK_REVIEWS))
        }
    }
}
