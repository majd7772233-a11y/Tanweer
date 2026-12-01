package com.magd.tanweer.util

import com.magd.tanweer.data.model.ExamItem
import com.magd.tanweer.data.model.SubjectItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExamCategoryPolicyTest {
    @Test
    fun categoriesRemainSeparateEvenWhenDatesMatch() {
        val sections = ExamCategoryPolicy.partition(
            listOf(
                exam("m", "MONTHLY", "2026-12-10"),
                exam("o", "ORAL", "2026-12-10"),
                exam("h", "MIDTERM", "2026-12-10"),
                exam("f", "FINAL", "2026-12-10")
            )
        )

        assertEquals(listOf("m"), sections.monthly.map { it.id })
        assertEquals(listOf("o"), sections.oral.map { it.id })
        assertEquals(listOf("h"), sections.midterm.map { it.id })
        assertEquals(listOf("f"), sections.final.map { it.id })
    }

    @Test
    fun legacyQuizRemainsInMonthlyCategoryOnly() {
        val sections = ExamCategoryPolicy.partition(listOf(exam("legacy", "QUIZ", "2026-12-02")))
        assertEquals(listOf("legacy"), sections.monthly.map { it.id })
        assertTrue(sections.oral.isEmpty())
        assertTrue(sections.midterm.isEmpty())
        assertTrue(sections.final.isEmpty())
    }

    @Test
    fun monthCountOnlyCountsMonthlyRows() {
        val exams = listOf(
            exam("m1", "MONTHLY", "2026-12-01"),
            exam("m2", "MONTHLY", "2026-12-15"),
            exam("f", "FINAL", "2026-12-15"),
            exam("h", "MIDTERM", "2026-12-15")
        )
        assertEquals(2, ExamCategoryPolicy.count(exams, "MONTHLY"))
        assertEquals(4, ExamCategoryPolicy.count(exams, null))
    }

    @Test
    fun excludesPeAndActivityFromNewExamSelector() {
        val subjects = listOf(subject("math"), subject("pe"), subject("activity"), subject("science"))
        val available = ExamCategoryPolicy.subjectsForEditor(subjects, null)
        assertEquals(listOf("math", "science"), available.map { it.id })
        assertFalse(ExamCategoryPolicy.isAllowedForNewExam("pe"))
        assertFalse(ExamCategoryPolicy.isAllowedForNewExam("activity"))
    }

    @Test
    fun preservesLegacyPeOrActivityOnlyWhenEditingThatExistingRow() {
        val subjects = listOf(subject("math"), subject("pe"), subject("activity"))
        assertEquals(
            listOf("math", "pe"),
            ExamCategoryPolicy.subjectsForEditor(subjects, "pe").map { it.id }
        )
        assertEquals(
            listOf("math", "activity"),
            ExamCategoryPolicy.subjectsForEditor(subjects, "activity").map { it.id }
        )
    }

    private fun exam(id: String, type: String, date: String) = ExamItem(
        id = id,
        groupId = "group",
        examDate = date,
        subjectId = "math",
        title = id,
        examType = type
    )

    private fun subject(id: String) = SubjectItem(id, id, "", "#000000")
}
