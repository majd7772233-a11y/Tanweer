package com.magd.tanweer.data.notifications

import android.content.Intent
import android.net.Uri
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
class NotificationNavigationPolicyTest {

    @Test
    fun parsesOnlyKnownNotificationDestinations() {
        assertEquals(NotificationDestination.HOMEWORK, NotificationDestination.parse("HOMEWORK"))
        assertEquals(NotificationDestination.EXAMS, NotificationDestination.parse(" exams "))
        assertEquals(NotificationDestination.SCHEDULE, NotificationDestination.parse("Schedule"))
        assertEquals(NotificationDestination.VERSION_CHECK, NotificationDestination.parse("VERSION_CHECK"))
        assertEquals(NotificationDestination.CHAT, NotificationDestination.parse("CHAT"))
        assertEquals(NotificationDestination.ISSUES, NotificationDestination.parse("ISSUES"))
        assertNull(NotificationDestination.parse(null))
        assertNull(NotificationDestination.parse(""))
        assertNull(NotificationDestination.parse("ADMIN_DASHBOARD"))
        assertNull(NotificationDestination.parse("../private"))
    }

    @Test
    fun coldStartNotificationTargetIsConsumedOnlyOnce() {
        NotificationLaunchStore.stage("HOMEWORK")

        assertEquals(NotificationDestination.HOMEWORK, NotificationLaunchStore.consume())
        assertNull(NotificationLaunchStore.consume())
    }

    @Test
    fun parsesDeepLinkUriAndExtractsHomeworkAndGroupIds() {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse("tanweer://homework/hw_42?groupId=grp_7"))

        val target = NotificationNavigationPolicy.parseTargetFromIntent(intent)
        assertNotNull(target)
        assertEquals(NotificationDestination.HOMEWORK, target?.destination)
        assertEquals("hw_42", target?.homeworkId)
        assertEquals("grp_7", target?.groupId)

        NotificationLaunchStore.stageIntent(intent)
        val consumed = NotificationLaunchStore.consumeTarget()
        assertEquals("hw_42", consumed?.homeworkId)
        assertEquals("grp_7", consumed?.groupId)
        assertNull(NotificationLaunchStore.consumeTarget())
    }

    @Test
    fun rejectsUnsafePathTraversalIdsInDeepLinksAndExtras() {
        val badUriIntent = Intent(Intent.ACTION_VIEW, Uri.parse("tanweer://homework/..%2Fadmin"))
        assertNull(NotificationNavigationPolicy.parseTargetFromIntent(badUriIntent))

        val extraBadHwIntent = Intent().apply {
            putExtra(TanweerNotificationManager.EXTRA_NAVIGATE_TO, "HOMEWORK")
            putExtra(TanweerNotificationManager.EXTRA_HOMEWORK_ID, "../secret")
            putExtra(TanweerNotificationManager.EXTRA_GROUP_ID, "grp_valid_1")
        }
        val parsed = NotificationNavigationPolicy.parseTargetFromIntent(extraBadHwIntent)
        assertNotNull(parsed)
        assertEquals(NotificationDestination.HOMEWORK, parsed?.destination)
        assertNull(parsed?.homeworkId)
        assertEquals("grp_valid_1", parsed?.groupId)
    }

    @Test
    fun parsesDeepLinkStringAndPushTypeFromFcmExtras() {
        val fcmIntent = Intent().apply {
            putExtra("deepLink", "tanweer://homework/hw_99")
            putExtra("groupId", "grp_9")
            putExtra("type", "HOMEWORK_PUBLISHED")
        }
        val target = NotificationNavigationPolicy.parseTargetFromIntent(fcmIntent)
        assertEquals(NotificationDestination.HOMEWORK, target?.destination)
        assertEquals("hw_99", target?.homeworkId)
        assertEquals("grp_9", target?.groupId)
    }

    @Test
    fun notificationLaunchReusesTheExistingTaskInsteadOfClearingIt() {
        val flags = NotificationNavigationPolicy.activityLaunchFlags()

        assertTrue(flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
        assertTrue(flags and Intent.FLAG_ACTIVITY_CLEAR_TOP != 0)
        assertTrue(flags and Intent.FLAG_ACTIVITY_SINGLE_TOP != 0)
        assertFalse(flags and Intent.FLAG_ACTIVITY_CLEAR_TASK != 0)
    }

    @Test
    fun protectedDestinationRequiresBothFreshServerSnapshotsAndTheSameSession() {
        assertTrue(NotificationNavigationPolicy.mayOpenAfterValidation(true, true, true))
        assertFalse(NotificationNavigationPolicy.mayOpenAfterValidation(false, true, true))
        assertFalse(NotificationNavigationPolicy.mayOpenAfterValidation(true, false, true))
        assertFalse(NotificationNavigationPolicy.mayOpenAfterValidation(true, true, false))
    }
}
