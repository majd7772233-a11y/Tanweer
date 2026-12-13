package com.magd.tanweer.data.repository

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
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
@Config(sdk = [34])
class HomeworkV2ProductionReadinessTest {

    private lateinit var context: Context
    private lateinit var db: TanweerDatabase

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, TanweerDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        NetworkModule.setAuthToken(null)
        PushTokenSyncManager.clearLocalSyncState(context)
    }

    @After
    fun tearDown() {
        NetworkModule.setAuthToken(null)
        PushTokenSyncManager.clearLocalSyncState(context)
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

    @Test
    fun recordLessonPageViewRequiresOpenReceiptAndNeverSpoofsRoomOnFailure() = runBlocking {
        val seenRequests = mutableListOf<Triple<String, String, String>>()
        val api = buildMockApi { method, path, body ->
            seenRequests.add(Triple(method, path, body))
            when {
                path.endsWith("/open") -> 200 to """
                    {"success":true,"verifiedPageId":"page_1","receiptId":"rcpt_1","viewReceipt":"tok.page1","expiresAt":9999999999999}
                """.trimIndent()
                path.endsWith("/view") -> 403 to """
                    {"success":false,"error":{"code":"INVALID_VIEW_RECEIPT","message":"إيصال المشاهدة غير صالح أو منتهي"}}
                """.trimIndent()
                else -> 404 to """{"success":false}"""
            }
        }
        val repo = HomeworkV2Repository(db, api)

        val result = repo.recordLessonPageView(
            contentId = "lesson_1",
            pageId = "page_1",
            studentId = "stu_1",
            groupId = "grp_1",
            totalPagesCountHint = 5
        )

        assertTrue(result.isFailure)
        assertEquals(2, seenRequests.size)
        assertTrue(seenRequests[0].second.endsWith("/api/v1/contents/lesson_1/pages/page_1/open"))
        assertTrue(seenRequests[1].second.endsWith("/api/v1/contents/lesson_1/pages/page_1/view"))
        assertTrue(seenRequests[1].third.contains("tok.page1"))

        val storedProgress = db.homeworkV2Dao().getContentProgressSync("lesson_1", "stu_1")
        assertNull(storedProgress)
    }

    @Test
    fun recordLessonPageViewPersistsOnlyServerConfirmedProgress() = runBlocking {
        val api = buildMockApi { _, path, _ ->
            when {
                path.endsWith("/open") -> 200 to """
                    {"success":true,"verifiedPageId":"page_2","receiptId":"rcpt_2","viewReceipt":"tok.page2","expiresAt":9999999999999}
                """.trimIndent()
                path.endsWith("/view") -> 200 to """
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
                else -> 404 to """{"success":false}"""
            }
        }
        val repo = HomeworkV2Repository(db, api)

        val res = repo.recordLessonPageView("lesson_2", "page_2", "stu_1", "grp_1", 2)
        assertTrue(res.isSuccess)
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
    fun pushTokenSyncManagerDegradesSafelyAndSyncsLanguageAndCachedTokenWhenAuthenticated() = runBlocking {
        assertFalse(PushTokenSyncManager.hasFirebaseInitialized(context))

        val calledPaths = mutableListOf<Pair<String, String>>()
        val api = buildMockApi { method, path, body ->
            calledPaths.add(path to body)
            200 to """{"success":true,"registered":true,"remotePushProvisioned":false}"""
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
