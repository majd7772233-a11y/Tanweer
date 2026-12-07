package com.magd.tanweer.data.network

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.magd.tanweer.data.local.TanweerDatabase
import com.magd.tanweer.data.remote.TanweerApiService
import com.magd.tanweer.data.repository.TanweerRepository
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import java.net.InetAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import retrofit2.Retrofit
import retrofit2.converter.moshi.MoshiConverterFactory
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLHandshakeException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NetworkDiagnosticEngineTest {

    private lateinit var context: Context
    private lateinit var db: TanweerDatabase

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, TanweerDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `no network short-circuits remote probes and returns NO_NETWORK`() = runTest {
        val monitor = NetworkHealthMonitor(context) {
            NetworkEnvironmentSnapshot(isNetworkAvailable = false, hasInternetCapability = false)
        }
        val executor = FakeProbeExecutor()
        val engine = NetworkDiagnosticEngine(context, monitor, executor)

        val report = engine.runSequentialDiagnosis("test_op")

        assertEquals(NetworkFailureCategory.NO_NETWORK, report.category)
        assertEquals(DiagnosticStage.LOCAL_NETWORK, report.stage)
        assertEquals(DiagnosticConfidence.CONFIRMED, report.confidence)
        assertTrue(report.hostProbes.isEmpty())
        assertEquals(0, executor.dnsCalls.size)
        assertFalse(report.isHealthy)
    }

    @Test
    fun `captive portal short-circuits remote probes and prioritizes portal sign in`() = runTest {
        val monitor = NetworkHealthMonitor(context) {
            NetworkEnvironmentSnapshot(
                isNetworkAvailable = true,
                hasInternetCapability = true,
                isValidated = false,
                isCaptivePortal = true,
                transports = setOf(NetworkTransportType.WIFI)
            )
        }
        val executor = FakeProbeExecutor()
        val engine = NetworkDiagnosticEngine(context, monitor, executor)

        val report = engine.runSequentialDiagnosis("test_op")

        assertEquals(NetworkFailureCategory.CAPTIVE_PORTAL, report.category)
        assertEquals(DiagnosticStage.CAPTIVE_PORTAL, report.stage)
        assertEquals(DiagnosticConfidence.CONFIRMED, report.confidence)
        assertTrue(report.hostProbes.isEmpty())
        assertEquals(DiagnosticActionType.OPEN_CAPTIVE_PORTAL_SIGN_IN, report.actions.first().type)
    }

    @Test
    fun `wifi without internet returns WIFI_NO_INTERNET when DNS fails`() = runTest {
        val monitor = NetworkHealthMonitor(context) {
            NetworkEnvironmentSnapshot(
                isNetworkAvailable = true,
                hasInternetCapability = true,
                isValidated = false,
                transports = setOf(NetworkTransportType.WIFI)
            )
        }
        val executor = FakeProbeExecutor(
            dnsResponses = mapOf(
                "tanweer.magd.workers.dev" to DnsProbeResult(DnsProbeStatus.FAILED_UNKNOWN_HOST, 0, 10),
                "tanweer-simulations.magd.workers.dev" to DnsProbeResult(DnsProbeStatus.FAILED_UNKNOWN_HOST, 0, 10),
                "api.github.com" to DnsProbeResult(DnsProbeStatus.FAILED_UNKNOWN_HOST, 0, 10)
            )
        )
        val engine = NetworkDiagnosticEngine(context, monitor, executor)

        val report = engine.runSequentialDiagnosis("test_op")

        assertEquals(NetworkFailureCategory.WIFI_NO_INTERNET, report.category)
        assertEquals(DiagnosticStage.LOCAL_NETWORK, report.stage)
    }

    @Test
    fun `all 3 DNS failures classify as DNS_GENERAL`() = runTest {
        val monitor = NetworkHealthMonitor(context) { validatedSnapshot() }
        val executor = FakeProbeExecutor(
            dnsResponses = mapOf(
                "tanweer.magd.workers.dev" to DnsProbeResult(DnsProbeStatus.FAILED_UNKNOWN_HOST, 0, 12),
                "tanweer-simulations.magd.workers.dev" to DnsProbeResult(DnsProbeStatus.FAILED_UNKNOWN_HOST, 0, 14),
                "api.github.com" to DnsProbeResult(DnsProbeStatus.FAILED_UNKNOWN_HOST, 0, 15)
            )
        )
        val engine = NetworkDiagnosticEngine(context, monitor, executor)

        val report = engine.runSequentialDiagnosis("test_op")

        assertEquals(NetworkFailureCategory.DNS_GENERAL, report.category)
        assertEquals(DiagnosticStage.DNS_RESOLUTION, report.stage)
        assertEquals(3, report.hostProbes.size)
    }

    @Test
    fun `primary DNS fails while secondary and external succeed classifies as DNS_TANWEER_ONLY`() = runTest {
        val monitor = NetworkHealthMonitor(context) { validatedSnapshot() }
        val executor = FakeProbeExecutor(
            dnsResponses = mapOf(
                "tanweer.magd.workers.dev" to DnsProbeResult(DnsProbeStatus.FAILED_UNKNOWN_HOST, 0, 20),
                "tanweer-simulations.magd.workers.dev" to DnsProbeResult(DnsProbeStatus.SUCCESS, 2, 18),
                "api.github.com" to DnsProbeResult(DnsProbeStatus.SUCCESS, 1, 22)
            ),
            httpsResponses = mapOf(
                "https://tanweer-simulations.magd.workers.dev/catalog.json" to HttpsProbeResult(HttpsProbeStatus.SUCCESS_2XX, 200, 50),
                "https://api.github.com/" to HttpsProbeResult(HttpsProbeStatus.SUCCESS_2XX, 200, 60)
            )
        )
        val engine = NetworkDiagnosticEngine(context, monitor, executor)

        val report = engine.runSequentialDiagnosis("test_op")

        assertEquals(NetworkFailureCategory.DNS_TANWEER_ONLY, report.category)
        assertEquals(DiagnosticStage.DNS_RESOLUTION, report.stage)
    }

    @Test
    fun `both workers domains fail DNS while GitHub succeeds classifies as DNS_CLOUDFLARE_WORKERS`() = runTest {
        val monitor = NetworkHealthMonitor(context) { validatedSnapshot() }
        val executor = FakeProbeExecutor(
            dnsResponses = mapOf(
                "tanweer.magd.workers.dev" to DnsProbeResult(DnsProbeStatus.FAILED_UNKNOWN_HOST, 0, 20),
                "tanweer-simulations.magd.workers.dev" to DnsProbeResult(DnsProbeStatus.FAILED_UNKNOWN_HOST, 0, 21),
                "api.github.com" to DnsProbeResult(DnsProbeStatus.SUCCESS, 1, 18)
            ),
            httpsResponses = mapOf(
                "https://api.github.com/" to HttpsProbeResult(HttpsProbeStatus.SUCCESS_2XX, 200, 60)
            )
        )
        val engine = NetworkDiagnosticEngine(context, monitor, executor)

        val report = engine.runSequentialDiagnosis("test_op")

        assertEquals(NetworkFailureCategory.DNS_CLOUDFLARE_WORKERS, report.category)
        assertEquals(DiagnosticStage.DNS_RESOLUTION, report.stage)
    }

    @Test
    fun `DNS ok but primary HTTPS blocked while GitHub succeeds without VPN classifies as ISP_OR_PATH_RESTRICTION`() = runTest {
        val monitor = NetworkHealthMonitor(context) { validatedSnapshot(hasVpn = false) }
        val executor = FakeProbeExecutor(
            dnsResponses = allDnsSuccess(),
            httpsResponses = mapOf(
                "https://tanweer.magd.workers.dev/api/v1/health" to HttpsProbeResult(HttpsProbeStatus.CONNECT_FAILED, null, 120, "ConnectException"),
                "https://tanweer-simulations.magd.workers.dev/catalog.json" to HttpsProbeResult(HttpsProbeStatus.TIMEOUT, null, 5000, "SocketTimeoutException"),
                "https://api.github.com/" to HttpsProbeResult(HttpsProbeStatus.SUCCESS_2XX, 200, 80)
            )
        )
        val engine = NetworkDiagnosticEngine(context, monitor, executor)

        val report = engine.runSequentialDiagnosis("test_op")

        assertEquals(NetworkFailureCategory.ISP_OR_PATH_RESTRICTION, report.category)
        assertEquals(DiagnosticStage.TCP_OR_PROXY, report.stage)
        assertEquals(DiagnosticConfidence.HIGH, report.confidence)
    }

    @Test
    fun `VPN comparison failing without VPN then succeeding with VPN promotes CONFIRMED ISP restriction`() = runTest {
        var vpnEnabled = false
        val monitor = NetworkHealthMonitor(context) { validatedSnapshot(hasVpn = vpnEnabled) }

        // Fail once without VPN
        monitor.recordPrimaryApiOutcome(
            succeeded = false,
            wasNetworkError = true,
            snapshot = monitor.readCurrentSnapshot()
        )
        // Enable VPN and succeed
        vpnEnabled = true
        monitor.recordPrimaryApiOutcome(
            succeeded = true,
            wasNetworkError = false,
            snapshot = monitor.readCurrentSnapshot()
        )

        val evidence = monitor.currentVpnComparisonEvidence()
        assertTrue(evidence.vpnHelpedPrimaryApi)

        // Probe sees direct path restriction on secondary/primary, with VPN evidence recorded
        vpnEnabled = false
        val executor = FakeProbeExecutor(
            dnsResponses = allDnsSuccess(),
            httpsResponses = mapOf(
                "https://tanweer.magd.workers.dev/api/v1/health" to HttpsProbeResult(HttpsProbeStatus.CONNECT_FAILED, null, 120, "ConnectException"),
                "https://tanweer-simulations.magd.workers.dev/catalog.json" to HttpsProbeResult(HttpsProbeStatus.CONNECT_FAILED, null, 120, "ConnectException"),
                "https://api.github.com/" to HttpsProbeResult(HttpsProbeStatus.SUCCESS_2XX, 200, 80)
            )
        )
        val engine = NetworkDiagnosticEngine(context, monitor, executor)
        val report = engine.runSequentialDiagnosis("test_op")

        assertEquals(NetworkFailureCategory.ISP_OR_PATH_RESTRICTION, report.category)
        assertEquals(DiagnosticConfidence.CONFIRMED, report.confidence)
        assertTrue(report.vpnComparison?.vpnHelpedPrimaryApi == true)
    }

    @Test
    fun `VPN active while GitHub works and primary fails classifies as VPN_INTERFERENCE`() = runTest {
        val monitor = NetworkHealthMonitor(context) { validatedSnapshot(hasVpn = true) }
        val executor = FakeProbeExecutor(
            dnsResponses = allDnsSuccess(),
            httpsResponses = mapOf(
                "https://tanweer.magd.workers.dev/api/v1/health" to HttpsProbeResult(HttpsProbeStatus.CONNECT_FAILED, null, 100, "ConnectException"),
                "https://tanweer-simulations.magd.workers.dev/catalog.json" to HttpsProbeResult(HttpsProbeStatus.SUCCESS_2XX, 200, 70),
                "https://api.github.com/" to HttpsProbeResult(HttpsProbeStatus.SUCCESS_2XX, 200, 80)
            )
        )
        val engine = NetworkDiagnosticEngine(context, monitor, executor)

        val report = engine.runSequentialDiagnosis("test_op")

        assertEquals(NetworkFailureCategory.VPN_INTERFERENCE, report.category)
        assertEquals(DiagnosticActionType.OPEN_VPN_SETTINGS, report.actions.first().type)
    }

    @Test
    fun `TanweerRepository preserves HTTP 401 vs 429 vs 503 and transport exception classifications`() = runTest {
        val monitor = NetworkHealthMonitor(context) { validatedSnapshot() }

        // 1. HTTP 401 with JSON error
        val repo401 = repositoryWithInterceptor(monitor) { req ->
            jsonErrorResponse(req, 401, """{"success":false,"error":{"code":"INVALID_CREDENTIALS","message":"رقم الهاتف أو كلمة المرور غير صحيحة"}}""")
        }
        val err401 = repo401.login("+967777123456", "WrongPass1!").exceptionOrNull() as? TanweerNetworkException
        assertNotNull(err401)
        assertEquals(NetworkFailureCategory.HTTP_401_UNAUTHORIZED, err401!!.classifiedError.category)
        assertEquals(401, err401.classifiedError.httpCode)
        assertEquals("INVALID_CREDENTIALS", err401.classifiedError.apiErrorCode)
        assertFalse(err401.classifiedError.isNetworkOrTransportIssue)

        // 2. HTTP 429 must NOT report invalid credentials
        val repo429 = repositoryWithInterceptor(monitor) { req ->
            jsonErrorResponse(req, 429, """{"success":false,"error":{"code":"RATE_LIMITED","message":"محاولات كثيرة، انتظر دقيقة"}}""")
        }
        val err429 = repo429.login("+967777123456", "WrongPass1!").exceptionOrNull() as? TanweerNetworkException
        assertNotNull(err429)
        assertEquals(NetworkFailureCategory.HTTP_429_RATE_LIMITED, err429!!.classifiedError.category)
        assertEquals(429, err429.classifiedError.httpCode)
        assertTrue(err429.message.contains("انتظر"))

        // 3. HTTP 503 with empty body must classify as HTTP_5XX_SERVER
        val repo503 = repositoryWithInterceptor(monitor) { req ->
            jsonErrorResponse(req, 503, "")
        }
        val err503 = repo503.login("+967777123456", "WrongPass1!").exceptionOrNull() as? TanweerNetworkException
        assertNotNull(err503)
        assertEquals(NetworkFailureCategory.HTTP_5XX_SERVER, err503!!.classifiedError.category)
        assertEquals(503, err503.classifiedError.httpCode)
        assertTrue(err503.classifiedError.isRetryable)

        // 4. UnknownHostException
        val repoDns = repositoryWithInterceptor(monitor) { _ ->
            throw UnknownHostException("Unable to resolve host tanweer.magd.workers.dev")
        }
        val errDns = repoDns.login("+967777123456", "Pass123!@").exceptionOrNull() as? TanweerNetworkException
        assertNotNull(errDns)
        assertEquals(NetworkFailureCategory.DNS_GENERAL, errDns!!.classifiedError.category)
        assertEquals("UnknownHostException", errDns.classifiedError.exceptionClassName)
        assertTrue(errDns.classifiedError.isNetworkOrTransportIssue)

        // 5. SocketTimeoutException
        val repoTimeout = repositoryWithInterceptor(monitor) { _ ->
            throw SocketTimeoutException("timeout")
        }
        val errTimeout = repoTimeout.login("+967777123456", "Pass123!@").exceptionOrNull() as? TanweerNetworkException
        assertNotNull(errTimeout)
        assertEquals(NetworkFailureCategory.TIMEOUT, errTimeout!!.classifiedError.category)
        assertEquals("SocketTimeoutException", errTimeout.classifiedError.exceptionClassName)

        // 6. SSLHandshakeException
        val repoTls = repositoryWithInterceptor(monitor) { _ ->
            throw SSLHandshakeException("Handshake failed")
        }
        val errTls = repoTls.login("+967777123456", "Pass123!@").exceptionOrNull() as? TanweerNetworkException
        assertNotNull(errTls)
        assertEquals(NetworkFailureCategory.TLS_CERTIFICATE_ERROR, errTls!!.classifiedError.category)
        assertEquals(DiagnosticStage.TLS_HANDSHAKE, errTls.classifiedError.stage)
    }

    @Test
    fun `TanweerRepository register sends Idempotency-Key header cleanly`() = runTest {
        val monitor = NetworkHealthMonitor(context) { validatedSnapshot() }
        var capturedKey: String? = null
        val repo = repositoryWithInterceptor(monitor) { req ->
            capturedKey = req.header("Idempotency-Key")
            jsonErrorResponse(req, 409, """{"success":false,"error":{"code":"PHONE_ALREADY_REGISTERED","message":"مسجل مسبقاً"}}""")
        }

        val result = repo.register(
            fullName = "أحمد محمد علي",
            phone = "+967777123456",
            pass = "StrongPass1!",
            gradeId = 11,
            sectionId = "B",
            idempotencyKey = "reg_test_key_12345678"
        )

        assertTrue(result.isFailure)
        assertEquals("reg_test_key_12345678", capturedKey)
    }

    @Test
    fun `privacy redaction strips sensitive credentials phones IPs and tokens from report text`() = runTest {
        val raw = "Bearer abcdef0123456789abcdef0123456789 phone=+967777123456 ip=192.168.1.45 code=ABCD-EFGH-1234"
        val sanitized = NetworkDiagnosticEngine.sanitizeForDiagnostics(raw)

        assertFalse(sanitized.contains("abcdef0123456789abcdef0123456789"))
        assertFalse(sanitized.contains("777123456"))
        assertFalse(sanitized.contains("192.168.1.45"))
        assertFalse(sanitized.contains("ABCD-EFGH-1234"))
        assertTrue(sanitized.contains("[REDACTED]"))
        assertTrue(sanitized.contains("[REDACTED_PHONE]"))
        assertTrue(sanitized.contains("[REDACTED_IP]"))
        assertTrue(sanitized.contains("[REDACTED_CODE]"))
    }

    @Test
    fun `privacy redaction strips IPv6 variants custom Private DNS and Proxy hosts while keeping UTC timestamps`() {
        val raw = "Time: 2026-12-07 10:15:30 UTC v6a=2001:db8::1 v6b=fe80::1ff:fe23:4567:890a%wlan0 v6c=[2001:0db8:85a3:0000:0000:8a2e:0370:7334]:8443 lo=::1 mapped=::ffff:192.0.2.10"
        val sanitized = NetworkDiagnosticEngine.sanitizeForDiagnostics(raw)

        assertTrue("Timestamp must remain intact", sanitized.contains("2026-12-07 10:15:30 UTC"))
        assertFalse(sanitized.contains("2001:db8::1"))
        assertFalse(sanitized.contains("fe80::1ff"))
        assertFalse(sanitized.contains("85a3:0000"))
        assertFalse(sanitized.contains("192.0.2.10"))

        assertEquals("dns.google", NetworkDiagnosticEngine.summarizePrivateDnsHost("dns.google"))
        assertEquals("one.one.one.one", NetworkDiagnosticEngine.summarizePrivateDnsHost("One.One.One.One"))
        assertEquals(
            NetworkDiagnosticEngine.REDACTED_CUSTOM_PRIVATE_DNS,
            NetworkDiagnosticEngine.summarizePrivateDnsHost("user9f82a.dns.nextdns.io")
        )
        assertEquals(
            NetworkDiagnosticEngine.REDACTED_CUSTOM_PRIVATE_DNS,
            NetworkDiagnosticEngine.summarizePrivateDnsHost("192.168.50.2")
        )

        assertEquals(
            "${NetworkDiagnosticEngine.REDACTED_CONFIGURED_PROXY}:8080",
            NetworkDiagnosticEngine.summarizeProxySafely("192.168.1.44:8080")
        )
        assertEquals(
            "${NetworkDiagnosticEngine.REDACTED_CONFIGURED_PROXY}:3128",
            NetworkDiagnosticEngine.summarizeProxySafely("[fe80::1]:3128")
        )

        val monitor = NetworkHealthMonitor(context) {
            NetworkEnvironmentSnapshot(
                isNetworkAvailable = true,
                hasInternetCapability = true,
                isValidated = true,
                isPrivateDnsActive = true,
                privateDnsServerName = "secret123.dns.nextdns.io",
                hasProxy = true,
                proxySummary = "internal-proxy.school.local:3128"
            )
        }
        val engine = NetworkDiagnosticEngine(context, monitor, FakeProbeExecutor())
        val reportText = engine.buildSanitizedReportText(
            operationName = "test_privacy",
            snapshot = monitor.readCurrentSnapshot(),
            classifiedError = null,
            category = NetworkFailureCategory.UNKNOWN,
            stage = DiagnosticStage.NONE,
            confidence = DiagnosticConfidence.LOW,
            probes = emptyList(),
            vpnComparison = null,
            isHealthy = false
        )

        assertFalse(reportText.contains("secret123.dns.nextdns.io"))
        assertFalse(reportText.contains("internal-proxy.school.local"))
        assertTrue(reportText.contains(NetworkDiagnosticEngine.REDACTED_CUSTOM_PRIVATE_DNS))
        assertTrue(reportText.contains("${NetworkDiagnosticEngine.REDACTED_CONFIGURED_PROXY}:3128"))
    }

    @Test
    fun `RealNetworkProbeExecutor enforces DNS timeout promptly`() = kotlinx.coroutines.runBlocking {
        val executor = RealNetworkProbeExecutor(
            dnsTimeoutMs = 120L,
            dnsResolver = {
                Thread.sleep(2_000L)
                arrayOf(InetAddress.getLoopbackAddress())
            }
        )

        val start = System.currentTimeMillis()
        val res = executor.resolveDns("slow.example.invalid")
        val elapsed = System.currentTimeMillis() - start

        assertEquals(DnsProbeStatus.TIMEOUT, res.status)
        assertTrue("DNS timeout took too long: ${elapsed}ms", elapsed < 1_000L)
    }

    @Test
    fun `RealNetworkProbeExecutor rethrows CancellationException and cancels active OkHttp call`() = kotlinx.coroutines.runBlocking {
        val startedLatch = CountDownLatch(1)
        val cancelledLatch = CountDownLatch(1)
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                startedLatch.countDown()
                val deadline = System.currentTimeMillis() + 3_000L
                while (!chain.call().isCanceled() && System.currentTimeMillis() < deadline) {
                    Thread.sleep(20L)
                }
                if (chain.call().isCanceled()) {
                    cancelledLatch.countDown()
                }
                throw java.io.IOException("cancelled")
            }
            .build()

        val executor = RealNetworkProbeExecutor(client = client, dnsTimeoutMs = 2_000L)

        var caughtCancellation = false
        val job = async(kotlinx.coroutines.Dispatchers.IO) {
            try {
                executor.probeHttps("https://tanweer.magd.workers.dev/api/v1/health")
            } catch (e: CancellationException) {
                caughtCancellation = true
                throw e
            }
        }

        assertTrue("OkHttp call did not start", startedLatch.await(1, TimeUnit.SECONDS))
        job.cancelAndJoin()
        assertTrue("CancellationException was swallowed", caughtCancellation)
        assertTrue("OkHttp call was not cancelled on coroutine cancel", cancelledLatch.await(1, TimeUnit.SECONDS))
    }

    @Test
    fun `NetworkDiagnosticEngine enforces overall timeout ceiling and returns bounded report`() = kotlinx.coroutines.runBlocking {
        val monitor = NetworkHealthMonitor(context) { validatedSnapshot() }
        val hangingExecutor = object : NetworkProbeExecutor {
            override suspend fun resolveDns(host: String): DnsProbeResult {
                delay(5_000L)
                return DnsProbeResult(DnsProbeStatus.SUCCESS, 1, 5_000L)
            }

            override suspend fun probeHttps(url: String): HttpsProbeResult {
                delay(5_000L)
                return HttpsProbeResult(HttpsProbeStatus.SUCCESS_2XX, 200, 5_000L)
            }
        }
        val engine = NetworkDiagnosticEngine(context, monitor, hangingExecutor, overallTimeoutMs = 200L)

        val start = System.currentTimeMillis()
        val report = engine.runSequentialDiagnosis("bounded_test")
        val elapsed = System.currentTimeMillis() - start

        assertTrue("Overall timeout took too long: ${elapsed}ms", elapsed < 1_500L)
        assertEquals(3, report.hostProbes.size)
        assertEquals(DnsProbeStatus.TIMEOUT, report.hostProbes.first().dnsStatus)
        assertFalse(report.isHealthy)
    }

    private fun repositoryWithInterceptor(
        monitor: NetworkHealthMonitor,
        handler: (okhttp3.Request) -> Response
    ): TanweerRepository {
        val client = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain -> handler(chain.request()) })
            .build()
        val moshi = Moshi.Builder().add(KotlinJsonAdapterFactory()).build()
        val api = Retrofit.Builder()
            .baseUrl("https://tanweer.magd.workers.dev/")
            .client(client)
            .addConverterFactory(MoshiConverterFactory.create(moshi))
            .build()
            .create(TanweerApiService::class.java)
        return TanweerRepository(db = db, api = api, networkMonitor = monitor)
    }

    private fun jsonErrorResponse(request: okhttp3.Request, code: Int, jsonBody: String): Response {
        return Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message("HTTP $code")
            .body(jsonBody.toResponseBody("application/json; charset=utf-8".toMediaType()))
            .build()
    }

    private fun validatedSnapshot(hasVpn: Boolean = false) = NetworkEnvironmentSnapshot(
        isNetworkAvailable = true,
        hasInternetCapability = true,
        isValidated = true,
        transports = buildSet {
            add(NetworkTransportType.WIFI)
            if (hasVpn) add(NetworkTransportType.VPN)
        },
        hasVpn = hasVpn
    )

    private fun allDnsSuccess() = mapOf(
        "tanweer.magd.workers.dev" to DnsProbeResult(DnsProbeStatus.SUCCESS, 2, 10),
        "tanweer-simulations.magd.workers.dev" to DnsProbeResult(DnsProbeStatus.SUCCESS, 2, 10),
        "api.github.com" to DnsProbeResult(DnsProbeStatus.SUCCESS, 2, 10)
    )

    private class FakeProbeExecutor(
        private val dnsResponses: Map<String, DnsProbeResult> = emptyMap(),
        private val httpsResponses: Map<String, HttpsProbeResult> = emptyMap()
    ) : NetworkProbeExecutor {
        val dnsCalls = mutableListOf<String>()
        val httpsCalls = mutableListOf<String>()

        override suspend fun resolveDns(host: String): DnsProbeResult {
            dnsCalls.add(host)
            return dnsResponses[host] ?: DnsProbeResult(DnsProbeStatus.SUCCESS, 1, 15)
        }

        override suspend fun probeHttps(url: String): HttpsProbeResult {
            httpsCalls.add(url)
            return httpsResponses[url] ?: HttpsProbeResult(HttpsProbeStatus.SUCCESS_2XX, 200, 45)
        }
    }
}
