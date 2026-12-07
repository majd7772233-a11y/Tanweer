package com.magd.tanweer.data.network

import android.content.Context
import com.magd.tanweer.R

enum class NetworkTransportType {
    WIFI,
    CELLULAR,
    ETHERNET,
    VPN,
    OTHER,
    NONE
}

data class NetworkEnvironmentSnapshot(
    val isNetworkAvailable: Boolean = false,
    val hasInternetCapability: Boolean = false,
    val isValidated: Boolean = false,
    val isCaptivePortal: Boolean = false,
    val transports: Set<NetworkTransportType> = emptySet(),
    val hasVpn: Boolean = false,
    val isPrivateDnsActive: Boolean? = null,
    val privateDnsServerName: String? = null,
    val hasProxy: Boolean = false,
    val proxySummary: String? = null,
    val capturedAtMs: Long = System.currentTimeMillis(),
    val changeGeneration: Long = 0L
) {
    val hasWifi: Boolean get() = NetworkTransportType.WIFI in transports
    val hasCellular: Boolean get() = NetworkTransportType.CELLULAR in transports

    fun transportLabel(context: Context): String {
        val primary = when {
            !isNetworkAvailable -> context.getString(R.string.network_transport_none)
            hasWifi -> context.getString(R.string.network_transport_wifi)
            hasCellular -> context.getString(R.string.network_transport_cellular)
            NetworkTransportType.ETHERNET in transports -> context.getString(R.string.network_transport_ethernet)
            else -> context.getString(R.string.network_transport_other)
        }
        return if (hasVpn && isNetworkAvailable) {
            context.getString(R.string.network_transport_with_vpn, primary)
        } else {
            primary
        }
    }
}

enum class DnsProbeStatus {
    SUCCESS,
    FAILED_UNKNOWN_HOST,
    TIMEOUT,
    UNAVAILABLE,
    SKIPPED
}

enum class HttpsProbeStatus {
    SUCCESS_2XX,
    AUTH_REQUIRED_401,
    HTTP_ERROR,
    TLS_ERROR,
    TIMEOUT,
    CONNECT_FAILED,
    IO_FAILED,
    SKIPPED
}

enum class ProbeTargetRole {
    PRIMARY_API,
    SECONDARY_INFRA,
    EXTERNAL_INDEPENDENT
}

data class HostProbeOutcome(
    val host: String,
    val role: ProbeTargetRole,
    val url: String,
    val dnsStatus: DnsProbeStatus,
    val resolvedAddressCount: Int = 0,
    val dnsLatencyMs: Long? = null,
    val httpsStatus: HttpsProbeStatus,
    val httpCode: Int? = null,
    val httpsLatencyMs: Long? = null,
    val errorClassName: String? = null
) {
    val isDnsOk: Boolean get() = dnsStatus == DnsProbeStatus.SUCCESS
    val isHttpStageReached: Boolean
        get() = httpsStatus == HttpsProbeStatus.SUCCESS_2XX ||
            httpsStatus == HttpsProbeStatus.AUTH_REQUIRED_401 ||
            httpsStatus == HttpsProbeStatus.HTTP_ERROR
}

enum class NetworkFailureCategory {
    NO_NETWORK,
    WIFI_NO_INTERNET,
    CAPTIVE_PORTAL,
    DNS_TANWEER_ONLY,
    DNS_CLOUDFLARE_WORKERS,
    DNS_GENERAL,
    ISP_OR_PATH_RESTRICTION,
    VPN_INTERFERENCE,
    TIMEOUT,
    CONNECTION_REFUSED_OR_RESET,
    TLS_CERTIFICATE_ERROR,
    HTTP_400_CLIENT,
    HTTP_401_UNAUTHORIZED,
    HTTP_403_FORBIDDEN,
    HTTP_404_NOT_FOUND,
    HTTP_429_RATE_LIMITED,
    HTTP_5XX_SERVER,
    UNKNOWN
}

enum class DiagnosticConfidence {
    CONFIRMED,
    HIGH,
    MEDIUM,
    LOW
}

enum class DiagnosticStage {
    LOCAL_NETWORK,
    CAPTIVE_PORTAL,
    DNS_RESOLUTION,
    TCP_OR_PROXY,
    TLS_HANDSHAKE,
    HTTP_RESPONSE,
    SERVER_APP,
    NONE
}

enum class DiagnosticActionType {
    RETRY_OPERATION,
    RETEST_CONNECTION,
    OPEN_CAPTIVE_PORTAL_SIGN_IN,
    OPEN_WIFI_SETTINGS,
    OPEN_NETWORK_SETTINGS,
    OPEN_VPN_SETTINGS,
    OPEN_PRIVATE_DNS_SETTINGS,
    COPY_DIAGNOSTIC_REPORT
}

data class DiagnosticAction(
    val type: DiagnosticActionType,
    val isPrimary: Boolean = false
)

data class VpnComparisonEvidence(
    val failedWithoutVpn: Boolean = false,
    val routeChangedToVpn: Boolean = false,
    val succeededWithVpn: Boolean = false,
    val failedWithVpn: Boolean = false,
    val directFailureTimestampMs: Long = 0L,
    val routeChangedTimestampMs: Long = 0L,
    val apiSuccessWithVpnTimestampMs: Long = 0L
) {
    val vpnHelpedPrimaryApi: Boolean
        get() = failedWithoutVpn &&
            routeChangedToVpn &&
            succeededWithVpn &&
            directFailureTimestampMs > 0L &&
            routeChangedTimestampMs >= directFailureTimestampMs &&
            apiSuccessWithVpnTimestampMs >= routeChangedTimestampMs
}

data class ClassifiedError(
    val category: NetworkFailureCategory,
    val stage: DiagnosticStage,
    val httpCode: Int? = null,
    val apiErrorCode: String? = null,
    val serverMessage: String? = null,
    val exceptionClassName: String? = null,
    val isRetryable: Boolean = false,
    val isNetworkOrTransportIssue: Boolean = true,
    val timestampMs: Long = System.currentTimeMillis()
)

data class NetworkDiagnosticReport(
    val operationName: String,
    val environment: NetworkEnvironmentSnapshot,
    val classifiedError: ClassifiedError? = null,
    val category: NetworkFailureCategory,
    val stage: DiagnosticStage,
    val confidence: DiagnosticConfidence,
    val hostProbes: List<HostProbeOutcome> = emptyList(),
    val vpnComparison: VpnComparisonEvidence? = null,
    val actions: List<DiagnosticAction> = emptyList(),
    val isHealthy: Boolean = false,
    val summaryTitleRes: Int,
    val causeExplanationRes: Int,
    val causeExplanationArg: String? = null,
    val sanitizedReportText: String = "",
    val generatedAtMs: Long = System.currentTimeMillis()
)

enum class OperationSafety {
    SAFE_IDEMPOTENT_READ,
    IDEMPOTENT_REGISTER,
    SAFE_AUTH_LOGIN,
    NON_IDEMPOTENT_MUTATION
}

data class RecoveryReadyNotice(
    val messageRes: Int,
    val vpnHelped: Boolean = false,
    val transportChanged: Boolean = false,
    val generatedAtMs: Long = System.currentTimeMillis()
)

class TanweerNetworkException(
    val classifiedError: ClassifiedError,
    override val message: String,
    cause: Throwable? = null
) : Exception(message, cause)
