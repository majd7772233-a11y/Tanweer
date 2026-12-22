package com.magd.tanweer.data.tanboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class TanBoardManifestAndPathTest {

    private val validHashA = "a".repeat(64)
    private val validHashB = "b".repeat(64)

    @Test
    fun parse_stripsBom_validatesSchema_andCategorizesPacks() {
        val raw = "\uFEFF" + """
            {
              "schemaVersion": 1,
              "packId": "tanboard-resources",
              "version": "1.2.0",
              "minCoreVersion": "1.0.0",
              "integrityAlgorithm": "SHA-256",
              "totalSize": 300,
              "files": [
                { "path": "assets/quran.json", "size": 100, "sha256": "$validHashA", "required": true },
                { "path": "games/إكس أو.html", "size": 120, "sha256": "$validHashB", "contentType": "text/html" },
                { "path": "room/الخلية النباتية .html", "size": 80, "sha256": "$validHashA" }
              ]
            }
        """.trimIndent()

        val manifest = TanBoardManifestParser.parse(raw)
        assertEquals("tanboard-resources", manifest.packId)
        assertEquals("1.2.0", manifest.version)
        assertEquals(3, manifest.fileCount)
        assertEquals(300L, manifest.totalSizeBytes)
        assertEquals(TanBoardPackId.CORE, manifest.files[0].packId)
        assertEquals(TanBoardPackId.GAMES, manifest.files[1].packId)
        assertEquals(TanBoardPackId.ROOMS, manifest.files[2].packId)
        assertEquals("room/الخلية النباتية .html", manifest.files[2].path)
    }

    @Test(expected = IllegalArgumentException::class)
    fun parse_rejectsIncompatibleMinCoreVersion() {
        val raw = """
            {
              "schemaVersion": 1,
              "packId": "tanboard-resources",
              "version": "2.0.0",
              "minCoreVersion": "2.5.0",
              "integrityAlgorithm": "SHA-256",
              "files": [{ "path": "assets/quran.json", "size": 10, "sha256": "$validHashA" }]
            }
        """.trimIndent()
        TanBoardManifestParser.parse(raw, currentCoreVersion = "1.0.0")
    }

    @Test(expected = IllegalArgumentException::class)
    fun parse_rejectsInvalidSha256() {
        val raw = """
            {
              "schemaVersion": 1,
              "packId": "tanboard-resources",
              "version": "1.0.0",
              "minCoreVersion": "1.0.0",
              "files": [{ "path": "assets/quran.json", "size": 10, "sha256": "not-a-sha" }]
            }
        """.trimIndent()
        TanBoardManifestParser.parse(raw)
    }

    @Test(expected = IllegalArgumentException::class)
    fun parse_rejectsDuplicatePaths() {
        val raw = """
            {
              "schemaVersion": 1,
              "packId": "tanboard-resources",
              "version": "1.0.0",
              "minCoreVersion": "1.0.0",
              "files": [
                { "path": "assets/a.png", "size": 10, "sha256": "$validHashA" },
                { "path": "assets/a.png", "size": 10, "sha256": "$validHashB" }
              ]
            }
        """.trimIndent()
        TanBoardManifestParser.parse(raw)
    }

    @Test
    fun pathPolicy_blocksTraversal_absolute_backslashes_nullBytes_andSchemes() {
        assertNull(TanBoardPathPolicy.normalizeRelativePath("../secret.txt"))
        assertNull(TanBoardPathPolicy.normalizeRelativePath("assets/../../etc/passwd"))
        assertNull(TanBoardPathPolicy.normalizeRelativePath("assets/%2e%2e/secret.txt"))
        assertNull(TanBoardPathPolicy.normalizeRelativePath("/etc/passwd"))
        assertNull(TanBoardPathPolicy.normalizeRelativePath("C:\\Windows\\system.ini"))
        assertNull(TanBoardPathPolicy.normalizeRelativePath("assets\\evil.js"))
        assertNull(TanBoardPathPolicy.normalizeRelativePath("assets/ok.png\u0000.txt"))
        assertNull(TanBoardPathPolicy.normalizeRelativePath("file:///sdcard/a.png"))
        assertNull(TanBoardPathPolicy.normalizeRelativePath("assets/a.png?token=1"))
        assertEquals("assets/a.png", TanBoardPathPolicy.normalizeRelativePath("assets/a.png"))
    }

    @Test
    fun pathPolicy_encodesSegmentsIndividually_andPreservesArabicAndTrailingSpaces() {
        val url = TanBoardPathPolicy.buildEncodedRemoteUrl(
            "https://raw.githubusercontent.com/majd7772233-a11y/Tanweer-Board/main/resources/",
            "room/الخلية النباتية .html"
        )
        assertNotNull(url)
        assertTrue(url!!.contains("/room/"))
        assertTrue(url.contains("%20"))
        assertFalse(url.contains("%2F"))
        assertEquals(
            "room/الخلية النباتية .html",
            TanBoardPathPolicy.extractBoardRelativePath("/assets/board/room/الخلية النباتية .html")
        )
        assertNull(TanBoardPathPolicy.extractBoardRelativePath("/assets/board/../secret"))
        assertNull(TanBoardPathPolicy.extractBoardRelativePath("/other/path"))
    }

    @Test
    fun pathPolicy_resolvesMimeTypes_andBlocksRemovedHosts() {
        assertEquals("application/javascript", TanBoardPathPolicy.resolveMimeType("src/main.js"))
        assertEquals("text/html", TanBoardPathPolicy.resolveMimeType("games/إكس أو.html"))
        assertEquals("application/pdf", TanBoardPathPolicy.resolveMimeType("book.pdf"))
        assertEquals("UTF-8", TanBoardPathPolicy.resolveCharset("text/html"))
        assertNull(TanBoardPathPolicy.resolveCharset("image/png"))
        assertTrue(TanBoardPathPolicy.isBlockedHost("generativelanguage.googleapis.com"))
        assertTrue(TanBoardPathPolicy.isBlockedHost("pixabay.com"))
        assertTrue(TanBoardPathPolicy.isBlockedHost("morningboard-api.magd.workers.dev"))
        assertTrue(TanBoardPathPolicy.isBlockedHost("sapah-board-95e6d-default-rtdb.firebaseio.com"))
        assertFalse(TanBoardPathPolicy.isBlockedHost("spahboard-meeting.ninjascribe.workers.dev"))
        assertFalse(TanBoardPathPolicy.isBlockedHost("appassets.androidplatform.net"))
        // External room WebView is STRICT default-deny HTTPS allowlist.
        assertFalse(TanBoardPathPolicy.isBlockedHostForExternalRoom("spahboard-meeting.ninjascribe.workers.dev"))
        assertFalse(TanBoardPathPolicy.isBlockedHostForExternalRoom("sapah-board-95e6d-default-rtdb.firebaseio.com"))
        assertFalse(TanBoardPathPolicy.isBlockedHostForExternalRoom("spahboard-meeting.ninjascribe.workers.dev."))
        assertTrue(TanBoardPathPolicy.isBlockedHostForExternalRoom("generativelanguage.googleapis.com"))
        assertTrue(TanBoardPathPolicy.isBlockedHostForExternalRoom("pixabay.com"))
        assertTrue(TanBoardPathPolicy.isBlockedHostForExternalRoom("morningboard-api.magd.workers.dev"))
        assertTrue(TanBoardPathPolicy.isBlockedHostForExternalRoom("sapah-board-95e6d.firebaseapp.com"))
        assertTrue(TanBoardPathPolicy.isBlockedHostForExternalRoom("other-project.firebaseio.com"))
        assertTrue(TanBoardPathPolicy.isBlockedHostForExternalRoom("example.com"))
        assertTrue(TanBoardPathPolicy.isBlockedHostForExternalRoom("example.com."))
        assertTrue(TanBoardPathPolicy.isBlockedHostForExternalRoom("sub.spahboard-meeting.ninjascribe.workers.dev"))
        assertTrue(TanBoardPathPolicy.isBlockedHostForExternalRoom("spahboard-meeting.ninjascribe.workers.dev.evil.com"))
        assertTrue(TanBoardPathPolicy.isBlockedHostForExternalRoom("sub.sapah-board-95e6d-default-rtdb.firebaseio.com"))
        assertTrue(TanBoardPathPolicy.isBlockedHostForExternalRoom(""))
        assertTrue(TanBoardPathPolicy.isBlockedHostForExternalRoom("   "))
        assertTrue(TanBoardPathPolicy.isBlockedHostForExternalRoom(null))
    }

    @Test
    fun pathPolicy_externalRoomResourceAllowlist_allowsOnlyExactHttpsHosts() {
        // Allowed exact HTTPS hosts
        assertTrue(TanBoardPathPolicy.isAllowedExternalRoomResource("https", "spahboard-meeting.ninjascribe.workers.dev"))
        assertTrue(TanBoardPathPolicy.isAllowedExternalRoomResource("HTTPS", "SPAHBOARD-MEETING.NINJASCRIBE.WORKERS.DEV"))
        assertTrue(TanBoardPathPolicy.isAllowedExternalRoomResource("https", "sapah-board-95e6d-default-rtdb.firebaseio.com"))
        assertTrue(TanBoardPathPolicy.isAllowedExternalRoomResource("https", "spahboard-meeting.ninjascribe.workers.dev."))

        // Blocked schemes even on allowed hosts
        assertFalse(TanBoardPathPolicy.isAllowedExternalRoomResource("http", "spahboard-meeting.ninjascribe.workers.dev"))
        assertFalse(TanBoardPathPolicy.isAllowedExternalRoomResource("http", "sapah-board-95e6d-default-rtdb.firebaseio.com"))
        assertFalse(TanBoardPathPolicy.isAllowedExternalRoomResource("file", "spahboard-meeting.ninjascribe.workers.dev"))
        assertFalse(TanBoardPathPolicy.isAllowedExternalRoomResource("content", "spahboard-meeting.ninjascribe.workers.dev"))
        assertFalse(TanBoardPathPolicy.isAllowedExternalRoomResource("data", null))
        assertFalse(TanBoardPathPolicy.isAllowedExternalRoomResource("javascript", null))
        assertFalse(TanBoardPathPolicy.isAllowedExternalRoomResource(null, "spahboard-meeting.ninjascribe.workers.dev"))
        assertFalse(TanBoardPathPolicy.isAllowedExternalRoomResource("", "spahboard-meeting.ninjascribe.workers.dev"))

        // Blocked unknown, Firebase, subdomain, lookalike, trailing-dot, and blank hosts
        assertFalse(TanBoardPathPolicy.isAllowedExternalRoomResource("https", "example.com"))
        assertFalse(TanBoardPathPolicy.isAllowedExternalRoomResource("https", "example.com."))
        assertFalse(TanBoardPathPolicy.isAllowedExternalRoomResource("https", "random-cdn.example.net"))
        assertFalse(TanBoardPathPolicy.isAllowedExternalRoomResource("https", "another-app-default-rtdb.firebaseio.com"))
        assertFalse(TanBoardPathPolicy.isAllowedExternalRoomResource("https", "sapah-board-95e6d.firebaseapp.com"))
        assertFalse(TanBoardPathPolicy.isAllowedExternalRoomResource("https", "firebaseio.com"))
        assertFalse(TanBoardPathPolicy.isAllowedExternalRoomResource("https", "sub.spahboard-meeting.ninjascribe.workers.dev"))
        assertFalse(TanBoardPathPolicy.isAllowedExternalRoomResource("https", "spahboard-meeting.ninjascribe.workers.dev.evil.com"))
        assertFalse(TanBoardPathPolicy.isAllowedExternalRoomResource("https", "notspahboard-meeting.ninjascribe.workers.dev"))
        assertFalse(TanBoardPathPolicy.isAllowedExternalRoomResource("https", ""))
        assertFalse(TanBoardPathPolicy.isAllowedExternalRoomResource("https", null))

        // Navigation allowlist rejects trailing-dot spoofs & non-HTTPS
        assertTrue(TanBoardPathPolicy.isAllowedExternalShareNavigation("https", "spahboard-meeting.ninjascribe.workers.dev.", "/share"))
        assertFalse(TanBoardPathPolicy.isAllowedExternalShareNavigation("https", "spahboard-meeting.ninjascribe.workers.dev.evil.com", "/share"))
        assertFalse(TanBoardPathPolicy.isAllowedExternalShareNavigation("https", "sapah-board-95e6d-default-rtdb.firebaseio.com", "/share"))
        assertFalse(TanBoardPathPolicy.isAllowedExternalShareNavigation("file", "", "/share.html"))
    }
}
