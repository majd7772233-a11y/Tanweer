package com.magd.tanweer.util

import com.magd.tanweer.data.model.ExamItem
import com.magd.tanweer.data.model.SubjectItem

data class ExamCategorySections(
    val monthly: List<ExamItem>,
    val oral: List<ExamItem>,
    val midterm: List<ExamItem>,
    val final: List<ExamItem>
)

/** Keeps each exam type in its own category; matching dates never merge categories. */
object ExamCategoryPolicy {
    private val nonExamSubjects = setOf("pe", "activity")

    fun typeOf(exam: ExamItem): String? = ApiDisplayValuePolicy.examTypeKey(exam.examType)

    fun partition(exams: List<ExamItem>): ExamCategorySections {
        val sorted = exams.sortedByDescending(ExamItem::examDate)
        return ExamCategorySections(
            monthly = sorted.filter { typeOf(it) == "MONTHLY" },
            oral = sorted.filter { typeOf(it) == "ORAL" },
            midterm = sorted.filter { typeOf(it) == "MIDTERM" },
            final = sorted.filter { typeOf(it) == "FINAL" }
        )
    }

    fun count(exams: List<ExamItem>, type: String?): Int =
        if (type == null) exams.size else exams.count { typeOf(it) == type }

    fun isAllowedForNewExam(subjectId: String): Boolean =
        subjectId.trim().lowercase() !in nonExamSubjects

    /**
     * Hides PE/activity from new selectors but retains a legacy selected subject when
     * editing an existing row, so the user can save unrelated changes without changing it.
     */
    fun subjectsForEditor(subjects: List<SubjectItem>, existingSubjectId: String?): List<SubjectItem> {
        val allowed = subjects.filter { isAllowedForNewExam(it.id) }
        val legacySubject = existingSubjectId?.takeIf { !isAllowedForNewExam(it) }
            ?.let { id -> subjects.firstOrNull { it.id == id } }
        return if (legacySubject != null && allowed.none { it.id == legacySubject.id }) {
            allowed + legacySubject
        } else {
            allowed
        }
    }
}
