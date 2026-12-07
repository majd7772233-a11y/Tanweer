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
import java.security.SecureRandom
import java.util.UUID

/**
 * Coordinates safe recovery checks, persistent crash-safe idempotency keys for registration retries
 * (without storing plaintext passwords or PII), and foreground re-verification on network changes.
 */
class NetworkRecoveryCenter(
    private val context: Context,
    val monitor: NetworkHealthMonitor,
    val diagnosticEngine: NetworkDiagnosticEngine,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
    private val clockMs: () -> Long = { System.currentTimeMillis() }
) {
    private val diagnosticMutex = Mutex()
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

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
    private var activeRegisterExpiresAtMs: Long = 0L
    private val idempotencyLock = Any()

    init {
        hydratePendingRegisterFromPrefs()
    }

    private fun getOrCreateInstallSalt(): String {
        val existing = prefs.getString(KEY_INSTALL_SALT, null)?.takeIf { it.length >= 16 }
        if (existing != null) return existing
        val bytes = ByteArray(16)
        SecureRandom().nextBytes(bytes)
        val generated = bytes.joinToString("") { "%02x".format(it) }
        prefs.edit().putString(KEY_INSTALL_SALT, generated).commit()
        return generated
    }

    private fun hydratePendingRegisterFromPrefs() {
        synchronized(idempotencyLock) {
            val now = clockMs()
            val savedHash = prefs.getString(KEY_PENDING_PAYLOAD_HASH, null)?.takeIf { it.isNotBlank() }
            val savedKey = prefs.getString(KEY_PENDING_IDEMPOTENCY_KEY, null)?.takeIf { it.isNotBlank() }
            val savedExpiresAt = prefs.getLong(KEY_PENDING_EXPIRES_AT_MS, 0L)
            if (savedHash != null && savedKey != null && savedExpiresAt > now) {
                activeRegisterPayloadHash = savedHash
                activeRegisterIdempotencyKey = savedKey
                activeRegisterExpiresAtMs = savedExpiresAt
            } else if (savedHash != null || savedKey != null || savedExpiresAt > 0L) {
                clearPersistedPendingKeysLocked()
            }
        }
    }

    private fun clearPersistedPendingKeysLocked() {
        activeRegisterPayloadHash = null
        activeRegisterIdempotencyKey = null
        activeRegisterExpiresAtMs = 0L
        prefs.edit()
            .remove(KEY_PENDING_PAYLOAD_HASH)
            .remove(KEY_PENDING_IDEMPOTENCY_KEY)
            .remove(KEY_PENDING_CREATED_AT_MS)
            .remove(KEY_PENDING_EXPIRES_AT_MS)
            .commit()
    }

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

        synchronized(idempotencyLock) {
            val now = clockMs()
            val salt = getOrCreateInstallSalt()
            val payloadHash = sha256("$salt|$normalizedPayload")

            if (activeRegisterPayloadHash == null || activeRegisterIdempotencyKey == null || activeRegisterExpiresAtMs <= now) {
                hydratePendingRegisterFromPrefs()
            }

            if (activeRegisterPayloadHash == payloadHash &&
                activeRegisterIdempotencyKey != null &&
                activeRegisterExpiresAtMs > now
            ) {
                return activeRegisterIdempotencyKey!!
            }

            val newKey = "reg_${UUID.randomUUID().toString().replace("-", "")}"
            val expiresAt = now + PENDING_REGISTER_TTL_MS
            activeRegisterPayloadHash = payloadHash
            activeRegisterIdempotencyKey = newKey
            activeRegisterExpiresAtMs = expiresAt
            prefs.edit()
                .putString(KEY_PENDING_PAYLOAD_HASH, payloadHash)
                .putString(KEY_PENDING_IDEMPOTENCY_KEY, newKey)
                .putLong(KEY_PENDING_CREATED_AT_MS, now)
                .putLong(KEY_PENDING_EXPIRES_AT_MS, expiresAt)
                .commit()
            return newKey
        }
    }

    fun hasActivePendingRegistration(): Boolean {
        synchronized(idempotencyLock) {
            val now = clockMs()
            if (activeRegisterIdempotencyKey == null || activeRegisterExpiresAtMs <= now) {
                hydratePendingRegisterFromPrefs()
            }
            return activeRegisterIdempotencyKey != null && activeRegisterExpiresAtMs > now
        }
    }

    fun clearRegisterIdempotencyKey() {
        synchronized(idempotencyLock) {
            clearPersistedPendingKeysLocked()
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
                    val causalVpnHelped = report.vpnComparison?.vpnHelpedPrimaryApi == true
                    _recoveryReadyNotice.value = RecoveryReadyNotice(
                        messageRes = if (causalVpnHelped) {
                            R.string.conn_help_recovered_with_vpn
                        } else {
                            R.string.conn_help_recovered_ready
                        },
                        vpnHelped = causalVpnHelped,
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
            OperationSafety.IDEMPOTENT_REGISTER -> hasActivePendingRegistration() && classifiedError.isRetryable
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
                        val causalVpnHelped = report.vpnComparison?.vpnHelpedPrimaryApi == true
                        _recoveryReadyNotice.value = RecoveryReadyNotice(
                            messageRes = if (causalVpnHelped) {
                                R.string.conn_help_recovered_with_vpn
                            } else {
                                R.string.conn_help_recovered_ready
                            },
                            vpnHelped = causalVpnHelped,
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
        private const val PREFS_NAME = "tanweer_network_recovery_prefs"
        private const val KEY_INSTALL_SALT = "install_payload_salt"
        private const val KEY_PENDING_PAYLOAD_HASH = "pending_reg_payload_hash"
        private const val KEY_PENDING_IDEMPOTENCY_KEY = "pending_reg_idempotency_key"
        private const val KEY_PENDING_CREATED_AT_MS = "pending_reg_created_at_ms"
        private const val KEY_PENDING_EXPIRES_AT_MS = "pending_reg_expires_at_ms"
        const val PENDING_REGISTER_TTL_MS: Long = 24 * 60 * 60 * 1000L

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
