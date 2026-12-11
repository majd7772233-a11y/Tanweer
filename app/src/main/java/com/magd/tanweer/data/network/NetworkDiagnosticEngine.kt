package com.magd.tanweer.data.network

import android.content.Context
import com.magd.tanweer.BuildConfig
import com.magd.tanweer.R
import com.magd.tanweer.data.model.ApiError
import com.magd.tanweer.util.AppLocaleManager
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import retrofit2.Response
import java.io.EOFException
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.InetAddress
import java.net.ProtocolException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.security.cert.CertificateException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.ThreadFactory
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLException
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

interface NetworkProbeExecutor {
    suspend fun resolveDns(host: String): DnsProbeResult
    suspend fun probeHttps(url: String): HttpsProbeResult
}

data class DnsProbeResult(
    val status: DnsProbeStatus,
    val addressCount: Int = 0,
    val latencyMs: Long = 0L,
    val errorClassName: String? = null
)

data class HttpsProbeResult(
    val status: HttpsProbeStatus,
    val httpCode: Int? = null,
    val latencyMs: Long = 0L,
    val errorClassName: String? = null
)

class RealNetworkProbeExecutor(
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.SECONDS)
        .callTimeout(7, TimeUnit.SECONDS)
        .followRedirects(false)
        .build(),
    private val dnsTimeoutMs: Long = 3_500L,
    private val dnsResolver: (String) -> Array<InetAddress> = { InetAddress.getAllByName(it) }
) : NetworkProbeExecutor {

    override suspend fun resolveDns(host: String): DnsProbeResult {
        val start = System.currentTimeMillis()
        return try {
            val addresses = withTimeoutOrNull(dnsTimeoutMs) {
                suspendCancellableCoroutine<Array<InetAddress>> { cont ->
                    val future = DNS_EXECUTOR.submit {
                        try {
                            val resolved = dnsResolver(host)
                            if (cont.isActive) {
                                cont.resume(resolved)
                            }
                        } catch (e: Exception) {
                            if (cont.isActive) {
                                cont.resumeWithException(e)
                            }
                        }
                    }
                    cont.invokeOnCancellation {
                        future.cancel(true)
                    }
                }
            }
            val latency = System.currentTimeMillis() - start
            when {
                addresses == null -> DnsProbeResult(
                    status = DnsProbeStatus.TIMEOUT,
                    addressCount = 0,
                    latencyMs = latency,
                    errorClassName = SocketTimeoutException::class.java.simpleName
                )
                addresses.isNotEmpty() -> DnsProbeResult(DnsProbeStatus.SUCCESS, addresses.size, latency)
                else -> DnsProbeResult(DnsProbeStatus.FAILED_UNKNOWN_HOST, 0, latency, UnknownHostException::class.java.simpleName)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: UnknownHostException) {
            DnsProbeResult(DnsProbeStatus.FAILED_UNKNOWN_HOST, 0, System.currentTimeMillis() - start, e::class.java.simpleName)
        } catch (e: SecurityException) {
            DnsProbeResult(DnsProbeStatus.UNAVAILABLE, 0, System.currentTimeMillis() - start, e::class.java.simpleName)
        } catch (e: InterruptedIOException) {
            DnsProbeResult(DnsProbeStatus.TIMEOUT, 0, System.currentTimeMillis() - start, e::class.java.simpleName)
        } catch (e: Exception) {
            val status = if (e is SocketTimeoutException || e.message?.contains("timeout", ignoreCase = true) == true) {
                DnsProbeStatus.TIMEOUT
            } else {
                DnsProbeStatus.UNAVAILABLE
            }
            DnsProbeResult(status, 0, System.currentTimeMillis() - start, e::class.java.simpleName)
        }
    }

    override suspend fun probeHttps(url: String): HttpsProbeResult {
        val start = System.currentTimeMillis()
        val req = try {
            Request.Builder()
                .url(url)
                .get()
                .header("User-Agent", "Tanweer-Android-Diagnostic/${BuildConfig.VERSION_NAME}")
                .header("Cache-Control", "no-store")
                .build()
        } catch (e: IllegalArgumentException) {
            return HttpsProbeResult(
                status = HttpsProbeStatus.CONNECT_FAILED,
                httpCode = null,
                latencyMs = System.currentTimeMillis() - start,
                errorClassName = e::class.java.simpleName
            )
        }

        return try {
            suspendCancellableCoroutine { cont ->
                val call = client.newCall(req)
                cont.invokeOnCancellation {
                    call.cancel()
                }
                call.enqueue(object : Callback {
                    override fun onResponse(call: Call, response: okhttp3.Response) {
                        response.use { res ->
                            val latency = System.currentTimeMillis() - start
                            val code = res.code
                            val status = when {
                                code in 200..299 -> HttpsProbeStatus.SUCCESS_2XX
                                code == 401 -> HttpsProbeStatus.AUTH_REQUIRED_401
                                else -> HttpsProbeStatus.HTTP_ERROR
                            }
                            if (cont.isActive) {
                                cont.resume(HttpsProbeResult(status = status, httpCode = code, latencyMs = latency))
                            }
                        }
                    }

                    override fun onFailure(call: Call, e: IOException) {
                        if (!cont.isActive) return
                        val latency = System.currentTimeMillis() - start
                        cont.resume(
                            HttpsProbeResult(
                                status = classifyProbeException(e),
                                httpCode = null,
                                latencyMs = latency,
                                errorClassName = e::class.java.simpleName
                            )
                        )
                    }
                })
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val latency = System.currentTimeMillis() - start
            HttpsProbeResult(
                status = classifyProbeException(e),
                httpCode = null,
                latencyMs = latency,
                errorClassName = e::class.java.simpleName
            )
        }
    }

    private fun classifyProbeException(throwable: Throwable): HttpsProbeStatus {
        val chain = NetworkExceptionClassifier.causeChain(throwable)
        return when {
            chain.any { it is SSLHandshakeException || it is SSLPeerUnverifiedException || it is SSLException || it is CertificateException } ->
                HttpsProbeStatus.TLS_ERROR
            chain.any { it is SocketTimeoutException || (it is InterruptedIOException && it.message?.contains("timeout", ignoreCase = true) == true) } ->
                HttpsProbeStatus.TIMEOUT
            chain.any { it is ConnectException || it is SocketException || it is ProtocolException || it is EOFException } ->
                HttpsProbeStatus.CONNECT_FAILED
            else -> HttpsProbeStatus.IO_FAILED
        }
    }

    companion object {
        private val dnsThreadCounter = AtomicInteger(0)
        private val DNS_EXECUTOR = Executors.newCachedThreadPool(ThreadFactory { runnable ->
            Thread(runnable, "tanweer-dns-probe-${dnsThreadCounter.incrementAndGet()}").apply {
                isDaemon = true
            }
        })
    }
}

object NetworkExceptionClassifier {
    private val moshi = Moshi.Builder().add(KotlinJsonAdapterFactory()).build()
    private val apiErrorWrapperAdapter by lazy {
        moshi.adapter(ApiErrorEnvelope::class.java)
    }

    @com.squareup.moshi.JsonClass(generateAdapter = true)
    data class ApiErrorEnvelope(
        val success: Boolean? = null,
        val message: String? = null,
        val error: ApiError? = null
    )

    fun parseApiError(rawErrorBody: String?): ApiError? {
        val trimmed = rawErrorBody?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        runCatching {
            val envelope = apiErrorWrapperAdapter.fromJson(trimmed)
            if (envelope?.error != null && envelope.error.message.isNotBlank()) {
                return envelope.error
            }
            val topMessage = envelope?.message?.trim()?.takeIf { it.isNotEmpty() }
            if (topMessage != null) {
                return ApiError(code = "HTTP_ERROR", message = topMessage)
            }
        }
        return runCatching {
            val json = JSONObject(trimmed)
            val errObj = json.optJSONObject("error")
            when {
                errObj != null -> {
                    val code = errObj.optString("code", "HTTP_ERROR").ifBlank { "HTTP_ERROR" }
                    val msg = errObj.optString("message", "").trim()
                    if (msg.isNotEmpty()) ApiError(code, msg) else null
                }
                json.has("message") -> {
                    val msg = json.optString("message", "").trim()
                    if (msg.isNotEmpty()) ApiError("HTTP_ERROR", msg) else null
                }
                else -> null
            }
        }.getOrNull()
    }

    fun <T> extractServerError(response: Response<T>, parsedBodyError: ApiError? = null): ApiError? {
        if (parsedBodyError != null && parsedBodyError.message.isNotBlank()) return parsedBodyError
        val raw = runCatching { response.errorBody()?.string() }.getOrNull()
        return parseApiError(raw)
    }

    fun classifyHttpFailure(
        statusCode: Int,
        apiError: ApiError?,
        defaultClientMessage: String
    ): ClassifiedError {
        val code = apiError?.code?.trim()?.takeIf { it.isNotEmpty() }
        val serverMsg = apiError?.message?.trim()?.takeIf { it.isNotEmpty() }

        val (category, stage, retryable, userMessage) = when (statusCode) {
            400, 422 -> Quad(
                NetworkFailureCategory.HTTP_400_CLIENT,
                DiagnosticStage.SERVER_APP,
                false,
                serverMsg ?: defaultClientMessage
            )
            401 -> Quad(
                NetworkFailureCategory.HTTP_401_UNAUTHORIZED,
                DiagnosticStage.SERVER_APP,
                false,
                serverMsg ?: AppLocaleManager.str(R.string.net_http_401, "بيانات الدخول غير صحيحة أو انتهت الجلسة")
            )
            403 -> Quad(
                NetworkFailureCategory.HTTP_403_FORBIDDEN,
                DiagnosticStage.SERVER_APP,
                false,
                serverMsg ?: AppLocaleManager.str(R.string.net_http_403, "ليس لديك صلاحية لإتمام هذه العملية")
            )
            404 -> Quad(
                NetworkFailureCategory.HTTP_404_NOT_FOUND,
                DiagnosticStage.HTTP_RESPONSE,
                false,
                serverMsg ?: AppLocaleManager.str(R.string.net_http_404, "الخدمة أو المورد المطلوب غير موجود على الخادم (404)")
            )
            409 -> {
                val retryableConflict = code == "REGISTRATION_IN_PROGRESS"
                Quad(
                    NetworkFailureCategory.HTTP_400_CLIENT,
                    DiagnosticStage.SERVER_APP,
                    retryableConflict,
                    serverMsg ?: defaultClientMessage
                )
            }
            429 -> Quad(
                NetworkFailureCategory.HTTP_429_RATE_LIMITED,
                DiagnosticStage.HTTP_RESPONSE,
                true,
                serverMsg ?: AppLocaleManager.str(R.string.net_http_429, "طلبات كثيرة جداً حالياً، يرجى الانتظار قليلاً ثم المحاولة.")
            )
            in 500..599 -> Quad(
                NetworkFailureCategory.HTTP_5XX_SERVER,
                DiagnosticStage.SERVER_APP,
                true,
                serverMsg ?: AppLocaleManager.str(R.string.net_http_5xx, "الخادم يواجه عطلاً مؤقتاً (%1\$d)، يرجى المحاولة بعد قليل.", statusCode)
            )
            else -> Quad(
                NetworkFailureCategory.HTTP_400_CLIENT,
                DiagnosticStage.HTTP_RESPONSE,
                statusCode == 408,
                serverMsg ?: defaultClientMessage
            )
        }

        return ClassifiedError(
            category = category,
            stage = stage,
            httpCode = statusCode,
            apiErrorCode = code,
            serverMessage = userMessage,
            exceptionClassName = null,
            isRetryable = retryable,
            isNetworkOrTransportIssue = false
        )
    }

    fun classifyThrowable(
        throwable: Throwable,
        snapshot: NetworkEnvironmentSnapshot
    ): ClassifiedError {
        val chain = causeChain(throwable)
        val rootClass = chain.lastOrNull()?.javaClass?.simpleName ?: throwable.javaClass.simpleName

        val hasUnknownHost = chain.any { it is UnknownHostException }
        val hasTimeout = chain.any {
            it is SocketTimeoutException ||
                (it is InterruptedIOException && it.message?.contains("timeout", ignoreCase = true) == true)
        }
        val hasTls = chain.any {
            it is SSLHandshakeException || it is SSLPeerUnverifiedException || it is SSLException || it is CertificateException
        }
        val hasConnectOrReset = chain.any {
            it is ConnectException || it is SocketException || it is EOFException || it is ProtocolException
        }
        val hasIo = chain.any { it is IOException }

        val (category, stage, retryable) = when {
            !snapshot.isNetworkAvailable || !snapshot.hasInternetCapability ->
                Triple(NetworkFailureCategory.NO_NETWORK, DiagnosticStage.LOCAL_NETWORK, true)
            snapshot.isCaptivePortal ->
                Triple(NetworkFailureCategory.CAPTIVE_PORTAL, DiagnosticStage.CAPTIVE_PORTAL, true)
            hasTls ->
                Triple(NetworkFailureCategory.TLS_CERTIFICATE_ERROR, DiagnosticStage.TLS_HANDSHAKE, false)
            hasUnknownHost ->
                Triple(
                    if (snapshot.hasWifi && !snapshot.isValidated) NetworkFailureCategory.WIFI_NO_INTERNET else NetworkFailureCategory.DNS_GENERAL,
                    if (snapshot.hasWifi && !snapshot.isValidated) DiagnosticStage.LOCAL_NETWORK else DiagnosticStage.DNS_RESOLUTION,
                    true
                )
            hasTimeout ->
                Triple(NetworkFailureCategory.TIMEOUT, DiagnosticStage.TCP_OR_PROXY, true)
            hasConnectOrReset ->
                Triple(
                    if (snapshot.hasVpn) NetworkFailureCategory.VPN_INTERFERENCE else NetworkFailureCategory.CONNECTION_REFUSED_OR_RESET,
                    DiagnosticStage.TCP_OR_PROXY,
                    true
                )
            snapshot.hasWifi && !snapshot.isValidated && hasIo ->
                Triple(NetworkFailureCategory.WIFI_NO_INTERNET, DiagnosticStage.LOCAL_NETWORK, true)
            hasIo ->
                Triple(NetworkFailureCategory.CONNECTION_REFUSED_OR_RESET, DiagnosticStage.TCP_OR_PROXY, true)
            else ->
                Triple(NetworkFailureCategory.UNKNOWN, DiagnosticStage.NONE, false)
        }

        return ClassifiedError(
            category = category,
            stage = stage,
            httpCode = null,
            apiErrorCode = null,
            serverMessage = null,
            exceptionClassName = rootClass,
            isRetryable = retryable,
            isNetworkOrTransportIssue = category != NetworkFailureCategory.UNKNOWN
        )
    }

    fun causeChain(throwable: Throwable): List<Throwable> {
        val list = mutableListOf<Throwable>()
        var curr: Throwable? = throwable
        var guard = 0
        while (curr != null && guard < 8 && !list.contains(curr)) {
            list.add(curr)
            curr = curr.cause
            guard++
        }
        return list
    }

    fun localizedMessageForClassifiedError(context: Context, error: ClassifiedError): String {
        if (!error.isNetworkOrTransportIssue && !error.serverMessage.isNullOrBlank()) {
            return error.serverMessage
        }
        return when (error.category) {
            NetworkFailureCategory.NO_NETWORK -> context.getString(R.string.conn_help_summary_no_network)
            NetworkFailureCategory.WIFI_NO_INTERNET -> context.getString(R.string.conn_help_summary_wifi_no_internet)
            NetworkFailureCategory.CAPTIVE_PORTAL -> context.getString(R.string.conn_help_summary_captive_portal)
            NetworkFailureCategory.DNS_TANWEER_ONLY -> context.getString(R.string.conn_help_summary_dns_tanweer)
            NetworkFailureCategory.DNS_CLOUDFLARE_WORKERS -> context.getString(R.string.conn_help_summary_dns_cloudflare)
            NetworkFailureCategory.DNS_GENERAL -> context.getString(R.string.conn_help_summary_dns_general)
            NetworkFailureCategory.ISP_OR_PATH_RESTRICTION -> context.getString(R.string.conn_help_summary_isp_restriction)
            NetworkFailureCategory.VPN_INTERFERENCE -> context.getString(R.string.conn_help_summary_vpn_interference)
            NetworkFailureCategory.TIMEOUT -> context.getString(R.string.conn_help_summary_timeout)
            NetworkFailureCategory.CONNECTION_REFUSED_OR_RESET -> context.getString(R.string.conn_help_summary_connection_reset)
            NetworkFailureCategory.TLS_CERTIFICATE_ERROR -> context.getString(R.string.conn_help_summary_tls_error)
            NetworkFailureCategory.HTTP_400_CLIENT -> error.serverMessage ?: context.getString(R.string.conn_help_summary_http_400)
            NetworkFailureCategory.HTTP_401_UNAUTHORIZED -> error.serverMessage ?: context.getString(R.string.conn_help_summary_http_401)
            NetworkFailureCategory.HTTP_403_FORBIDDEN -> error.serverMessage ?: context.getString(R.string.conn_help_summary_http_403)
            NetworkFailureCategory.HTTP_404_NOT_FOUND -> context.getString(R.string.conn_help_summary_http_404)
            NetworkFailureCategory.HTTP_429_RATE_LIMITED -> error.serverMessage ?: context.getString(R.string.conn_help_summary_http_429)
            NetworkFailureCategory.HTTP_5XX_SERVER -> error.serverMessage ?: context.getString(R.string.conn_help_summary_http_5xx)
            NetworkFailureCategory.UNKNOWN -> error.serverMessage ?: context.getString(R.string.conn_help_summary_unknown)
        }
    }

    private data class Quad<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)
}

class NetworkDiagnosticEngine(
    private val context: Context,
    private val monitor: NetworkHealthMonitor,
    private val probeExecutor: NetworkProbeExecutor = RealNetworkProbeExecutor(),
    private val primaryHost: String = extractHost(BuildConfig.API_BASE_URL, "tanweer.magd.workers.dev"),
    private val secondaryHost: String = extractHost(BuildConfig.SIMULATIONS_BASE_URL, "tanweer-simulations.magd.workers.dev"),
    private val externalHost: String = "api.github.com",
    private val primaryHealthUrl: String = "${BuildConfig.API_BASE_URL.trimEnd('/')}/api/v1/health",
    private val secondaryProbeUrl: String = "${BuildConfig.SIMULATIONS_BASE_URL.trimEnd('/')}/catalog.json",
    private val externalProbeUrl: String = "https://api.github.com/",
    private val overallTimeoutMs: Long = 18_000L
) {

    suspend fun runSequentialDiagnosis(
        operationName: String,
        classifiedError: ClassifiedError? = null,
        includeRetryOperationAction: Boolean = false
    ): NetworkDiagnosticReport = withContext(Dispatchers.IO) {
        val snapshot = monitor.readCurrentSnapshot()
        val vpnComparison = monitor.currentVpnComparisonEvidence()

        // Short-circuit remote probes if device has no active network interface at all.
        if (!snapshot.isNetworkAvailable || !snapshot.hasInternetCapability) {
            return@withContext finalizeReport(
                operationName = operationName,
                snapshot = snapshot,
                classifiedError = classifiedError,
                category = NetworkFailureCategory.NO_NETWORK,
                stage = DiagnosticStage.LOCAL_NETWORK,
                confidence = DiagnosticConfidence.CONFIRMED,
                probes = emptyList(),
                vpnComparison = vpnComparison,
                isHealthy = false,
                includeRetryOperationAction = includeRetryOperationAction
            )
        }

        // Captive portal requires browser sign-in before remote DNS/TLS succeeds truthfully.
        if (snapshot.isCaptivePortal) {
            return@withContext finalizeReport(
                operationName = operationName,
                snapshot = snapshot,
                classifiedError = classifiedError,
                category = NetworkFailureCategory.CAPTIVE_PORTAL,
                stage = DiagnosticStage.CAPTIVE_PORTAL,
                confidence = DiagnosticConfidence.CONFIRMED,
                probes = emptyList(),
                vpnComparison = vpnComparison,
                isHealthy = false,
                includeRetryOperationAction = includeRetryOperationAction
            )
        }

        // Sequential DNS + HTTPS probes across the 3 agreed domains (Primary, Secondary CF, Independent GitHub).
        val targets = listOf(
            Triple(primaryHost, ProbeTargetRole.PRIMARY_API, primaryHealthUrl),
            Triple(secondaryHost, ProbeTargetRole.SECONDARY_INFRA, secondaryProbeUrl),
            Triple(externalHost, ProbeTargetRole.EXTERNAL_INDEPENDENT, externalProbeUrl)
        )

        val collectedProbes = mutableListOf<HostProbeOutcome>()
        val completedAll = withTimeoutOrNull(overallTimeoutMs) {
            targets.forEach { (host, role, url) ->
                val dnsResult = probeExecutor.resolveDns(host)
                val httpsResult = if (dnsResult.status == DnsProbeStatus.SUCCESS) {
                    probeExecutor.probeHttps(url)
                } else {
                    HttpsProbeResult(status = HttpsProbeStatus.SKIPPED)
                }
                collectedProbes += HostProbeOutcome(
                    host = host,
                    role = role,
                    url = url,
                    dnsStatus = dnsResult.status,
                    resolvedAddressCount = dnsResult.addressCount,
                    dnsLatencyMs = dnsResult.latencyMs,
                    httpsStatus = httpsResult.status,
                    httpCode = httpsResult.httpCode,
                    httpsLatencyMs = if (httpsResult.status != HttpsProbeStatus.SKIPPED) httpsResult.latencyMs else null,
                    errorClassName = httpsResult.errorClassName ?: dnsResult.errorClassName
                )
            }
            true
        } ?: false

        if (!completedAll) {
            // Fill any remaining targets with SKIPPED/TIMEOUT outcomes so report remains consistent and diagnostic never hangs.
            targets.drop(collectedProbes.size).forEachIndexed { offset, (host, role, url) ->
                val isTimedOutCurrent = offset == 0
                collectedProbes += HostProbeOutcome(
                    host = host,
                    role = role,
                    url = url,
                    dnsStatus = if (isTimedOutCurrent) DnsProbeStatus.TIMEOUT else DnsProbeStatus.SKIPPED,
                    resolvedAddressCount = 0,
                    dnsLatencyMs = if (isTimedOutCurrent) overallTimeoutMs else null,
                    httpsStatus = if (isTimedOutCurrent) HttpsProbeStatus.TIMEOUT else HttpsProbeStatus.SKIPPED,
                    httpCode = null,
                    httpsLatencyMs = null,
                    errorClassName = if (isTimedOutCurrent) SocketTimeoutException::class.java.simpleName else null
                )
            }
        }

        val probes = collectedProbes.toList()
        val primary = probes[0]
        val secondary = probes[1]
        val external = probes[2]

        val resolved = evaluateProbes(
            snapshot = snapshot,
            classifiedError = classifiedError,
            primary = primary,
            secondary = secondary,
            external = external,
            vpnComparison = vpnComparison
        )

        finalizeReport(
            operationName = operationName,
            snapshot = snapshot,
            classifiedError = classifiedError,
            category = resolved.category,
            stage = resolved.stage,
            confidence = resolved.confidence,
            probes = probes,
            vpnComparison = vpnComparison,
            isHealthy = resolved.isHealthy,
            includeRetryOperationAction = includeRetryOperationAction,
            causeArg = resolved.causeArg
        )
    }

    private data class Evaluation(
        val category: NetworkFailureCategory,
        val stage: DiagnosticStage,
        val confidence: DiagnosticConfidence,
        val isHealthy: Boolean,
        val causeArg: String? = null
    )

    private fun evaluateProbes(
        snapshot: NetworkEnvironmentSnapshot,
        classifiedError: ClassifiedError?,
        primary: HostProbeOutcome,
        secondary: HostProbeOutcome,
        external: HostProbeOutcome,
        vpnComparison: VpnComparisonEvidence
    ): Evaluation {
        val allDnsFailed = !primary.isDnsOk && !secondary.isDnsOk && !external.isDnsOk
        val externalHttpOk = external.isHttpStageReached && (external.httpCode in 200..403)

        // 1. If the original call already reached HTTP 400/401/403 (business rule) and health probe succeeds:
        if (classifiedError != null && !classifiedError.isNetworkOrTransportIssue &&
            (primary.httpsStatus == HttpsProbeStatus.SUCCESS_2XX || primary.httpsStatus == HttpsProbeStatus.AUTH_REQUIRED_401)
        ) {
            return Evaluation(
                category = classifiedError.category,
                stage = classifiedError.stage,
                confidence = DiagnosticConfidence.CONFIRMED,
                isHealthy = false,
                causeArg = classifiedError.httpCode?.toString()
            )
        }

        // 2. DNS Comparison Analysis
        if (!primary.isDnsOk) {
            return when {
                snapshot.hasWifi && !snapshot.isValidated ->
                    Evaluation(NetworkFailureCategory.WIFI_NO_INTERNET, DiagnosticStage.LOCAL_NETWORK, DiagnosticConfidence.HIGH, false)
                allDnsFailed ->
                    Evaluation(NetworkFailureCategory.DNS_GENERAL, DiagnosticStage.DNS_RESOLUTION, DiagnosticConfidence.HIGH, false)
                !secondary.isDnsOk && external.isDnsOk ->
                    Evaluation(NetworkFailureCategory.DNS_CLOUDFLARE_WORKERS, DiagnosticStage.DNS_RESOLUTION, DiagnosticConfidence.HIGH, false)
                secondary.isDnsOk && external.isDnsOk ->
                    Evaluation(NetworkFailureCategory.DNS_TANWEER_ONLY, DiagnosticStage.DNS_RESOLUTION, DiagnosticConfidence.HIGH, false)
                else ->
                    Evaluation(NetworkFailureCategory.DNS_GENERAL, DiagnosticStage.DNS_RESOLUTION, DiagnosticConfidence.MEDIUM, false)
            }
        }

        // 3. Primary API HTTP Reachability Analysis (DNS succeeded)
        when (primary.httpsStatus) {
            HttpsProbeStatus.SUCCESS_2XX,
            HttpsProbeStatus.AUTH_REQUIRED_401 -> {
                // Health endpoint responded! Check if the triggering failure was HTTP-level (429/5xx/404/etc.)
                if (classifiedError != null) {
                    return when (classifiedError.category) {
                        NetworkFailureCategory.HTTP_404_NOT_FOUND,
                        NetworkFailureCategory.HTTP_429_RATE_LIMITED,
                        NetworkFailureCategory.HTTP_5XX_SERVER,
                        NetworkFailureCategory.HTTP_400_CLIENT,
                        NetworkFailureCategory.HTTP_401_UNAUTHORIZED,
                        NetworkFailureCategory.HTTP_403_FORBIDDEN ->
                            Evaluation(classifiedError.category, classifiedError.stage, DiagnosticConfidence.CONFIRMED, false, classifiedError.httpCode?.toString())
                        else ->
                            Evaluation(classifiedError.category, DiagnosticStage.HTTP_RESPONSE, DiagnosticConfidence.MEDIUM, true)
                    }
                }
                return Evaluation(NetworkFailureCategory.UNKNOWN, DiagnosticStage.NONE, DiagnosticConfidence.CONFIRMED, true)
            }

            HttpsProbeStatus.HTTP_ERROR -> {
                val code = primary.httpCode ?: 0
                return when (code) {
                    404 -> Evaluation(NetworkFailureCategory.HTTP_404_NOT_FOUND, DiagnosticStage.HTTP_RESPONSE, DiagnosticConfidence.CONFIRMED, false, "404")
                    429 -> Evaluation(NetworkFailureCategory.HTTP_429_RATE_LIMITED, DiagnosticStage.HTTP_RESPONSE, DiagnosticConfidence.CONFIRMED, false, "429")
                    in 500..599 -> Evaluation(NetworkFailureCategory.HTTP_5XX_SERVER, DiagnosticStage.SERVER_APP, DiagnosticConfidence.CONFIRMED, false, code.toString())
                    403 -> Evaluation(NetworkFailureCategory.HTTP_403_FORBIDDEN, DiagnosticStage.HTTP_RESPONSE, DiagnosticConfidence.CONFIRMED, false, "403")
                    else -> Evaluation(NetworkFailureCategory.HTTP_400_CLIENT, DiagnosticStage.HTTP_RESPONSE, DiagnosticConfidence.HIGH, false, code.toString())
                }
            }

            HttpsProbeStatus.TLS_ERROR -> {
                return Evaluation(NetworkFailureCategory.TLS_CERTIFICATE_ERROR, DiagnosticStage.TLS_HANDSHAKE, DiagnosticConfidence.CONFIRMED, false)
            }

            HttpsProbeStatus.TIMEOUT,
            HttpsProbeStatus.CONNECT_FAILED,
            HttpsProbeStatus.IO_FAILED -> {
                if (snapshot.hasWifi && !snapshot.isValidated && !externalHttpOk) {
                    return Evaluation(NetworkFailureCategory.WIFI_NO_INTERNET, DiagnosticStage.LOCAL_NETWORK, DiagnosticConfidence.HIGH, false)
                }
                if (snapshot.hasVpn && externalHttpOk) {
                    return Evaluation(NetworkFailureCategory.VPN_INTERFERENCE, DiagnosticStage.TCP_OR_PROXY, DiagnosticConfidence.HIGH, false)
                }
                if (externalHttpOk) {
                    val confidence = if (vpnComparison.vpnHelpedPrimaryApi) DiagnosticConfidence.CONFIRMED else DiagnosticConfidence.HIGH
                    return Evaluation(NetworkFailureCategory.ISP_OR_PATH_RESTRICTION, DiagnosticStage.TCP_OR_PROXY, confidence, false)
                }
                return if (primary.httpsStatus == HttpsProbeStatus.TIMEOUT) {
                    Evaluation(NetworkFailureCategory.TIMEOUT, DiagnosticStage.TCP_OR_PROXY, DiagnosticConfidence.HIGH, false)
                } else {
                    Evaluation(NetworkFailureCategory.CONNECTION_REFUSED_OR_RESET, DiagnosticStage.TCP_OR_PROXY, DiagnosticConfidence.HIGH, false)
                }
            }

            HttpsProbeStatus.SKIPPED -> Unit
        }

        val fallback = classifiedError?.category ?: NetworkFailureCategory.UNKNOWN
        val fallbackStage = classifiedError?.stage ?: DiagnosticStage.NONE
        return Evaluation(fallback, fallbackStage, DiagnosticConfidence.LOW, false)
    }

    private fun finalizeReport(
        operationName: String,
        snapshot: NetworkEnvironmentSnapshot,
        classifiedError: ClassifiedError?,
        category: NetworkFailureCategory,
        stage: DiagnosticStage,
        confidence: DiagnosticConfidence,
        probes: List<HostProbeOutcome>,
        vpnComparison: VpnComparisonEvidence?,
        isHealthy: Boolean,
        includeRetryOperationAction: Boolean,
        causeArg: String? = classifiedError?.httpCode?.toString()
    ): NetworkDiagnosticReport {
        val (titleRes, causeRes) = if (isHealthy) {
            R.string.conn_help_summary_healthy to R.string.conn_help_cause_healthy
        } else {
            summaryAndCauseStrings(category, snapshot, vpnComparison)
        }

        val actions = buildPrioritizedActions(
            category = category,
            snapshot = snapshot,
            isHealthy = isHealthy,
            includeRetryOperationAction = includeRetryOperationAction || isHealthy
        )

        val reportText = buildSanitizedReportText(
            operationName = operationName,
            snapshot = snapshot,
            classifiedError = classifiedError,
            category = category,
            stage = stage,
            confidence = confidence,
            probes = probes,
            vpnComparison = vpnComparison,
            isHealthy = isHealthy
        )

        return NetworkDiagnosticReport(
            operationName = operationName,
            environment = snapshot,
            classifiedError = classifiedError,
            category = category,
            stage = stage,
            confidence = confidence,
            hostProbes = probes,
            vpnComparison = vpnComparison,
            actions = actions,
            isHealthy = isHealthy,
            summaryTitleRes = titleRes,
            causeExplanationRes = causeRes,
            causeExplanationArg = causeArg,
            sanitizedReportText = reportText,
            generatedAtMs = System.currentTimeMillis()
        )
    }

    private fun summaryAndCauseStrings(
        category: NetworkFailureCategory,
        snapshot: NetworkEnvironmentSnapshot,
        vpnComparison: VpnComparisonEvidence?
    ): Pair<Int, Int> {
        return when (category) {
            NetworkFailureCategory.NO_NETWORK ->
                R.string.conn_help_summary_no_network to R.string.conn_help_cause_no_network
            NetworkFailureCategory.WIFI_NO_INTERNET ->
                R.string.conn_help_summary_wifi_no_internet to R.string.conn_help_cause_wifi_no_internet
            NetworkFailureCategory.CAPTIVE_PORTAL ->
                R.string.conn_help_summary_captive_portal to R.string.conn_help_cause_captive_portal
            NetworkFailureCategory.DNS_TANWEER_ONLY ->
                R.string.conn_help_summary_dns_tanweer to R.string.conn_help_cause_dns_tanweer
            NetworkFailureCategory.DNS_CLOUDFLARE_WORKERS ->
                R.string.conn_help_summary_dns_cloudflare to R.string.conn_help_cause_dns_cloudflare
            NetworkFailureCategory.DNS_GENERAL ->
                R.string.conn_help_summary_dns_general to if (snapshot.isPrivateDnsActive == true) {
                    R.string.conn_help_cause_dns_general_with_private_dns
                } else {
                    R.string.conn_help_cause_dns_general
                }
            NetworkFailureCategory.ISP_OR_PATH_RESTRICTION ->
                R.string.conn_help_summary_isp_restriction to if (vpnComparison?.vpnHelpedPrimaryApi == true) {
                    R.string.conn_help_cause_isp_restriction_vpn_helped
                } else {
                    R.string.conn_help_cause_isp_restriction
                }
            NetworkFailureCategory.VPN_INTERFERENCE ->
                R.string.conn_help_summary_vpn_interference to R.string.conn_help_cause_vpn_interference
            NetworkFailureCategory.TIMEOUT ->
                R.string.conn_help_summary_timeout to R.string.conn_help_cause_timeout
            NetworkFailureCategory.CONNECTION_REFUSED_OR_RESET ->
                R.string.conn_help_summary_connection_reset to R.string.conn_help_cause_connection_reset
            NetworkFailureCategory.TLS_CERTIFICATE_ERROR ->
                R.string.conn_help_summary_tls_error to R.string.conn_help_cause_tls_error
            NetworkFailureCategory.HTTP_400_CLIENT ->
                R.string.conn_help_summary_http_400 to R.string.conn_help_cause_http_400
            NetworkFailureCategory.HTTP_401_UNAUTHORIZED ->
                R.string.conn_help_summary_http_401 to R.string.conn_help_cause_http_401
            NetworkFailureCategory.HTTP_403_FORBIDDEN ->
                R.string.conn_help_summary_http_403 to R.string.conn_help_cause_http_403
            NetworkFailureCategory.HTTP_404_NOT_FOUND ->
                R.string.conn_help_summary_http_404 to R.string.conn_help_cause_http_404
            NetworkFailureCategory.HTTP_429_RATE_LIMITED ->
                R.string.conn_help_summary_http_429 to R.string.conn_help_cause_http_429
            NetworkFailureCategory.HTTP_5XX_SERVER ->
                R.string.conn_help_summary_http_5xx to R.string.conn_help_cause_http_5xx
            NetworkFailureCategory.UNKNOWN ->
                R.string.conn_help_summary_unknown to R.string.conn_help_cause_unknown
        }
    }

    private fun buildPrioritizedActions(
        category: NetworkFailureCategory,
        snapshot: NetworkEnvironmentSnapshot,
        isHealthy: Boolean,
        includeRetryOperationAction: Boolean
    ): List<DiagnosticAction> {
        val list = mutableListOf<DiagnosticAction>()
        fun add(type: DiagnosticActionType, primary: Boolean = false) {
            if (list.none { it.type == type }) {
                list.add(DiagnosticAction(type, primary))
            }
        }

        if (isHealthy) {
            if (includeRetryOperationAction) add(DiagnosticActionType.RETRY_OPERATION, primary = true)
            add(DiagnosticActionType.RETEST_CONNECTION)
            add(DiagnosticActionType.COPY_DIAGNOSTIC_REPORT)
            return list
        }

        when (category) {
            NetworkFailureCategory.NO_NETWORK -> {
                add(DiagnosticActionType.OPEN_NETWORK_SETTINGS, primary = true)
                add(DiagnosticActionType.OPEN_WIFI_SETTINGS)
                add(DiagnosticActionType.RETEST_CONNECTION)
            }
            NetworkFailureCategory.WIFI_NO_INTERNET -> {
                add(DiagnosticActionType.OPEN_WIFI_SETTINGS, primary = true)
                add(DiagnosticActionType.OPEN_NETWORK_SETTINGS)
                add(DiagnosticActionType.RETEST_CONNECTION)
            }
            NetworkFailureCategory.CAPTIVE_PORTAL -> {
                add(DiagnosticActionType.OPEN_CAPTIVE_PORTAL_SIGN_IN, primary = true)
                add(DiagnosticActionType.OPEN_WIFI_SETTINGS)
                add(DiagnosticActionType.RETEST_CONNECTION)
            }
            NetworkFailureCategory.DNS_GENERAL,
            NetworkFailureCategory.DNS_CLOUDFLARE_WORKERS,
            NetworkFailureCategory.DNS_TANWEER_ONLY -> {
                add(DiagnosticActionType.OPEN_NETWORK_SETTINGS, primary = true)
                if (snapshot.isPrivateDnsActive == true || category != NetworkFailureCategory.DNS_TANWEER_ONLY) {
                    add(DiagnosticActionType.OPEN_PRIVATE_DNS_SETTINGS)
                }
                add(DiagnosticActionType.OPEN_VPN_SETTINGS)
                add(DiagnosticActionType.RETEST_CONNECTION)
            }
            NetworkFailureCategory.ISP_OR_PATH_RESTRICTION -> {
                add(DiagnosticActionType.OPEN_NETWORK_SETTINGS, primary = true)
                add(DiagnosticActionType.OPEN_WIFI_SETTINGS)
                add(DiagnosticActionType.OPEN_VPN_SETTINGS)
                add(DiagnosticActionType.RETEST_CONNECTION)
            }
            NetworkFailureCategory.VPN_INTERFERENCE -> {
                add(DiagnosticActionType.OPEN_VPN_SETTINGS, primary = true)
                add(DiagnosticActionType.RETEST_CONNECTION)
                add(DiagnosticActionType.OPEN_NETWORK_SETTINGS)
            }
            NetworkFailureCategory.TLS_CERTIFICATE_ERROR -> {
                add(DiagnosticActionType.OPEN_WIFI_SETTINGS, primary = true)
                add(DiagnosticActionType.OPEN_NETWORK_SETTINGS)
                if (snapshot.hasVpn) add(DiagnosticActionType.OPEN_VPN_SETTINGS)
                add(DiagnosticActionType.RETEST_CONNECTION)
            }
            NetworkFailureCategory.TIMEOUT,
            NetworkFailureCategory.CONNECTION_REFUSED_OR_RESET -> {
                if (includeRetryOperationAction) add(DiagnosticActionType.RETRY_OPERATION, primary = true)
                add(DiagnosticActionType.RETEST_CONNECTION, primary = !includeRetryOperationAction)
                add(DiagnosticActionType.OPEN_NETWORK_SETTINGS)
                add(DiagnosticActionType.OPEN_VPN_SETTINGS)
            }
            NetworkFailureCategory.HTTP_429_RATE_LIMITED,
            NetworkFailureCategory.HTTP_5XX_SERVER -> {
                if (includeRetryOperationAction) add(DiagnosticActionType.RETRY_OPERATION, primary = true)
                add(DiagnosticActionType.RETEST_CONNECTION, primary = !includeRetryOperationAction)
            }
            NetworkFailureCategory.HTTP_400_CLIENT,
            NetworkFailureCategory.HTTP_401_UNAUTHORIZED,
            NetworkFailureCategory.HTTP_403_FORBIDDEN,
            NetworkFailureCategory.HTTP_404_NOT_FOUND,
            NetworkFailureCategory.UNKNOWN -> {
                add(DiagnosticActionType.RETEST_CONNECTION, primary = true)
            }
        }
        add(DiagnosticActionType.COPY_DIAGNOSTIC_REPORT)
        return list
    }

    internal fun buildSanitizedReportText(
        operationName: String,
        snapshot: NetworkEnvironmentSnapshot,
        classifiedError: ClassifiedError?,
        category: NetworkFailureCategory,
        stage: DiagnosticStage,
        confidence: DiagnosticConfidence,
        probes: List<HostProbeOutcome>,
        vpnComparison: VpnComparisonEvidence?,
        isHealthy: Boolean
    ): String {
        val timestamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss 'UTC'", Locale.US).apply {
            timeZone = java.util.TimeZone.getTimeZone("UTC")
        }.format(Date())

        val sb = StringBuilder()
        sb.appendLine("=== Tanweer Connection Diagnostic Report ===")
        sb.appendLine("Time: $timestamp")
        sb.appendLine("AppVersion: ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
        sb.appendLine("Operation: ${sanitizeForDiagnostics(operationName)}")
        sb.appendLine("Healthy: $isHealthy")
        sb.appendLine("Category: ${category.name} | Stage: ${stage.name} | Confidence: ${confidence.name}")
        classifiedError?.let { err ->
            sb.appendLine(
                "TriggerError: http=${err.httpCode ?: "-"} code=${sanitizeForDiagnostics(err.apiErrorCode ?: "-")} ex=${sanitizeForDiagnostics(err.exceptionClassName ?: "-")}"
            )
        }
        sb.appendLine(
            "Network: available=${snapshot.isNetworkAvailable} internetCap=${snapshot.hasInternetCapability} validated=${snapshot.isValidated} captivePortal=${snapshot.isCaptivePortal} transports=${snapshot.transports.joinToString(",")} vpn=${snapshot.hasVpn}"
        )
        val safePrivateDnsServer = summarizePrivateDnsHost(snapshot.privateDnsServerName) ?: "-"
        val safeProxySummary = summarizeProxySafely(snapshot.proxySummary) ?: "-"
        sb.appendLine(
            "PrivateDNS: active=${snapshot.isPrivateDnsActive?.toString() ?: "UNSUPPORTED_API"} server=${sanitizeForDiagnostics(safePrivateDnsServer)}"
        )
        sb.appendLine(
            "Proxy: active=${snapshot.hasProxy} host=${sanitizeForDiagnostics(safeProxySummary)}"
        )
        if (vpnComparison != null && (vpnComparison.failedWithoutVpn || vpnComparison.succeededWithVpn || vpnComparison.failedWithVpn)) {
            sb.appendLine(
                "VPNComparison: failedWithoutVpn=${vpnComparison.failedWithoutVpn} routeChangedToVpn=${vpnComparison.routeChangedToVpn} succeededWithVpn=${vpnComparison.succeededWithVpn} failedWithVpn=${vpnComparison.failedWithVpn}"
            )
        }
        if (probes.isNotEmpty()) {
            sb.appendLine("--- Sequential Host Probes ---")
            probes.forEach { probe ->
                sb.appendLine(
                    "${probe.host} [${probe.role.name}]: dns=${probe.dnsStatus.name}(${probe.dnsLatencyMs ?: 0}ms,addrs=${probe.resolvedAddressCount}) https=${probe.httpsStatus.name}(code=${probe.httpCode ?: "-"},${probe.httpsLatencyMs ?: 0}ms,ex=${sanitizeForDiagnostics(probe.errorClassName ?: "-")})"
                )
            }
        }
        return sanitizeForDiagnostics(sb.toString().trim())
    }

    companion object {
        const val REDACTED_CUSTOM_PRIVATE_DNS = "[CUSTOM_PRIVATE_DNS]"
        const val REDACTED_CONFIGURED_PROXY = "[CONFIGURED_PROXY]"

        private val PUBLIC_PRIVATE_DNS_HOSTS = setOf(
            "dns.google",
            "dns.google.com",
            "8888.google",
            "one.one.one.one",
            "1dot1dot1dot1.cloudflare-dns.com",
            "security.cloudflare-dns.com",
            "family.cloudflare-dns.com",
            "dns.quad9.net",
            "dns9.quad9.net",
            "dns10.quad9.net",
            "dns11.quad9.net",
            "dns.adguard.com",
            "dns.adguard-dns.com",
            "unfiltered.adguard-dns.com",
            "family.adguard-dns.com",
            "dns.nextdns.io",
            "doh.opendns.com",
            "dns.opendns.com",
            "dns.mullvad.net",
            "adblock.dns.mullvad.net"
        )

        private val PHONE_PATTERN = Regex("""(?<!\d)(?:\+?967[\s-]?)?7\d{8}(?!\d)""")
        private val IPV6_PATTERN = Regex(
            """(?<![0-9A-Fa-f:])(?:\[(?=(?:[0-9A-Fa-f:]*::|[0-9A-Fa-f]{1,4}(?::[0-9A-Fa-f]{1,4}){7}))[0-9A-Fa-f:.]+(?:%[0-9A-Za-z._~-]+)?\]|(?:(?:[0-9A-Fa-f]{1,4}:){7}[0-9A-Fa-f]{1,4}|(?:[0-9A-Fa-f]{1,4}:){1,7}:|(?:[0-9A-Fa-f]{1,4}:){1,6}:[0-9A-Fa-f]{1,4}|(?:[0-9A-Fa-f]{1,4}:){1,5}(?::[0-9A-Fa-f]{1,4}){1,2}|(?:[0-9A-Fa-f]{1,4}:){1,4}(?::[0-9A-Fa-f]{1,4}){1,3}|(?:[0-9A-Fa-f]{1,4}:){1,3}(?::[0-9A-Fa-f]{1,4}){1,4}|(?:[0-9A-Fa-f]{1,4}:){1,2}(?::[0-9A-Fa-f]{1,4}){1,5}|[0-9A-Fa-f]{1,4}:(?::[0-9A-Fa-f]{1,4}){1,6}|:(?::[0-9A-Fa-f]{1,4}){1,7}|::(?:[Ff]{4}:)?(?:\d{1,3}\.){3}\d{1,3}|(?:[0-9A-Fa-f]{1,4}:){1,4}:(?:\d{1,3}\.){3}\d{1,3})(?:%[0-9A-Za-z._~-]+)?)(?![0-9A-Fa-f:])"""
        )
        private val IPV4_PATTERN = Regex("""\b\d{1,3}(?:\.\d{1,3}){3}\b""")
        private val LONG_HEX_OR_TOKEN_PATTERN = Regex("""\b[A-Fa-f0-9]{24,}\b""")
        private val RECOVERY_CODE_PATTERN = Regex("""\b[A-Z0-9]{4}-[A-Z0-9]{4}-[A-Z0-9]{4}(?:-[A-Z0-9]{4})?\b""")
        private val BEARER_PATTERN = Regex("""(?i)Bearer\s+\S+""")

        fun summarizePrivateDnsHost(serverName: String?): String? {
            val normalized = serverName
                ?.trim()
                ?.lowercase(Locale.US)
                ?.substringBefore(':')
                ?.substringBefore('/')
                ?.takeIf { it.isNotEmpty() }
                ?: return null
            return if (normalized in PUBLIC_PRIVATE_DNS_HOSTS) {
                normalized
            } else {
                REDACTED_CUSTOM_PRIVATE_DNS
            }
        }

        fun summarizeProxySafely(proxySummary: String?): String? {
            val trimmed = proxySummary?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            val portSuffix = when {
                trimmed.startsWith("[") -> {
                    val closingIdx = trimmed.indexOf(']')
                    val after = if (closingIdx >= 0) trimmed.substring(closingIdx + 1) else ""
                    val port = after.removePrefix(":").takeIf { it.isNotEmpty() && it.all(Char::isDigit) }
                    port?.let { ":$it" }.orEmpty()
                }
                trimmed.count { it == ':' } == 1 -> {
                    val port = trimmed.substringAfter(':').takeIf { it.isNotEmpty() && it.all(Char::isDigit) }
                    port?.let { ":$it" }.orEmpty()
                }
                else -> ""
            }
            return "$REDACTED_CONFIGURED_PROXY$portSuffix"
        }

        fun sanitizeForDiagnostics(raw: String): String {
            var sanitized = raw
            sanitized = BEARER_PATTERN.replace(sanitized, "Bearer [REDACTED]")
            sanitized = RECOVERY_CODE_PATTERN.replace(sanitized, "[REDACTED_CODE]")
            sanitized = PHONE_PATTERN.replace(sanitized, "[REDACTED_PHONE]")
            sanitized = IPV6_PATTERN.replace(sanitized, "[REDACTED_IP]")
            sanitized = IPV4_PATTERN.replace(sanitized, "[REDACTED_IP]")
            sanitized = LONG_HEX_OR_TOKEN_PATTERN.replace(sanitized, "[REDACTED_TOKEN]")
            return sanitized
        }

        private fun extractHost(url: String, fallback: String): String {
            return runCatching {
                java.net.URI(url).host?.takeIf { it.isNotBlank() } ?: fallback
            }.getOrDefault(fallback)
        }
    }
}
