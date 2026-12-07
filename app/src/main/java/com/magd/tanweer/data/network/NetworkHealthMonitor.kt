package com.magd.tanweer.data.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicLong

data class NetworkChangeEvent(
    val previous: NetworkEnvironmentSnapshot,
    val current: NetworkEnvironmentSnapshot,
    val connectivityReturned: Boolean,
    val vpnToggled: Boolean,
    val transportChanged: Boolean
)

/**
 * Lightweight, foreground-scoped monitor built directly on Android's ConnectivityManager.
 * No background services, no WorkManager polling, and strict minSdk 23 API guards.
 */
class NetworkHealthMonitor(
    context: Context,
    private val snapshotOverride: (() -> NetworkEnvironmentSnapshot)? = null
) {
    private val appContext = context.applicationContext
    private val connectivityManager =
        appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager

    private val registrationLock = Any()
    @Volatile
    private var isMonitoring = false
    private val generationCounter = AtomicLong(0L)

    @Volatile
    private var lastApiFailureWithoutVpnAt: Long = 0L
    @Volatile
    private var lastApiFailureWithVpnAt: Long = 0L
    @Volatile
    private var lastApiSuccessWithVpnAt: Long = 0L

    private val _environmentFlow = MutableStateFlow(readCurrentSnapshotInternal())
    val environmentFlow: StateFlow<NetworkEnvironmentSnapshot> = _environmentFlow.asStateFlow()

    private val _networkChanges = MutableSharedFlow<NetworkChangeEvent>(extraBufferCapacity = 8)
    val networkChanges: SharedFlow<NetworkChangeEvent> = _networkChanges.asSharedFlow()

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            refreshSnapshot()
        }

        override fun onLost(network: Network) {
            refreshSnapshot()
        }

        override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
            refreshSnapshot()
        }

        override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
            refreshSnapshot()
        }
    }

    fun startForegroundMonitoring() {
        if (snapshotOverride != null) {
            refreshSnapshot()
            return
        }
        val cm = connectivityManager ?: return
        synchronized(registrationLock) {
            if (isMonitoring) return
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                    cm.registerDefaultNetworkCallback(networkCallback)
                } else {
                    val request = NetworkRequest.Builder()
                        .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                        .build()
                    cm.registerNetworkCallback(request, networkCallback)
                }
                isMonitoring = true
            } catch (_: SecurityException) {
                isMonitoring = false
            } catch (_: RuntimeException) {
                isMonitoring = false
            }
        }
        refreshSnapshot()
    }

    fun stopForegroundMonitoring() {
        val cm = connectivityManager ?: return
        synchronized(registrationLock) {
            if (!isMonitoring) return
            try {
                cm.unregisterNetworkCallback(networkCallback)
            } catch (_: IllegalArgumentException) {
                // Callback already unregistered by platform.
            } catch (_: RuntimeException) {
                // Defensive cleanup on shutdown.
            } finally {
                isMonitoring = false
            }
        }
    }

    fun refreshSnapshot(): NetworkEnvironmentSnapshot {
        val previous = _environmentFlow.value
        val next = readCurrentSnapshotInternal()
        _environmentFlow.value = next

        val transportChanged = previous.transports != next.transports
        val vpnToggled = previous.hasVpn != next.hasVpn
        val connectivityReturned = (!previous.isNetworkAvailable && next.isNetworkAvailable) ||
            (!previous.isValidated && next.isValidated)

        if (previous.isNetworkAvailable != next.isNetworkAvailable ||
            previous.isValidated != next.isValidated ||
            previous.isCaptivePortal != next.isCaptivePortal ||
            transportChanged ||
            vpnToggled ||
            previous.isPrivateDnsActive != next.isPrivateDnsActive ||
            previous.hasProxy != next.hasProxy
        ) {
            _networkChanges.tryEmit(
                NetworkChangeEvent(
                    previous = previous,
                    current = next,
                    connectivityReturned = connectivityReturned,
                    vpnToggled = vpnToggled,
                    transportChanged = transportChanged
                )
            )
        }
        return next
    }

    fun readCurrentSnapshot(): NetworkEnvironmentSnapshot {
        return refreshSnapshot()
    }

    fun isProbablyOnline(): Boolean {
        val snap = readCurrentSnapshot()
        return snap.isNetworkAvailable && snap.hasInternetCapability && (snap.isValidated || snap.hasVpn)
    }

    fun recordPrimaryApiOutcome(
        succeeded: Boolean,
        wasNetworkError: Boolean,
        snapshot: NetworkEnvironmentSnapshot = _environmentFlow.value
    ) {
        val now = System.currentTimeMillis()
        if (succeeded) {
            if (snapshot.hasVpn) {
                lastApiSuccessWithVpnAt = now
            } else {
                // Direct path succeeded: clear stale failure clues.
                lastApiFailureWithoutVpnAt = 0L
            }
        } else if (wasNetworkError) {
            if (snapshot.hasVpn) {
                lastApiFailureWithVpnAt = now
            } else {
                lastApiFailureWithoutVpnAt = now
            }
        }
    }

    fun currentVpnComparisonEvidence(): VpnComparisonEvidence {
        val windowMs = 15 * 60 * 1000L
        val now = System.currentTimeMillis()
        val failedWithout = lastApiFailureWithoutVpnAt > 0L && (now - lastApiFailureWithoutVpnAt) <= windowMs
        val succeededWith = lastApiSuccessWithVpnAt > 0L && (now - lastApiSuccessWithVpnAt) <= windowMs
        val failedWith = lastApiFailureWithVpnAt > 0L && (now - lastApiFailureWithVpnAt) <= windowMs
        return VpnComparisonEvidence(
            failedWithoutVpn = failedWithout,
            succeededWithVpn = succeededWith,
            failedWithVpn = failedWith
        )
    }

    private fun readCurrentSnapshotInternal(): NetworkEnvironmentSnapshot {
        snapshotOverride?.let { overrideReader ->
            val raw = overrideReader.invoke()
            return raw.copy(changeGeneration = generationCounter.incrementAndGet())
        }

        val cm = connectivityManager ?: return NetworkEnvironmentSnapshot(
            isNetworkAvailable = false,
            changeGeneration = generationCounter.incrementAndGet()
        )
        val activeNetwork = cm.activeNetwork
        if (activeNetwork == null) {
            return NetworkEnvironmentSnapshot(
                isNetworkAvailable = false,
                changeGeneration = generationCounter.incrementAndGet()
            )
        }

        val capabilities = cm.getNetworkCapabilities(activeNetwork)
        val linkProperties = cm.getLinkProperties(activeNetwork)
        val transports = extractTransports(capabilities)
        val hasInternet = capabilities?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
        val isValidated = capabilities?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
        val isCaptivePortal = capabilities?.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL) == true
        val hasVpn = capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true ||
            NetworkTransportType.VPN in transports

        var isPrivateDnsActive: Boolean? = null
        var privateDnsServer: String? = null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && linkProperties != null) {
            isPrivateDnsActive = linkProperties.isPrivateDnsActive
            privateDnsServer = linkProperties.privateDnsServerName
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?.take(64)
        }

        val linkProxy = linkProperties?.httpProxy
        @Suppress("DEPRECATION")
        val defaultProxy = linkProxy ?: cm.defaultProxy
        val hasProxy = defaultProxy != null && !defaultProxy.host.isNullOrBlank()
        val proxySummary = if (hasProxy) {
            val host = defaultProxy?.host?.trim().orEmpty().take(64)
            val port = defaultProxy?.port ?: -1
            if (port > 0) "$host:$port" else host
        } else {
            null
        }

        return NetworkEnvironmentSnapshot(
            isNetworkAvailable = capabilities != null,
            hasInternetCapability = hasInternet,
            isValidated = isValidated,
            isCaptivePortal = isCaptivePortal,
            transports = if (transports.isEmpty()) setOf(NetworkTransportType.NONE) else transports,
            hasVpn = hasVpn,
            isPrivateDnsActive = isPrivateDnsActive,
            privateDnsServerName = privateDnsServer,
            hasProxy = hasProxy,
            proxySummary = proxySummary,
            capturedAtMs = System.currentTimeMillis(),
            changeGeneration = generationCounter.incrementAndGet()
        )
    }

    private fun extractTransports(capabilities: NetworkCapabilities?): Set<NetworkTransportType> {
        if (capabilities == null) return setOf(NetworkTransportType.NONE)
        val set = linkedSetOf<NetworkTransportType>()
        if (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) set.add(NetworkTransportType.WIFI)
        if (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) set.add(NetworkTransportType.CELLULAR)
        if (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) set.add(NetworkTransportType.ETHERNET)
        if (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) set.add(NetworkTransportType.VPN)
        if (set.isEmpty()) set.add(NetworkTransportType.OTHER)
        return set
    }

    companion object {
        @Volatile
        private var instance: NetworkHealthMonitor? = null

        fun getInstance(context: Context): NetworkHealthMonitor {
            return instance ?: synchronized(this) {
                instance ?: NetworkHealthMonitor(context.applicationContext).also { instance = it }
            }
        }
    }
}
