package com.magd.tanweer.data.repository

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.google.firebase.FirebaseApp
import com.magd.tanweer.data.local.HomeworkAttemptDraftEntity
import com.magd.tanweer.data.local.TanweerDatabase
import com.magd.tanweer.data.model.HomeworkV2ApiException
import com.magd.tanweer.data.model.SavedQuestionDraftV2
import com.magd.tanweer.data.notifications.PushTokenSyncManager
import com.magd.tanweer.data.remote.NetworkModule
import com.magd.tanweer.data.remote.TanweerApiService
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import retrofit2.Retrofit
import retrofit2.converter.moshi.MoshiConverterFactory

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class HomeworkV2ProductionReadinessTest {

    private lateinit var context: Context
    private lateinit var db: TanweerDatabase

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        if (FirebaseApp.getApps(context).isEmpty()) {
            FirebaseApp.initializeApp(context)
        }
        db = Room.inMemoryDatabaseBuilder(context, TanweerDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        NetworkModule.setAuthToken(null)
        PushTokenSyncManager.clearLocalSyncState(context, clearCachedToken = true)
    }

    @After
    fun tearDown() {
        NetworkModule.setAuthToken(null)
        PushTokenSyncManager.clearLocalSyncState(context, clearCachedToken = true)
        if (FirebaseApp.getApps(context).isEmpty()) {
            FirebaseApp.initializeApp(context)
        }
        db.close()
    }

    private fun buildMockApi(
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

    private fun buildMockMediaHttpClient(
        handler: (url: String) -> Pair<Int, Map<String, String>>
    ): OkHttpClient {
        val interceptor = Interceptor { chain: Interceptor.Chain ->
            val request = chain.request()
            val (code, headers) = handler(request.url.toString())
            val builder = Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(code)
                .message(if (code in 200..299) "OK" else "Error")
                .body(ByteArray(4).toResponseBody("image/png".toMediaType()))
            headers.forEach { (k, v) -> builder.header(k, v) }
            builder.build()
        }
        return OkHttpClient.Builder().addInterceptor(interceptor).build()
    }

    @Test
    fun recordLessonPageViewRequiresMediaFetchReceiptAndNeverSpoofsRoomOnFailure() = runBlocking {
        val seenApiRequests = mutableListOf<Triple<String, String, String>>()
        val seenMediaUrls = mutableListOf<String>()
        val api = buildMockApi { method, path, body ->
            seenApiRequests.add(Triple(method, path, body))
            when {
                path.endsWith("/view") -> 403 to """
                    {"success":false,"error":{"code":"INVALID_VIEW_RECEIPT","message":"إيصال المشاهدة غير صالح أو منتهي"}}
                """.trimIndent()
                else -> 404 to """{"success":false}"""
            }
        }
        var mediaReceiptHeader: String? = null
        val mediaClient = buildMockMediaHttpClient { url ->
            seenMediaUrls.add(url)
            val hdrs = if (mediaReceiptHeader != null) {
                mapOf("X-Tanweer-Page-Receipt" to mediaReceiptHeader!!)
            } else {
                emptyMap()
            }
            200 to hdrs
        }
        val repo = HomeworkV2Repository(db, api, mediaClient)

        // 1. Missing both receipt and attachmentUrl fails closed with MEDIA_FETCH_REQUIRED without calling /view
        val missingMediaResult = repo.recordLessonPageView(
            contentId = "lesson_1",
            pageId = "page_1",
            studentId = "stu_1",
            groupId = "grp_1",
            totalPagesCountHint = 5
        )
        assertTrue(missingMediaResult.isFailure)
        assertEquals("MEDIA_FETCH_REQUIRED", (missingMediaResult.exceptionOrNull() as? HomeworkV2ApiException)?.errorCode)
        assertTrue(seenApiRequests.isEmpty())

        // 2. Media response without X-Tanweer-Page-Receipt header also fails closed without calling /view
        val headerlessMediaResult = repo.recordLessonPageView(
            contentId = "lesson_1",
            pageId = "page_1",
            studentId = "stu_1",
            groupId = "grp_1",
            totalPagesCountHint = 5,
            attachmentUrl = "/api/v1/media/med_1"
        )
        assertTrue(headerlessMediaResult.isFailure)
        assertEquals("MEDIA_FETCH_REQUIRED", (headerlessMediaResult.exceptionOrNull() as? HomeworkV2ApiException)?.errorCode)
        assertEquals(1, seenMediaUrls.size)
        assertTrue(seenMediaUrls[0].contains("/api/v1/media/med_1"))
        assertTrue(seenMediaUrls[0].contains("contentId=lesson_1"))
        assertTrue(seenApiRequests.isEmpty())

        // 3. Real media response with X-Tanweer-Page-Receipt forwards receipt to /view (never calls /open)
        mediaReceiptHeader = "tok.page1"
        val rejectedReceiptResult = repo.recordLessonPageView(
            contentId = "lesson_1",
            pageId = "page_1",
            studentId = "stu_1",
            groupId = "grp_1",
            totalPagesCountHint = 5,
            attachmentUrl = "/api/v1/media/med_1"
        )
        assertTrue(rejectedReceiptResult.isFailure)
        assertEquals(1, seenApiRequests.size)
        assertFalse(seenApiRequests.any { it.second.endsWith("/open") })
        assertTrue(seenApiRequests[0].second.endsWith("/api/v1/contents/lesson_1/pages/page_1/view"))
        assertTrue(seenApiRequests[0].third.contains("tok.page1"))

        val storedProgress = db.homeworkV2Dao().getContentProgressSync("lesson_1", "stu_1")
        assertNull(storedProgress)
    }

    @Test
    fun recordLessonPageViewPersistsOnlyServerConfirmedProgress() = runBlocking {
        val seenMediaUrls = mutableListOf<String>()
        val api = buildMockApi { _, path, body ->
            when {
                path.endsWith("/view") -> {
                    assertTrue(body.contains("tok.page2"))
                    200 to """
                        {
                          "success":true,
                          "progress":{
                            "contentId":"lesson_2",
                            "studentId":"stu_1",
                            "groupId":"grp_1",
                            "progressPercent":50.0,
                            "viewedPagesCount":1,
                            "totalPagesCount":2,
                            "isCompleted":false,
                            "progressStage":"IN_PROGRESS",
                            "completionPolicy":"SERVER_VERIFIED_PAGES",
                            "lastVerifiedPageId":"page_2",
                            "verifiedPageIds":["page_2"],
                            "updatedAt":1700000000000
                          }
                        }
                    """.trimIndent()
                }
                else -> 404 to """{"success":false}"""
            }
        }
        val mediaClient = buildMockMediaHttpClient { url ->
            seenMediaUrls.add(url)
            200 to mapOf("X-Tanweer-Page-Receipt" to "tok.page2")
        }
        val repo = HomeworkV2Repository(db, api, mediaClient)

        val res = repo.recordLessonPageView(
            contentId = "lesson_2",
            pageId = "page_2",
            studentId = "stu_1",
            groupId = "grp_1",
            totalPagesCountHint = 2,
            attachmentUrl = "/api/v1/media/med_2"
        )
        assertTrue(res.isSuccess)
        assertEquals(1, seenMediaUrls.size)
        assertEquals(50.0, res.getOrThrow().progressPercent, 0.01)

        val stored = db.homeworkV2Dao().getContentProgressSync("lesson_2", "stu_1")
        assertEquals(50.0, stored?.progressPercent ?: -1.0, 0.01)
        assertFalse(stored?.isCompleted ?: true)
    }

    @Test
    fun saveAttemptDraftAndFlushSubmissionsPropagateAndClearPermanentAttemptExpiry() = runBlocking {
        val api = buildMockApi { _, path, _ ->
            if (path.endsWith("/draft") || path.endsWith("/submit")) {
                409 to """
                    {"success":false,"error":{"code":"ATTEMPT_EXPIRED","message":"انتهى وقت المحاولة ولا يمكن التعديل أو التسليم."}}
                """.trimIndent()
            } else {
                200 to """{"success":true,"questions":[]}"""
            }
        }
        val repo = HomeworkV2Repository(db, api)

        val draftRes = repo.saveAttemptDraft(
            homeworkId = "hw_1",
            attemptId = "att_1",
            studentId = "stu_1",
            answers = listOf(SavedQuestionDraftV2(questionId = "q1", textValue = "42")),
            syncRemote = true
        )
        assertTrue(draftRes.isFailure)
        val err = draftRes.exceptionOrNull() as? HomeworkV2ApiException
        assertEquals("ATTEMPT_EXPIRED", err?.errorCode)

        // Queue a pending submit draft and ensure flush deletes it cleanly on permanent 409 ATTEMPT_EXPIRED
        db.homeworkV2Dao().saveAttemptDraft(
            HomeworkAttemptDraftEntity(
                attemptId = "att_expired",
                homeworkId = "hw_1",
                studentId = "stu_1",
                answersJson = "[]",
                syncState = "SUBMIT_PENDING",
                idempotencyKey = "idem_1",
                attemptNumber = 1,
                updatedAt = 1000L
            )
        )
        repo.flushPendingSubmissions("stu_1")
        assertNull(db.homeworkV2Dao().getAttemptDraft("att_expired", "hw_1"))
    }

    @Test
    fun publishDraftVersionForwardsPreviewTokenAndSurfacesPreviewRequiredErrorCode() = runBlocking {
        var capturedBody = ""
        val api = buildMockApi { _, path, body ->
            capturedBody = body
            if (path.endsWith("/publish") && !body.contains("preview_tok_abc")) {
                409 to """
                    {"success":false,"error":{"code":"PREVIEW_REQUIRED_BEFORE_PUBLISH","message":"يجب معاينة المسودة قبل النشر"}}
                """.trimIndent()
            } else {
                200 to """
                    {"success":true,"homeworkId":"hw_1","status":"PUBLISHED","versionNumber":2}
                """.trimIndent()
            }
        }
        val repo = HomeworkV2Repository(db, api)

        val gateRes = repo.publishDraftVersion("hw_1", "تعديل", previewToken = null)
        assertTrue(gateRes.isFailure)
        assertEquals("PREVIEW_REQUIRED_BEFORE_PUBLISH", (gateRes.exceptionOrNull() as? HomeworkV2ApiException)?.errorCode)

        val okRes = repo.publishDraftVersion("hw_1", "تعديل", previewToken = "preview_tok_abc")
        assertTrue(okRes.isSuccess)
        assertTrue(capturedBody.contains("preview_tok_abc"))
        assertEquals(2, okRes.getOrThrow().versionNumber)
    }

    @Test
    fun pushTokenSyncManagerInitializesFromGoogleServicesDegradesWhenClearedAndSyncsWhenAuthenticated() = runBlocking {
        assertTrue(PushTokenSyncManager.hasFirebaseInitialized(context))
        assertEquals("tanweer-b2e3d", FirebaseApp.getInstance().options.projectId)

        // Verify graceful degradation if FirebaseApp is unavailable on an unconfigured host
        FirebaseApp.getApps(context).toList().forEach { it.delete() }
        assertFalse(PushTokenSyncManager.hasFirebaseInitialized(context))

        val calledPaths = mutableListOf<Pair<String, String>>()
        val api = buildMockApi { _, path, body ->
            calledPaths.add(path to body)
            200 to """{"success":true,"registered":true,"remotePushProvisioned":true}"""
        }

        // Cache a token locally via onNewTokenReceived before login -> should not call network yet
        PushTokenSyncManager.onNewTokenReceived(context, "fcm_token_xyz_123", api)
        assertTrue(calledPaths.isEmpty())

        // Authenticate and trigger sync -> updates language + registers push token with language
        NetworkModule.setAuthToken("jwt_test_token")
        PushTokenSyncManager.syncLanguageAndPushToken(
            context = context,
            api = api,
            userId = "usr_1",
            language = "en",
            appVersion = "1.2.1",
            forcePushTokenSync = false
        )

        assertTrue(calledPaths.any { (p, b) -> p.endsWith("/api/v1/me/language") && b.contains("\"language\":\"en\"") })
        assertTrue(
            calledPaths.any { (p, b) ->
                p.endsWith("/api/v1/devices/push-token") &&
                    b.contains("\"pushToken\":\"fcm_token_xyz_123\"") &&
                    b.contains("\"language\":\"en\"")
            }
        )
    }
}
