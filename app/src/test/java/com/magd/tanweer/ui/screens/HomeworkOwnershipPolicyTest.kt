package com.magd.tanweer.ui.screens

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeworkOwnershipPolicyTest {
    @Test
    fun syncedHomeworkOwnerCanEditAndDelete() {
        assertTrue(HomeworkOwnershipPolicy.canEdit("student_1", "SYNCED", "student_1"))
        assertTrue(HomeworkOwnershipPolicy.canDelete("student_1", "SYNCED", "student_1"))
    }

    @Test
    fun anotherStudentCannotEditOrDelete() {
        assertFalse(HomeworkOwnershipPolicy.canEdit("student_1", "SYNCED", "student_2"))
        assertFalse(HomeworkOwnershipPolicy.canDelete("student_1", "SYNCED", "student_2"))
    }

    @Test
    fun editPermissionDoesNotImplicitlyGrantDeletePermission() {
        assertTrue(
            HomeworkOwnershipPolicy.canEdit(
                createdBy = "student_1",
                syncStatus = "SYNCED",
                currentUserId = "teacher_1",
                canEditOthers = true
            )
        )
        assertFalse(
            HomeworkOwnershipPolicy.canDelete(
                createdBy = "student_1",
                syncStatus = "SYNCED",
                currentUserId = "teacher_1"
            )
        )
    }

    @Test
    fun deletePermissionDoesNotImplicitlyGrantEditPermission() {
        assertFalse(
            HomeworkOwnershipPolicy.canEdit(
                createdBy = "student_1",
                syncStatus = "SYNCED",
                currentUserId = "admin_1"
            )
        )
        assertTrue(
            HomeworkOwnershipPolicy.canDelete(
                createdBy = "student_1",
                syncStatus = "SYNCED",
                currentUserId = "admin_1",
                canDeleteOthers = true
            )
        )
    }

    @Test
    fun legacyHomeworkWithoutCreatorFailsClosed() {
        assertFalse(HomeworkOwnershipPolicy.canEdit("", "SYNCED", "student_1"))
        assertFalse(HomeworkOwnershipPolicy.canDelete("", "SYNCED", "student_1"))
    }

    @Test
    fun blankCurrentUserFailsClosed() {
        assertFalse(HomeworkOwnershipPolicy.canEdit("student_1", "SYNCED", " "))
        assertFalse(HomeworkOwnershipPolicy.canDelete("student_1", "SYNCED", " "))
    }

    @Test
    fun unconfirmedHomeworkCannotBeEditedOrDeletedEvenWithRolePermission() {
        listOf("PENDING", "SYNCING", "FAILED", "DELETE_PENDING", "LOCAL").forEach { status ->
            assertFalse(HomeworkOwnershipPolicy.canEdit("student_1", status, "student_1", true))
            assertFalse(HomeworkOwnershipPolicy.canDelete("student_1", status, "student_1", true))
        }
    }

    @Test
    fun studentsAndPlainModeratorsCannotCreateOrManageV2Homeworks() {
        val student = com.magd.tanweer.data.model.User(
            id = "stu_1",
            fullName = "طالب",
            phoneNumber = "0500000001",
            role = "STUDENT"
        )
        val moderator = com.magd.tanweer.data.model.User(
            id = "mod_1",
            fullName = "مشرف",
            phoneNumber = "0500000002",
            role = "MODERATOR"
        )
        val teacher = com.magd.tanweer.data.model.User(
            id = "tch_1",
            fullName = "أستاذ",
            phoneNumber = "0500000003",
            role = "TEACHER"
        )
        val admin = com.magd.tanweer.data.model.User(
            id = "adm_1",
            fullName = "إداري",
            phoneNumber = "0500000004",
            role = "ADMIN"
        )

        assertFalse(HomeworkOwnershipPolicy.canCreateHomework(null))
        assertFalse(HomeworkOwnershipPolicy.canCreateHomework(student))
        assertFalse(HomeworkOwnershipPolicy.canCreateHomework(student, groupRole = "STUDENT"))
        assertFalse(HomeworkOwnershipPolicy.canCreateHomework(moderator))
        assertFalse(HomeworkOwnershipPolicy.canCreateHomework(moderator, groupRole = "MODERATOR"))

        assertTrue(HomeworkOwnershipPolicy.canCreateHomework(teacher))
        assertTrue(HomeworkOwnershipPolicy.canCreateHomework(admin))

        assertTrue(HomeworkOwnershipPolicy.canManageV2Homework(teacher, createdBy = "tch_1"))
        assertFalse(HomeworkOwnershipPolicy.canManageV2Homework(teacher, createdBy = "tch_2"))
        assertTrue(HomeworkOwnershipPolicy.canManageV2Homework(admin, createdBy = "tch_2"))
    }

    @Test
    fun subjectAllowedQuestionTypesPolicyScopesTypesToAssignedSubject() {
        val mathTypes = com.magd.tanweer.data.model.SubjectAllowedQuestionTypesPolicy.allowedTypesForSubject("sub_math")
        assertFalse(mathTypes.contains(com.magd.tanweer.data.model.HomeworkV2QuestionType.QURAN_MEANING))
        assertFalse(mathTypes.contains(com.magd.tanweer.data.model.HomeworkV2QuestionType.TRANSLATION))
        assertFalse(mathTypes.contains(com.magd.tanweer.data.model.HomeworkV2QuestionType.HISTORY_DATE))
        assertFalse(mathTypes.contains(com.magd.tanweer.data.model.HomeworkV2QuestionType.HADITH_MEANING))
        assertTrue(mathTypes.contains(com.magd.tanweer.data.model.HomeworkV2QuestionType.MCQ))

        val quranTypes = com.magd.tanweer.data.model.SubjectAllowedQuestionTypesPolicy.allowedTypesForSubject("sub_quran")
        assertTrue(quranTypes.contains(com.magd.tanweer.data.model.HomeworkV2QuestionType.QURAN_MEANING))
        assertFalse(quranTypes.contains(com.magd.tanweer.data.model.HomeworkV2QuestionType.TRANSLATION))

        val englishTypes = com.magd.tanweer.data.model.SubjectAllowedQuestionTypesPolicy.allowedTypesForSubject("english")
        assertTrue(englishTypes.contains(com.magd.tanweer.data.model.HomeworkV2QuestionType.TRANSLATION))

        val historyTypes = com.magd.tanweer.data.model.SubjectAllowedQuestionTypesPolicy.allowedTypesForSubject("sub_history")
        assertTrue(historyTypes.contains(com.magd.tanweer.data.model.HomeworkV2QuestionType.HISTORY_DATE))

        val islamicTypes = com.magd.tanweer.data.model.SubjectAllowedQuestionTypesPolicy.allowedTypesForSubject("sub_islamic")
        assertTrue(islamicTypes.contains(com.magd.tanweer.data.model.HomeworkV2QuestionType.HADITH_MEANING))
    }
}
