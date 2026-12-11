package com.magd.tanweer.util

import com.magd.tanweer.R
import java.io.IOException
import java.net.URL

/**
 * Builds authentication headers only for the configured Tanweer API origin.
 * External media hosts must never receive the user's bearer token.
 */
internal fun isTanweerApiOrigin(remoteUrl: String, apiBaseUrl: String): Boolean {
    val target = runCatching { URL(remoteUrl) }.getOrNull() ?: return false
    val apiOrigin = runCatching { URL(apiBaseUrl) }.getOrNull() ?: return false
    val targetPort = if (target.port >= 0) target.port else target.defaultPort
    val apiPort = if (apiOrigin.port >= 0) apiOrigin.port else apiOrigin.defaultPort
    return target.protocol.equals(apiOrigin.protocol, ignoreCase = true) &&
        target.host.equals(apiOrigin.host, ignoreCase = true) &&
        targetPort == apiPort
}

internal fun buildApiSessionHeaders(
    remoteUrl: String,
    apiBaseUrl: String,
    authToken: String?,
    deviceId: String?,
    appVersion: String,
    appVersionCode: String
): Map<String, String> {
    if (!isTanweerApiOrigin(remoteUrl, apiBaseUrl)) return emptyMap()
    return buildMap {
        authToken?.trim()?.takeIf { it.isNotEmpty() }?.let { put("Authorization", "Bearer $it") }
        deviceId?.trim()?.takeIf { it.isNotEmpty() }?.let { put("X-Device-Id", it) }
        put("X-App-Version", appVersion)
        put("X-App-Version-Code", appVersionCode)
    }
}

internal fun buildMediaRequestHeaders(
    remoteUrl: String,
    apiBaseUrl: String,
    authToken: String?,
    groupId: String
): Map<String, String> {
    if (!isTanweerApiOrigin(remoteUrl, apiBaseUrl)) return emptyMap()

    val token = authToken?.trim()?.takeIf { it.isNotEmpty() }
        ?: throw IOException(
            AppLocaleManager.str(
                R.string.media_auth_session_not_ready,
                "جلسة الدخول غير جاهزة. أعد فتح التطبيق أو سجّل الدخول ثم حاول مجدداً."
            )
        )

    return buildMap {
        put("Authorization", "Bearer $token")
        if (groupId.isNotBlank()) put("X-Group-Id", groupId)
    }
}
