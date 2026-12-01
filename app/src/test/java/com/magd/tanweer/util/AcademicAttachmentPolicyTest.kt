package com.magd.tanweer.util

import com.magd.tanweer.data.model.MediaItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AcademicAttachmentPolicyTest {
    private val apiBase = "https://api.tanweer.test/"

    @Test
    fun legacyHomeworkMediaBlobWithoutExtensionDefaultsToImageAndKeepsApiOrigin() {
        val item = AcademicAttachmentPolicy.fromUrls(
            listOf("https://api.tanweer.test/api/v1/media/med_123"),
            apiBase
        ).single()

        assertEquals(AcademicAttachmentKind.IMAGE, item.kind)
        assertEquals("image/jpeg", item.mimeType)
        assertTrue(item.requiresAuth)
        assertEquals("", item.displayName)
    }

    @Test
    fun externalPdfIsClassifiedWithoutAttachingSessionCredentials() {
        val item = AcademicAttachmentPolicy.fromUrls(
            listOf("https://cdn.example.test/lesson-notes.pdf"),
            apiBase
        ).single()

        assertEquals(AcademicAttachmentKind.PDF, item.kind)
        assertEquals("application/pdf", item.mimeType)
        assertFalse(item.requiresAuth)
        assertEquals("lesson-notes.pdf", item.displayName)
    }

    @Test
    fun preservesAllDistinctAttachmentsBeyondThreeAndSkipsDuplicateUrls() {
        val items = AcademicAttachmentPolicy.fromUrls(
            listOf(
                "https://cdn.example.test/1.jpg",
                "https://cdn.example.test/2.jpg",
                "https://cdn.example.test/3.jpg",
                "https://cdn.example.test/4.jpg",
                "https://cdn.example.test/2.jpg"
            ),
            apiBase
        )

        assertEquals(4, items.size)
        assertEquals(listOf("1.jpg", "2.jpg", "3.jpg", "4.jpg"), items.map { it.displayName })
        assertTrue(items.all { it.kind == AcademicAttachmentKind.IMAGE })
    }

    @Test
    fun honorsStoredMimeTypeForContentMediaWithoutFileExtension() {
        val item = AcademicAttachmentPolicy.fromMedia(
            listOf(
                MediaItem(
                    id = "media_pdf",
                    pageOrder = 1,
                    url = "https://api.tanweer.test/api/v1/media/med_pdf",
                    mimeType = "application/pdf",
                    fileSize = 1024,
                    checksum = "abc"
                )
            ),
            apiBase
        ).single()

        assertEquals(AcademicAttachmentKind.PDF, item.kind)
        assertEquals(1024L, item.sizeBytes)
        assertTrue(item.requiresAuth)
    }

    @Test
    fun recognizesLegacyAbsoluteLocalPathsAsFileUris() {
        val item = AcademicAttachmentPolicy.fromUrls(
            listOf("/data/user/0/com.magd.tanweer/files/lesson-page.jpg"),
            apiBase
        ).single()

        assertTrue(item.uri.startsWith("file://"))
        assertEquals(AcademicAttachmentKind.IMAGE, item.kind)
        assertFalse(item.requiresAuth)
    }

    @Test
    fun rejectsUnsupportedSchemesRatherThanTreatingThemAsExternalFiles() {
        assertTrue(
            AcademicAttachmentPolicy.fromUrls(
                listOf("javascript:alert(1)", "data:text/plain,unsafe"),
                apiBase
            ).isEmpty()
        )
    }
}
