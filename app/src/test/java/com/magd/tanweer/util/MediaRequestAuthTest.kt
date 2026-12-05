package com.magd.tanweer.util

import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaRequestAuthTest {
    @Test
    fun sendsLiveBearerTokenToConfiguredTanweerOrigin() {
        val headers = buildMediaRequestHeaders(
            remoteUrl = "https://api.tanweer.test/api/v1/media/med_123",
            apiBaseUrl = "https://api.tanweer.test/",
            authToken = "  session-token  ",
            groupId = "class_10_A"
        )

        assertEquals("Bearer session-token", headers["Authorization"])
        assertEquals("class_10_A", headers["X-Group-Id"])
    }

    @Test
    fun neverSendsBearerTokenToExternalMediaHost() {
        val headers = buildMediaRequestHeaders(
            remoteUrl = "https://cdn.example.test/lesson/page.jpg",
            apiBaseUrl = "https://api.tanweer.test/",
            authToken = "session-token",
            groupId = "class_10_A"
        )

        assertTrue(headers.isEmpty())
        assertFalse(headers.containsKey("Authorization"))
    }

    @Test(expected = IOException::class)
    fun rejectsInternalMediaRequestWhenNoActiveSessionTokenExists() {
        buildMediaRequestHeaders(
            remoteUrl = "https://api.tanweer.test/api/v1/media/med_123",
            apiBaseUrl = "https://api.tanweer.test/",
            authToken = null,
            groupId = "class_10_A"
        )
    }

    @Test
    fun treatsExplicitDefaultPortAsSameOrigin() {
        val headers = buildMediaRequestHeaders(
            remoteUrl = "https://api.tanweer.test:443/api/v1/media/med_123",
            apiBaseUrl = "https://api.tanweer.test/",
            authToken = "session-token",
            groupId = ""
        )

        assertEquals("Bearer session-token", headers["Authorization"])
        assertFalse(headers.containsKey("X-Group-Id"))
    }
    @Test
    fun rejectsSameHostWhenSchemeOrPortDiffers() {
        assertTrue(buildMediaRequestHeaders(
            remoteUrl = "http://api.tanweer.test/api/v1/media/med_123",
            apiBaseUrl = "https://api.tanweer.test/",
            authToken = "session-token",
            groupId = "class_10_A"
        ).isEmpty())
        assertTrue(buildMediaRequestHeaders(
            remoteUrl = "https://api.tanweer.test:8443/api/v1/media/med_123",
            apiBaseUrl = "https://api.tanweer.test/",
            authToken = "session-token",
            groupId = "class_10_A"
        ).isEmpty())
    }

    @Test
    fun treatsRelativeMediaPathsAsApiUrlsOnlyAfterResolution() {
        assertTrue(buildMediaRequestHeaders(
            remoteUrl = "/api/v1/media/med_123",
            apiBaseUrl = "https://api.tanweer.test/",
            authToken = "session-token",
            groupId = "class_10_A"
        ).isEmpty())
        assertTrue(isTanweerApiOrigin(
            "https://api.tanweer.test/api/v1/media/med_123",
            "https://api.tanweer.test/"
        ))
    }

    @Test
    fun appSessionHeadersAreNeverAttachedToExternalMediaHosts() {
        val headers = buildApiSessionHeaders(
            remoteUrl = "https://cdn.example.test/photo.jpg",
            apiBaseUrl = "https://api.tanweer.test/",
            authToken = "private-session-token",
            deviceId = "device-secret",
            appVersion = "1.2.3",
            appVersionCode = "123"
        )

        assertTrue(headers.isEmpty())
        assertFalse(headers.containsKey("Authorization"))
        assertFalse(headers.containsKey("X-Device-Id"))
    }

    @Test
    fun appSessionHeadersAreAttachedToConfiguredApiOriginOnly() {
        val headers = buildApiSessionHeaders(
            remoteUrl = "https://api.tanweer.test/api/v1/media/med_123",
            apiBaseUrl = "https://api.tanweer.test/",
            authToken = "private-session-token",
            deviceId = "device-secret",
            appVersion = "1.2.3",
            appVersionCode = "123"
        )

        assertEquals("Bearer private-session-token", headers["Authorization"])
        assertEquals("device-secret", headers["X-Device-Id"])
        assertEquals("1.2.3", headers["X-App-Version"])
        assertEquals("123", headers["X-App-Version-Code"])
    }

}
