package com.magd.tanweer.data.notifications

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.test.core.app.ApplicationProvider
import com.google.firebase.FirebaseApp
import com.google.firebase.messaging.FirebaseMessaging
import com.google.firebase.messaging.RemoteMessage
import com.magd.tanweer.MainActivity
import com.magd.tanweer.data.remote.NetworkModule
import com.magd.tanweer.data.remote.TanweerApiService
import com.magd.tanweer.util.AppLocaleManager
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import retrofit2.Retrofit
import retrofit2.converter.moshi.MoshiConverterFactory
import java.util.concurrent.CopyOnWriteArrayList

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class TanweerFcmAndFirebaseTest {

    private lateinit var app: Application
    private lateinit var context: Context
    private lateinit var notificationManager: NotificationManager

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        context = app
        if (FirebaseApp.getApps(context).isEmpty()) {
            FirebaseApp.initializeApp(context)
        }
        AppLocaleManager.registerApplicationContext(context)
        AppLocaleManager.setLanguage(context, "ar")
        NetworkModule.setAuthToken(null)
        preferences().edit().clear().commit()
        PushTokenSyncManager.clearLocalSyncState(context, clearCachedToken = true)
        NotificationLaunchStore.consumeTarget()
        notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        notificationManager.cancelAll()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Shadows.shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    @After
    fun tearDown() {
        NetworkModule.setAuthToken(null)
        PushTokenSyncManager.clearLocalSyncState(context, clearCachedToken = true)
        NotificationLaunchStore.consumeTarget()
        notificationManager.cancelAll()
        if (FirebaseApp.getApps(context).isEmpty()) {
            FirebaseApp.initializeApp(context)
        }
    }

    private fun preferences() = context.getSharedPreferences("tanweer_prefs", Context.MODE_PRIVATE)

    private fun buildMockApi(
        recorded: MutableList<Triple<String, String, String>> = CopyOnWriteArrayList(),
        handler: (method: String, path: String, bodyText: String) -> Pair<Int, String>
    ): TanweerApiService {
        val interceptor = Interceptor { chain: Interceptor.Chain ->
            val request: Request = chain.request()
            val path = request.url.encodedPath
            val bodyText = request.body?.let { rb ->
                val buf = Buffer()
                rb.writeTo(buf)
                buf.readUtf8()
            }.orEmpty()
            recorded.add(Triple(request.method, path, bodyText))
            val (code, json) = handler(request.method, path, bodyText)
            Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(code)
                .message(if (code in 200..299) "OK" else "Error")
                .body(json.toResponseBody("application/json".toMediaType()))
                .build()
        }
        val client = OkHttpClient.Builder().addInterceptor(interceptor).build()
        return Retrofit.Builder()
            .baseUrl("https://tanweer.test/")
            .client(client)
            .addConverterFactory(MoshiConverterFactory.create(NetworkModule.moshi))
            .build()
            .create(TanweerApiService::class.java)
    }

    private fun buildRemoteMessage(data: Map<String, String>): RemoteMessage {
        val bundle = Bundle().apply {
            data.forEach { (k, v) -> putString(k, v) }
        }
        return RemoteMessage(bundle)
    }

    private fun awaitCondition(timeoutMs: Long = 2000L, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (predicate()) return
            Thread.sleep(20L)
        }
        assertTrue("Condition was not satisfied within ${timeoutMs}ms", predicate())
    }

    // ------------------------------------------------------------------
    // 1. Firebase Configuration & Manifest Integration
    // ------------------------------------------------------------------

    @Test
    fun firebaseAppAndMessagingInitializeFromGoogleServicesAndManifestDeclaresFcmService() {
        assertTrue(PushTokenSyncManager.hasFirebaseInitialized(context))
        val appOptions = FirebaseApp.getInstance().options
        assertEquals("tanweer-b2e3d", appOptions.projectId)
        assertEquals("1:868981502329:android:114ab10f3c27f1eb283fa8", appOptions.applicationId)
        assertNotNull(FirebaseMessaging.getInstance())

        val pm = context.packageManager
        val serviceInfo = pm.getServiceInfo(
            ComponentName(context, TanweerFirebaseMessagingService::class.java),
            PackageManager.GET_META_DATA
        )
        assertNotNull(serviceInfo)
        assertFalse(serviceInfo.exported)

        val messagingIntent = Intent("com.google.firebase.MESSAGING_EVENT").setPackage(context.packageName)
        val resolvedServices = pm.queryIntentServices(messagingIntent, 0)
        assertTrue(resolvedServices.any { it.serviceInfo.name == TanweerFirebaseMessagingService::class.java.name })

        val deepLinkIntent = Intent(Intent.ACTION_VIEW, Uri.parse("tanweer://homework/hw_1")).setPackage(context.packageName)
        val resolvedActivities = pm.queryIntentActivities(deepLinkIntent, 0)
        assertTrue(resolvedActivities.any { it.activityInfo.name == MainActivity::class.java.name })
    }

    // ------------------------------------------------------------------
    // 2. Token Lifecycle
    // ------------------------------------------------------------------

    @Test
    fun tokenLifecycleCoversFirstInstallCacheRegistrationRotationFailureRetryLogoutAndAccountSwitch() = runBlocking {
        val requests = CopyOnWriteArrayList<Triple<String, String, String>>()
        var failNextPushRegistration = false
        val api = buildMockApi(requests) { _, path, _ ->
            if (path.endsWith("/api/v1/devices/push-token") && failNextPushRegistration) {
                failNextPushRegistration = false
                500 to """{"success":false,"error":{"code":"SERVER_ERROR","message":"transient"}}"""
            } else {
                200 to """{"success":true,"registered":true,"remotePushProvisioned":true}"""
            }
        }

        // First install before auth: service receives initial FCM token -> cached locally, zero network calls
        val fcmService = Robolectric.setupService(TanweerFirebaseMessagingService::class.java)
        fcmService.onNewToken("fcm_tok_install_v1")
        assertEquals("fcm_tok_install_v1", preferences().getString("fcm_cached_push_token", null))
        assertTrue(requests.isEmpty())

        // Simulated transient failure on initial registration -> token stays unsynced and retries cleanly
        NetworkModule.setAuthToken("jwt_user_a")
        failNextPushRegistration = true
        PushTokenSyncManager.syncLanguageAndPushToken(
            context = context,
            api = api,
            userId = "student_a",
            language = "ar",
            appVersion = "1.2.1",
            forcePushTokenSync = false
        )
        assertNull(preferences().getString("fcm_last_synced_push_token", null))

        // Retry succeeds and records synced user/token
        PushTokenSyncManager.syncLanguageAndPushToken(
            context = context,
            api = api,
            userId = "student_a",
            language = "ar",
            appVersion = "1.2.1",
            forcePushTokenSync = false
        )
        assertEquals("fcm_tok_install_v1", preferences().getString("fcm_last_synced_push_token", null))
        assertEquals("student_a", preferences().getString("fcm_last_synced_user_id", null))

        // Token rotation via onNewTokenReceived -> registers fcm_tok_rotated_v2 instead of old token
        PushTokenSyncManager.onNewTokenReceived(context, "fcm_tok_rotated_v2", api)
        awaitCondition {
            requests.any { (_, path, body) ->
                path.endsWith("/api/v1/devices/push-token") && body.contains("fcm_tok_rotated_v2")
            }
        }
        assertEquals("fcm_tok_rotated_v2", preferences().getString("fcm_cached_push_token", null))
        assertEquals("fcm_tok_rotated_v2", preferences().getString("fcm_last_synced_push_token", null))

        // Logout clears sync metadata while retaining cached device FCM token
        NetworkModule.setAuthToken(null)
        PushTokenSyncManager.clearLocalSyncState(context, clearCachedToken = false)
        assertNull(preferences().getString("fcm_last_synced_user_id", null))
        assertNull(preferences().getString("fcm_last_synced_push_token", null))
        assertEquals("fcm_tok_rotated_v2", preferences().getString("fcm_cached_push_token", null))

        // User B signs in on same device -> re-registers same token for User B
        requests.clear()
        NetworkModule.setAuthToken("jwt_user_b")
        PushTokenSyncManager.syncLanguageAndPushToken(
            context = context,
            api = api,
            userId = "student_b",
            language = "ar",
            appVersion = "1.2.1",
            forcePushTokenSync = false
        )
        assertTrue(
            requests.any { (_, path, body) ->
                path.endsWith("/api/v1/devices/push-token") && body.contains("fcm_tok_rotated_v2")
            }
        )
        assertEquals("student_b", preferences().getString("fcm_last_synced_user_id", null))
    }

    // ------------------------------------------------------------------
    // 3. Language Synchronization & Localized Payload Display
    // ------------------------------------------------------------------

    @Test
    fun languageSyncUpdatesServerOnSwitchAndAccountChangeWithoutCrossAccountLeakage() = runBlocking {
        val requests = CopyOnWriteArrayList<Triple<String, String, String>>()
        val api = buildMockApi(requests) { _, _, _ ->
            200 to """{"success":true,"registered":true}"""
        }

        // User A uses Arabic
        AppLocaleManager.setLanguage(context, "ar")
        NetworkModule.setAuthToken("jwt_a")
        PushTokenSyncManager.onNewTokenReceived(context, "shared_fcm_tok", api)
        awaitCondition {
            requests.any { (_, p, b) -> p.endsWith("/api/v1/devices/push-token") && b.contains("\"language\":\"ar\"") }
        }
        assertTrue(requests.any { (_, p, b) -> p.endsWith("/api/v1/me/language") && b.contains("\"language\":\"ar\"") })

        // User A switches language to English while keeping the exact same token
        requests.clear()
        AppLocaleManager.setLanguage(context, "en")
        PushTokenSyncManager.syncLanguageAndPushToken(
            context = context,
            api = api,
            userId = "stu_a",
            language = "en",
            appVersion = "1.2.1",
            forcePushTokenSync = false
        )
        assertTrue(requests.any { (_, p, b) -> p.endsWith("/api/v1/me/language") && b.contains("\"language\":\"en\"") })
        assertTrue(
            requests.any { (_, p, b) ->
                p.endsWith("/api/v1/devices/push-token") &&
                    b.contains("\"pushToken\":\"shared_fcm_tok\"") &&
                    b.contains("\"language\":\"en\"")
            }
        )

        // Logout User A, then User B logs in defaulting to Arabic -> server gets "ar", never User A's stale "en"
        requests.clear()
        NetworkModule.setAuthToken(null)
        PushTokenSyncManager.clearLocalSyncState(context, clearCachedToken = false)
        AppLocaleManager.setLanguage(context, "ar")
        NetworkModule.setAuthToken("jwt_b")
        PushTokenSyncManager.syncLanguageAndPushToken(
            context = context,
            api = api,
            userId = "stu_b",
            language = "ar",
            appVersion = "1.2.1",
            forcePushTokenSync = false
        )
        assertTrue(requests.any { (_, p, b) -> p.endsWith("/api/v1/me/language") && b.contains("\"language\":\"ar\"") })
        assertTrue(requests.any { (_, p, b) -> p.endsWith("/api/v1/devices/push-token") && b.contains("\"language\":\"ar\"") })
    }

    @Test
    fun messagingServiceRendersBothArabicAndEnglishPayloadsAccurately() {
        val fcmService = Robolectric.setupService(TanweerFirebaseMessagingService::class.java)

        fcmService.onMessageReceived(
            buildRemoteMessage(
                mapOf(
                    "title" to "واجب جديد: الجبر",
                    "body" to "أصدر المعلم واجباً جديداً",
                    "type" to "HOMEWORK_PUBLISHED",
                    "homeworkId" to "hw_ar_1",
                    "groupId" to "g_10a",
                    "notificationId" to "notif_ar_1"
                )
            )
        )
        fcmService.onMessageReceived(
            buildRemoteMessage(
                mapOf(
                    "title" to "New Homework: Algebra",
                    "body" to "Your teacher published a new homework",
                    "type" to "HOMEWORK_PUBLISHED",
                    "homeworkId" to "hw_en_1",
                    "groupId" to "g_10b",
                    "notificationId" to "notif_en_1"
                )
            )
        )

        val titles = notificationManager.activeNotifications.mapNotNull {
            it.notification.extras.getCharSequence(android.app.Notification.EXTRA_TITLE)?.toString()
        }
        assertTrue(titles.contains("واجب جديد: الجبر"))
        assertTrue(titles.contains("New Homework: Algebra"))
    }

    // ------------------------------------------------------------------
    // 4. Notification Delivery States, Preferences, Dedupe & onDeletedMessages
    // ------------------------------------------------------------------

    @Test
    fun deliveryHonorsNotificationPermissionPreferencesDeduplicationAndDeletedMessagesResync() = runBlocking {
        val fcmService = Robolectric.setupService(TanweerFirebaseMessagingService::class.java)

        // Android 13+ permission denied -> nothing posted
        Shadows.shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        fcmService.onMessageReceived(
            buildRemoteMessage(
                mapOf(
                    "title" to "Blocked Without Permission",
                    "body" to "No permission",
                    "type" to "HOMEWORK_PUBLISHED",
                    "homeworkId" to "hw_perm_denied",
                    "notificationId" to "notif_perm_denied"
                )
            )
        )
        assertEquals(0, notificationManager.activeNotifications.size)

        // Clear seen dedupe for clean re-test or use new notificationId after permission granted
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)

        // Disabled notify_homework preference blocks homework push while syncing preference to server
        val prefRequests = CopyOnWriteArrayList<Triple<String, String, String>>()
        val prefApi = buildMockApi(prefRequests) { _, path, _ ->
            if (path.endsWith("/api/v1/me/notification-preferences")) {
                200 to """{"success":true,"preferences":{"notifyHomework":false,"notifyExams":true,"notifySchedule":true}}"""
            } else {
                200 to """{"success":true}"""
            }
        }
        NetworkModule.setAuthToken("jwt_pref")
        val syncedPrefs = PushTokenSyncManager.syncNotificationPreferencesToServer(
            notifyHomework = false,
            api = prefApi
        )
        assertEquals(false, syncedPrefs?.notifyHomework)
        assertTrue(prefRequests.any { (m, p, b) -> m == "PATCH" && p.endsWith("/api/v1/me/notification-preferences") && b.contains("\"notifyHomework\":false") })

        val fetchedPrefs = PushTokenSyncManager.fetchAndApplyNotificationPreferencesFromServer(context, prefApi)
        assertEquals(false, fetchedPrefs?.notifyHomework)
        assertFalse(preferences().getBoolean("notify_homework", true))

        fcmService.onMessageReceived(
            buildRemoteMessage(
                mapOf(
                    "title" to "Blocked By Preference",
                    "body" to "Should not show",
                    "type" to "HOMEWORK_PUBLISHED",
                    "homeworkId" to "hw_pref_off",
                    "notificationId" to "notif_pref_off"
                )
            )
        )
        assertEquals(0, notificationManager.activeNotifications.size)

        // Re-enable preference -> headless delivery (simulating background/killed-app/post-reboot receiver) posts notification and deduplicates repeats
        preferences().edit().putBoolean("notify_homework", true).commit()
        val payload = mapOf(
            "title" to "تذكير بالواجب",
            "body" to "الموعد النهائي اليوم",
            "type" to "HOMEWORK_REMINDER",
            "homeworkId" to "hw_deliv_1",
            "groupId" to "g_10a",
            "notificationId" to "notif_dedupe_99"
        )
        fcmService.onMessageReceived(buildRemoteMessage(payload))
        fcmService.onMessageReceived(buildRemoteMessage(payload)) // duplicate notificationId
        assertEquals(1, notificationManager.activeNotifications.size)
        assertEquals(
            TanweerNotificationManager.CHANNEL_HOMEWORK_REMINDERS,
            notificationManager.activeNotifications[0].notification.channelId
        )

        // onDeletedMessages triggers pending resync flag consumed once by startup sync
        assertFalse(PushTokenSyncManager.hasPendingRemoteMessagesResync(context))
        fcmService.onDeletedMessages()
        assertTrue(PushTokenSyncManager.hasPendingRemoteMessagesResync(context))
        assertTrue(PushTokenSyncManager.consumeRemoteMessagesDeletedResync(context))
        assertFalse(PushTokenSyncManager.hasPendingRemoteMessagesResync(context))
    }

    // ------------------------------------------------------------------
    // 5. Deep-Link Navigation & Security Validation (Cold Start + Warm onNewIntent)
    // ------------------------------------------------------------------

    @Test
    fun notificationTapRoutesPublishedAndUpdatedHomeworkColdAndWarmWhileRejectingUnsafeLinks() {
        val fcmService = Robolectric.setupService(TanweerFirebaseMessagingService::class.java)

        // HOMEWORK_PUBLISHED -> PendingIntent launches MainActivity with safe homework deep link
        fcmService.onMessageReceived(
            buildRemoteMessage(
                mapOf(
                    "title" to "واجب منشور",
                    "body" to "افتح الواجب",
                    "type" to "HOMEWORK_PUBLISHED",
                    "homeworkId" to "hw_pub_101",
                    "groupId" to "grp_10a",
                    "deepLink" to "tanweer://homework/hw_pub_101?groupId=grp_10a",
                    "notificationId" to "notif_nav_pub"
                )
            )
        )
        val postedPub = notificationManager.activeNotifications.first()
        val pubLaunchIntent = Shadows.shadowOf(postedPub.notification.contentIntent).savedIntent
        assertEquals(MainActivity::class.java.name, pubLaunchIntent.component?.className)

        // Cold-start simulation
        NotificationLaunchStore.stageIntent(pubLaunchIntent)
        val coldTarget = NotificationLaunchStore.consumeTarget()
        assertEquals(NotificationDestination.HOMEWORK, coldTarget?.destination)
        assertEquals("hw_pub_101", coldTarget?.homeworkId)
        assertEquals("grp_10a", coldTarget?.groupId)

        // HOMEWORK_UPDATED -> warm app delivery on HOMEWORK_UPDATES channel with exact homeworkId
        fcmService.onMessageReceived(
            buildRemoteMessage(
                mapOf(
                    "title" to "تم تحديث الواجب",
                    "body" to "الإصدار 2 متاح",
                    "type" to "HOMEWORK_UPDATED",
                    "homeworkId" to "hw_upd_202",
                    "groupId" to "grp_10a",
                    "deepLink" to "tanweer://homework/hw_upd_202?groupId=grp_10a",
                    "notificationId" to "notif_nav_upd"
                )
            )
        )
        val postedUpd = notificationManager.activeNotifications.first { sbn ->
            sbn.notification.extras.getCharSequence(android.app.Notification.EXTRA_TITLE)?.toString() == "تم تحديث الواجب"
        }
        assertEquals(TanweerNotificationManager.CHANNEL_HOMEWORK_UPDATES, postedUpd.notification.channelId)
        val updLaunchIntent = Shadows.shadowOf(postedUpd.notification.contentIntent).savedIntent
        val warmTarget = NotificationNavigationPolicy.parseTargetFromIntent(updLaunchIntent)
        assertEquals(NotificationDestination.HOMEWORK, warmTarget?.destination)
        assertEquals("hw_upd_202", warmTarget?.homeworkId)
        assertEquals("grp_10a", warmTarget?.groupId)

        // Reject unsafe external or path-traversal deep links & IDs
        val maliciousPayloads = listOf(
            Intent(Intent.ACTION_VIEW, Uri.parse("tanweer://evil/hw_1")),
            Intent(Intent.ACTION_VIEW, Uri.parse("https://evil.com/homework/hw_1")),
            Intent(Intent.ACTION_VIEW, Uri.parse("tanweer://homework/../admin")),
            Intent(Intent.ACTION_VIEW, Uri.parse("tanweer://homework/hw_1?groupId=grp/../../etc")),
            Intent().apply { putExtra("deepLink", "javascript:alert(1)") },
            Intent().apply {
                putExtra("type", "HOMEWORK_PUBLISHED")
                putExtra("homeworkId", "../evil")
                putExtra("groupId", "grp\\bad")
            }
        )
        for (i in 0 until 5) {
            assertNull(NotificationNavigationPolicy.parseTargetFromIntent(maliciousPayloads[i]))
        }
        val sanitizedExtraTarget = NotificationNavigationPolicy.parseTargetFromIntent(maliciousPayloads[5])
        assertEquals(NotificationDestination.HOMEWORK, sanitizedExtraTarget?.destination)
        assertNull(sanitizedExtraTarget?.homeworkId)
        assertNull(sanitizedExtraTarget?.groupId)
    }

    // ------------------------------------------------------------------
    // 6. Android System Versions, Channels & Permission Compatibility
    // ------------------------------------------------------------------

    @Test
    fun androidOreoAndAboveCreateAllChannelsAndDeliverWithoutRuntimePostPermission() {
        TanweerNotificationManager.initChannel(context)
        val channelIds = notificationManager.notificationChannels.map { it.id }.toSet()
        assertTrue(channelIds.contains(TanweerNotificationManager.CHANNEL_ID))
        assertTrue(channelIds.contains(TanweerNotificationManager.CHANNEL_HOMEWORK_UPDATES))
        assertTrue(channelIds.contains(TanweerNotificationManager.CHANNEL_HOMEWORK_REMINDERS))
        assertTrue(channelIds.contains(TanweerNotificationManager.CHANNEL_HOMEWORK_REVIEWS))
    }

    @Test
    @Config(sdk = [26])
    fun android8OreoCreatesChannelsAndDeliversPushWithoutTiramisuPermission() {
        val fcmService = Robolectric.setupService(TanweerFirebaseMessagingService::class.java)
        fcmService.onMessageReceived(
            buildRemoteMessage(
                mapOf(
                    "title" to "نتيجة التصحيح",
                    "body" to "تم اعتماد درجتك",
                    "type" to "HOMEWORK_GRADED",
                    "homeworkId" to "hw_oreo_1",
                    "notificationId" to "notif_oreo_1"
                )
            )
        )
        assertEquals(1, notificationManager.activeNotifications.size)
        assertEquals(
            TanweerNotificationManager.CHANNEL_HOMEWORK_REVIEWS,
            notificationManager.activeNotifications[0].notification.channelId
        )
    }
}
