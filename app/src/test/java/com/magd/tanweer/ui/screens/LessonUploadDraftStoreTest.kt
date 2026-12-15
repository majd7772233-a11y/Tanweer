package com.magd.tanweer.ui.screens

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LessonUploadDraftStoreTest {
    @Test
    fun roundTripPreservesLessonMetadataAndPageEditingState() {
        val original = LessonUploadDraft(
            subjectId = "physics",
            title = "Newton laws",
            description = "Class notes",
            studyDate = "2026-12-04",
            autoEnhance = false,
            step = 3,
            pages = listOf(
                LessonUploadDraftPage(
                    id = "page-1",
                    sourceUri = "file:///private/scan_draft_sources/source_page-1.source",
                    processedFilePath = "/private/pending_uploads/page_123_abcd.jpg",
                    rotation = 270f,
                    autoEnhance = false,
                    blackAndWhite = true,
                    cropInsetFraction = 0.12f
                )
            )
        )

        val restored = LessonUploadDraftCodec.decode(LessonUploadDraftCodec.encode(original))

        assertEquals(original, restored)
    }

    @Test
    fun rejectsUnknownDraftSchemaVersions() {
        assertNull(LessonUploadDraftCodec.decode("""{"version":99,"pages":[]}"""))
    }

    @Test
    fun clampsStepRotationAndCropValuesFromCorruptOrOldDrafts() {
        val restored = LessonUploadDraftCodec.decode(
            """{"version":1,"step":88,"pages":[{"id":"p","rotation":-90,"cropInsetFraction":0.9}]}"""
        )

        assertNotNull(restored)
        assertEquals(3, restored!!.step)
        assertEquals(270f, restored.pages.single().rotation)
        assertEquals(0.28f, restored.pages.single().cropInsetFraction)
    }

    @Test
    fun rejectsDraftsWithDuplicatePageIds() {
        val duplicate = LessonUploadDraft(
            subjectId = "math",
            title = "Duplicate IDs",
            description = "",
            studyDate = "2026-12-04",
            autoEnhance = true,
            step = 2,
            pages = listOf(
                LessonUploadDraftPage("same", null, null, 0f, true, false),
                LessonUploadDraftPage("same", null, null, 0f, true, false)
            )
        )

        assertNull(LessonUploadDraftCodec.decode(LessonUploadDraftCodec.encode(duplicate)))
    }

    @Test
    fun rejectsDraftsWithMoreThanTwentyPages() {
        val oversized = LessonUploadDraft(
            subjectId = "math",
            title = "Too many pages",
            description = "",
            studyDate = "2026-12-04",
            autoEnhance = true,
            step = 2,
            pages = (1..21).map { index ->
                LessonUploadDraftPage("page-$index", null, null, 0f, true, false)
            }
        )

        assertNull(LessonUploadDraftCodec.decode(LessonUploadDraftCodec.encode(oversized)))
    }

    @Test
    fun oldDraftPageWithoutCropMetadataDefaultsToNoCrop() {
        val restored = LessonUploadDraftCodec.decode(
            """{"version":1,"pages":[{"id":"p","rotation":0}]}"""
        )

        assertEquals(0f, restored!!.pages.single().cropInsetFraction)
        assertTrue(restored.pages.single().autoEnhance)
    }

    @Test
    fun refusesDraftMetadataThatWouldExceedTheAtomicFileReadLimit() = kotlinx.coroutines.runBlocking {
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val oversized = LessonUploadDraft(
            subjectId = "math",
            title = "Oversized metadata",
            description = "x".repeat(260_000),
            studyDate = "2026-12-04",
            autoEnhance = true,
            step = 1,
            pages = emptyList()
        )

        val result = runCatching { LessonUploadDraftStore.save(context, "large-draft", oversized) }

        assertTrue(result.isFailure)
        assertNull(LessonUploadDraftStore.load(context, "large-draft"))
        LessonUploadDraftStore.clear(context, "large-draft")
    }

    @Test
    fun persistedDraftIsScopedToItsAccountAndRestoresPrivatePageFiles() = kotlinx.coroutines.runBlocking {
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val sourceDirectory = java.io.File(context.filesDir, "scan_draft_sources").apply { mkdirs() }
        val uploadDirectory = java.io.File(context.filesDir, "pending_uploads").apply { mkdirs() }
        val source = java.io.File(sourceDirectory, "source_page-1.source").apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }
        val processed = java.io.File(uploadDirectory, "page_123_abcd.jpg").apply { writeBytes(byteArrayOf(5, 6, 7, 8)) }
        val draft = LessonUploadDraft(
            subjectId = "math",
            title = "Angles",
            description = "Parallel lines",
            studyDate = "2026-12-04",
            autoEnhance = true,
            step = 2,
            pages = listOf(
                LessonUploadDraftPage(
                    id = "page-1",
                    sourceUri = android.net.Uri.fromFile(source).toString(),
                    processedFilePath = processed.absolutePath,
                    rotation = 90f,
                    autoEnhance = true,
                    blackAndWhite = false,
                    cropInsetFraction = 0.1f
                )
            )
        )

        LessonUploadDraftStore.save(context, "account-one", draft)

        assertEquals(draft, LessonUploadDraftStore.load(context, "account-one"))
        assertNull(LessonUploadDraftStore.load(context, "account-two"))
        LessonUploadDraftStore.clear(context, "account-one")
        assertNull(LessonUploadDraftStore.load(context, "account-one"))
        source.delete()
        processed.delete()
        Unit
    }

    @Test
    fun rejectsPersistingDraftPagesWithOnlyExternalOrUntrustedPaths() = kotlinx.coroutines.runBlocking {
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val externalSource = java.io.File(context.cacheDir, "not-a-private-draft.jpg").apply {
            writeBytes(byteArrayOf(1, 2, 3))
        }
        val draft = LessonUploadDraft(
            subjectId = "math",
            title = "Untrusted refs",
            description = "",
            studyDate = "2026-12-04",
            autoEnhance = true,
            step = 2,
            pages = listOf(
                LessonUploadDraftPage(
                    id = "external",
                    sourceUri = android.net.Uri.fromFile(externalSource).toString(),
                    processedFilePath = externalSource.absolutePath,
                    rotation = 0f,
                    autoEnhance = true,
                    blackAndWhite = false
                )
            )
        )

        val result = runCatching { LessonUploadDraftStore.save(context, "account-security", draft) }

        assertTrue(result.isFailure)
        assertNull(LessonUploadDraftStore.load(context, "account-security"))
        LessonUploadDraftStore.clear(context, "account-security")
        externalSource.delete()
        Unit
    }
    @Test(expected = IllegalArgumentException::class)
    fun rejectsDraftsAboveTheTwentyPageSafetyLimit() = kotlinx.coroutines.runBlocking {
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val pages = (1..21).map { index ->
            LessonUploadDraftPage(
                id = "page-$index",
                sourceUri = null,
                processedFilePath = null,
                rotation = 0f,
                autoEnhance = true,
                blackAndWhite = false
            )
        }
        LessonUploadDraftStore.save(
            context,
            "too-many-pages",
            LessonUploadDraft("math", "Too many", "", "2026-12-04", true, 2, pages)
        )
    }
}