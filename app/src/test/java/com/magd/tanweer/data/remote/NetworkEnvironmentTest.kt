package com.magd.tanweer.data.remote

import com.magd.tanweer.BuildConfig
import org.junit.Assert.assertEquals
import org.junit.Test

class NetworkEnvironmentTest {

    private val expectedBaseUrl = "https://tanweer.magd.workers.dev/"

    @Test
    fun apiBaseUrlAlwaysUsesTheCanonicalWorker() {
        assertEquals(expectedBaseUrl, NetworkModule.apiBaseUrl)
    }

    @Test
    fun relativeApiUrlsUseTheCanonicalWorker() {
        assertEquals(
            "${expectedBaseUrl}api/v1/health",
            NetworkModule.resolveApiUrl("/api/v1/health")
        )
    }

    @Test
    fun websocketUrlsUseTheCanonicalWorker() {
        val expectedWebSocketBase = expectedBaseUrl.replaceFirst("https://", "wss://")
        assertEquals(
            "${expectedWebSocketBase}ws/groups/test-group",
            NetworkModule.resolveWebSocketUrl("/ws/groups/test-group")
        )
    }

    @Test
    fun simulationsRemainOnTheirIndependentStaticWorker() {
        assertEquals(
            "https://tanweer-simulations.magd.workers.dev/",
            BuildConfig.SIMULATIONS_BASE_URL
        )
    }

    @Test
    fun absoluteExternalUrlsRemainUnchanged() {
        val externalUrl = "https://cdn.example.com/media/image.webp"
        assertEquals(externalUrl, NetworkModule.resolveApiUrl(externalUrl))
    }
}
