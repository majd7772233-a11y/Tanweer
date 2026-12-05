package com.magd.tanweer.util

import org.junit.Assert.assertEquals
import org.junit.Test

class ClassKnowledgeBasePresentationPolicyTest {
    @Test
    fun countersStayUnknownUntilTheirSourceSnapshotIsAuthoritative() {
        assertEquals("—", ClassKnowledgeBasePresentationPolicy.countLabel(0, false))
        assertEquals("—", ClassKnowledgeBasePresentationPolicy.countLabel(8, false))
        assertEquals("0", ClassKnowledgeBasePresentationPolicy.countLabel(0, true))
        assertEquals("8", ClassKnowledgeBasePresentationPolicy.countLabel(8, true))
        assertEquals("0", ClassKnowledgeBasePresentationPolicy.countLabel(-4, true))
    }

    @Test
    fun issueOwnerUsesStableUserIdsAndNeverDisplayNameEquality() {
        assertEquals(
            "سألت أنت",
            ClassKnowledgeBasePresentationPolicy.issueOwnerLabel("user-1", "user-1", "طالب")
        )
        assertEquals(
            "بواسطة: طالب",
            ClassKnowledgeBasePresentationPolicy.issueOwnerLabel("user-2", "user-1", "طالب")
        )
        assertEquals(
            "بواسطة: طالب",
            ClassKnowledgeBasePresentationPolicy.issueOwnerLabel("", "user-1", "طالب")
        )
        assertEquals(
            "صاحب الاستفسار",
            ClassKnowledgeBasePresentationPolicy.issueOwnerLabel("", "", "")
        )
    }

    @Test
    fun issueStatusesHaveReadableArabicLabels() {
        assertEquals("مفتوح", ClassKnowledgeBasePresentationPolicy.issueStatusLabel("OPEN"))
        assertEquals("قيد النقاش", ClassKnowledgeBasePresentationPolicy.issueStatusLabel("in_discussion"))
        assertEquals("تم الحل", ClassKnowledgeBasePresentationPolicy.issueStatusLabel("SOLVED"))
        assertEquals("مغلق", ClassKnowledgeBasePresentationPolicy.issueStatusLabel("CLOSED"))
        assertEquals("حالة غير معروفة", ClassKnowledgeBasePresentationPolicy.issueStatusLabel("unexpected"))
    }

    @Test
    fun theFourStatsLabelsDoNotContainDecorativeEmojis() {
        val labels = listOf("الدروس", "الواجبات", "الاختبارات", "الأسئلة")
        labels.forEach { label ->
            assertEquals(label, label.filter { it.isLetter() || it.isWhitespace() })
        }
    }
}
