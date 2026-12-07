package com.magd.tanweer.data.network

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings

sealed class SettingsNavigationResult {
    object OpenedDirect : SettingsNavigationResult()
    data class OpenedFallback(val actionName: String) : SettingsNavigationResult()
    object Unavailable : SettingsNavigationResult()
}

/**
 * Opens Android system network screens strictly on explicit user action,
 * validating handlers and gracefully falling back across API levels and OEM skins.
 */
object NetworkSettingsNavigator {

    fun openForAction(context: Context, actionType: DiagnosticActionType): SettingsNavigationResult {
        return when (actionType) {
            DiagnosticActionType.OPEN_WIFI_SETTINGS -> openWifiSettings(context)
            DiagnosticActionType.OPEN_NETWORK_SETTINGS -> openNetworkSettings(context)
            DiagnosticActionType.OPEN_VPN_SETTINGS -> openVpnSettings(context)
            DiagnosticActionType.OPEN_PRIVATE_DNS_SETTINGS -> openPrivateDnsSettings(context)
            DiagnosticActionType.OPEN_CAPTIVE_PORTAL_SIGN_IN -> openCaptivePortalSignIn(context)
            else -> SettingsNavigationResult.Unavailable
        }
    }

    fun openWifiSettings(context: Context): SettingsNavigationResult {
        return launchWithFallbacks(
            context,
            listOf(
                Settings.ACTION_WIFI_SETTINGS,
                Settings.ACTION_WIRELESS_SETTINGS,
                Settings.ACTION_SETTINGS
            ),
            primaryAction = Settings.ACTION_WIFI_SETTINGS
        )
    }

    fun openNetworkSettings(context: Context): SettingsNavigationResult {
        val candidates = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            listOf(
                Settings.Panel.ACTION_INTERNET_CONNECTIVITY,
                Settings.ACTION_WIRELESS_SETTINGS,
                Settings.ACTION_WIFI_SETTINGS,
                Settings.ACTION_SETTINGS
            )
        } else {
            listOf(
                Settings.ACTION_WIRELESS_SETTINGS,
                Settings.ACTION_WIFI_SETTINGS,
                Settings.ACTION_SETTINGS
            )
        }
        return launchWithFallbacks(
            context,
            candidates,
            primaryAction = candidates.first()
        )
    }

    fun openVpnSettings(context: Context): SettingsNavigationResult {
        val vpnAction = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            Settings.ACTION_VPN_SETTINGS
        } else {
            "android.settings.VPN_SETTINGS"
        }
        return launchWithFallbacks(
            context,
            listOf(
                vpnAction,
                "android.net.vpn.SETTINGS",
                Settings.ACTION_WIRELESS_SETTINGS,
                Settings.ACTION_SETTINGS
            ),
            primaryAction = vpnAction
        )
    }

    fun openPrivateDnsSettings(context: Context): SettingsNavigationResult {
        val candidates = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            listOf(
                "android.settings.PRIVATE_DNS_SETTINGS",
                Settings.ACTION_WIRELESS_SETTINGS,
                Settings.ACTION_SETTINGS
            )
        } else {
            listOf(
                Settings.ACTION_WIRELESS_SETTINGS,
                Settings.ACTION_WIFI_SETTINGS,
                Settings.ACTION_SETTINGS
            )
        }
        return launchWithFallbacks(
            context,
            candidates,
            primaryAction = "android.settings.PRIVATE_DNS_SETTINGS"
        )
    }

    fun openCaptivePortalSignIn(context: Context): SettingsNavigationResult {
        val browserIntent = Intent(Intent.ACTION_VIEW, Uri.parse("http://connectivitycheck.gstatic.com/generate_204"))
        if (tryStartActivity(context, browserIntent)) {
            return SettingsNavigationResult.OpenedFallback("CAPTIVE_PORTAL_BROWSER")
        }
        return openWifiSettings(context)
    }

    private fun launchWithFallbacks(
        context: Context,
        actions: List<String>,
        primaryAction: String
    ): SettingsNavigationResult {
        for (action in actions) {
            val intent = Intent(action)
            if (tryStartActivity(context, intent)) {
                return if (action == primaryAction) {
                    SettingsNavigationResult.OpenedDirect
                } else {
                    SettingsNavigationResult.OpenedFallback(action)
                }
            }
        }
        return SettingsNavigationResult.Unavailable
    }

    private fun tryStartActivity(context: Context, intent: Intent): Boolean {
        val pm = context.packageManager
        if (intent.resolveActivity(pm) == null) return false
        if (context !is android.app.Activity) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return try {
            context.startActivity(intent)
            true
        } catch (_: ActivityNotFoundException) {
            false
        } catch (_: SecurityException) {
            false
        }
    }
}
