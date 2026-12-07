package com.magd.tanweer.data.network

import android.content.Context
import com.magd.tanweer.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.security.MessageDigest
import java.util.UUID

/**
 * Coordinates safe recovery checks, idempotency keys for registration retries,
 * and automatic foreground re-verification when network conditions change.
 */
class NetworkRecoveryCenter(
    private val context: Context,
    val monitor: NetworkHealthMonitor,
    val diagnosticEngine: NetworkDiagnosticEngine,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
) {
    private val diagnosticMutex = Mutex()

    private val _isRunningDiagnostic = MutableStateFlow(false)
    val isRunningDiagnostic: StateFlow<Boolean> = _isRunningDiagnostic.asStateFlow()

    private val _latestDiagnosticReport = MutableStateFlow<NetworkDiagnosticReport?>(null)
    val latestDiagnosticReport: StateFlow<NetworkDiagnosticReport?> = _latestDiagnosticReport.asStateFlow()

    private val _recoveryReadyNotice = MutableStateFlow<RecoveryReadyNotice?>(null)
    val recoveryReadyNotice: StateFlow<RecoveryReadyNotice?> = _recoveryReadyNotice.asStateFlow()

    @Volatile
    private var watchForegroundRecovery = false
    private var monitorJob: Job? = null
    private var recheckDebounceJob: Job? = null

    private var activeRegisterPayloadHash: String? = null
    private var activeRegisterIdempotencyKey: String? = null
    private val idempotencyLock = Any()

    fun getOrCreateRegisterIdempotencyKey(
        fullName: String,
        phoneE164: String,
        password: String,
        gradeId: Int,
        sectionId: String
    ): String {
        val normalizedPayload = listOf(
            fullName.trim().replace(Regex("""\s+"""), " "),
            phoneE164.trim(),
            password,
            gradeId.toString(),
            sectionId.trim().uppercase()
        ).joinToString("|")
        val payloadHash = sha256(normalizedPayload)

        synchronized(idempotencyLock) {
            if (activeRegisterPayloadHash == payloadHash && activeRegisterIdempotencyKey != null) {
                return activeRegisterIdempotencyKey!!
            }
            val newKey = "reg_${UUID.randomUUID().toString().replace("-", "")}"
            activeRegisterPayloadHash = payloadHash
            activeRegisterIdempotencyKey = newKey
            return newKey
        }
    }

    fun clearRegisterIdempotencyKey() {
        synchronized(idempotencyLock) {
            activeRegisterPayloadHash = null
            activeRegisterIdempotencyKey = null
        }
    }

    fun startWatchingRecoveryChanges(enabled: Boolean) {
        watchForegroundRecovery = enabled
        if (!enabled) {
            recheckDebounceJob?.cancel()
            return
        }
        ensureChangeCollector()
    }

    fun clearRecoveryNotice() {
        _recoveryReadyNotice.value = null
    }

    fun clearDiagnostics() {
        _latestDiagnosticReport.value = null
        _recoveryReadyNotice.value = null
    }

    suspend fun runDiagnostic(
        operationName: String,
        classifiedError: ClassifiedError? = _latestDiagnosticReport.value?.classifiedError,
        includeRetryOperationAction: Boolean = false
    ): NetworkDiagnosticReport {
        return diagnosticMutex.withLock {
            _isRunningDiagnostic.value = true
            try {
                val report = diagnosticEngine.runSequentialDiagnosis(
                    operationName = operationName,
                    classifiedError = classifiedError,
                    includeRetryOperationAction = includeRetryOperationAction
                )
                _latestDiagnosticReport.value = report
                if (report.isHealthy) {
                    _recoveryReadyNotice.value = RecoveryReadyNotice(
                        messageRes = if (report.vpnComparison?.vpnHelpedPrimaryApi == true) {
                            R.string.conn_help_recovered_with_vpn
                        } else {
                            R.string.conn_help_recovered_ready
                        },
                        vpnHelped = report.vpnComparison?.vpnHelpedPrimaryApi == true,
                        transportChanged = true
                    )
                }
                report
            } finally {
                _isRunningDiagnostic.value = false
            }
        }
    }

    fun isSafeToAutoRetry(safety: OperationSafety, classifiedError: ClassifiedError): Boolean {
        return when (safety) {
            OperationSafety.SAFE_IDEMPOTENT_READ -> classifiedError.isRetryable
            OperationSafety.IDEMPOTENT_REGISTER -> {
                val hasKey = synchronized(idempotencyLock) { activeRegisterIdempotencyKey != null }
                hasKey && classifiedError.isRetryable
            }
            OperationSafety.SAFE_AUTH_LOGIN -> classifiedError.isNetworkOrTransportIssue && classifiedError.isRetryable
            OperationSafety.NON_IDEMPOTENT_MUTATION -> false
        }
    }

    private fun ensureChangeCollector() {
        if (monitorJob?.isActive == true) return
        monitorJob = scope.launch {
            monitor.networkChanges.collect { event ->
                if (!watchForegroundRecovery) return@collect
                val currentReport = _latestDiagnosticReport.value
                val shouldRecheck = currentReport != null || event.vpnToggled || event.connectivityReturned || event.transportChanged
                if (!shouldRecheck) return@collect
                if (!event.current.isNetworkAvailable) {
                    _recoveryReadyNotice.value = null
                    return@collect
                }
                recheckDebounceJob?.cancel()
                recheckDebounceJob = scope.launch {
                    delay(450L)
                    val previousError = _latestDiagnosticReport.value?.classifiedError
                    val report = runDiagnostic(
                        operationName = _latestDiagnosticReport.value?.operationName ?: "connectivity_recheck",
                        classifiedError = previousError,
                        includeRetryOperationAction = true
                    )
                    if (report.isHealthy) {
                        val wasVpnHelp = event.vpnToggled && event.current.hasVpn
                        _recoveryReadyNotice.value = RecoveryReadyNotice(
                            messageRes = if (wasVpnHelp || report.vpnComparison?.vpnHelpedPrimaryApi == true) {
                                R.string.conn_help_recovered_with_vpn
                            } else {
                                R.string.conn_help_recovered_ready
                            },
                            vpnHelped = wasVpnHelp || report.vpnComparison?.vpnHelpedPrimaryApi == true,
                            transportChanged = event.transportChanged
                        )
                    }
                }
            }
        }
    }

    private fun sha256(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    companion object {
        @Volatile
        private var instance: NetworkRecoveryCenter? = null

        fun getInstance(context: Context): NetworkRecoveryCenter {
            return instance ?: synchronized(this) {
                instance ?: run {
                    val appContext = context.applicationContext
                    val monitor = NetworkHealthMonitor.getInstance(appContext)
                    val engine = NetworkDiagnosticEngine(appContext, monitor)
                    NetworkRecoveryCenter(appContext, monitor, engine).also { instance = it }
                }
            }
        }
    }
}
