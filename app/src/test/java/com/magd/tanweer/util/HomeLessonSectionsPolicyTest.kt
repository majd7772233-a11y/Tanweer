package com.magd.tanweer.util

import com.magd.tanweer.data.model.ContentItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeLessonSectionsPolicyTest {
    @Test
    fun scheduledSubjectsNeverEnterTheExtraSection() {
        val groups = HomeLessonSectionsPolicy.extraLessons(
            scheduledSubjectIds = setOf("math", "arabic"),
            contents = listOf(content("1", "math"), content("2", "science"))
        )

        assertEquals(listOf("science"), groups.map { it.subjectId })
    }

    @Test
    fun keepsEveryDistinctLessonForTheSameUnscheduledSubject() {
        val groups = HomeLessonSectionsPolicy.extraLessons(
            scheduledSubjectIds = emptySet(),
            contents = listOf(content("1", "science"), content("2", "science"), content("3", "science"))
        )

        assertEquals(1, groups.size)
        assertEquals(listOf("3", "2", "1"), groups.single().lessons.map { it.id })
    }

    @Test
    fun duplicateContentIdsAreShownOnlyOnce() {
        val first = content("same", "science", title = "first")
        val duplicate = content("same", "science", title = "duplicate")
        val groups = HomeLessonSectionsPolicy.extraLessons(emptySet(), listOf(first, duplicate))

        assertEquals(1, groups.single().lessons.size)
        assertEquals("first", groups.single().lessons.single().title)
    }

    @Test
    fun preservesUnknownSubjectIdsAndUsesSavedSubjectName() {
        val groups = HomeLessonSectionsPolicy.extraLessons(
            scheduledSubjectIds = setOf("math"),
            contents = listOf(content("1", "retired_subject", subjectName = "???? ?????"))
        )

        assertEquals(1, groups.size)
        assertEquals("retired_subject", groups.single().subjectId)
        assertEquals("???? ?????", groups.single().subjectName)
    }

    @Test
    fun blankSubjectIdFallsBackToSavedNameAndDoesNotHideLesson() {
        val groups = HomeLessonSectionsPolicy.extraLessons(
            scheduledSubjectIds = setOf("math"),
            contents = listOf(content("1", "", subjectName = "???? ?? ???????"))
        )

        assertEquals(1, groups.size)
        assertNull(groups.single().subjectId)
        assertEquals("???? ?? ???????", groups.single().subjectName)
        assertEquals("1", groups.single().lessons.single().id)
    }

    @Test
    fun groupsBlankIdsBySavedNameAndHasAStableUnknownFallback() {
        val groups = HomeLessonSectionsPolicy.extraLessons(
            scheduledSubjectIds = emptySet(),
            contents = listOf(
                content("1", " ", subjectName = "??????"),
                content("2", "", subjectName = "??????"),
                content("3", "", subjectName = "")
            )
        )

        assertEquals(2, groups.size)
        assertTrue(groups.any { it.subjectName == "??????" && it.lessons.size == 2 })
        assertTrue(groups.any { it.subjectName.isBlank() && it.lessons.single().id == "3" })
    }

    private fun content(
        id: String,
        subjectId: String,
        subjectName: String = "????",
        title: String = id,
        createdAt: Long = id.hashCode().toLong()
    ) = ContentItem(
        id = id,
        groupId = "group",
        studyDate = "2026-11-30",
        subjectId = subjectId,
        title = title,
        createdBy = "user",
        authorName = "Student",
        authorGradeSection = "9A",
        createdAt = createdAt,
        subjectName = subjectName
    )
}
