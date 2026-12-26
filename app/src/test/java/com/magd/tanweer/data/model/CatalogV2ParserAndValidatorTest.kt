package com.magd.tanweer.data.model

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.magd.tanweer.util.BookTitleQualityAuditor
import com.magd.tanweer.util.SubjectNormalizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CatalogV2ParserAndValidatorTest {

    @Test
    fun `bundled real catalog v2 parses cleanly with all 366 records`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val rawJson = context.assets.open(CatalogV2ParserAndValidator.BUNDLED_CATALOG_ASSET_PATH)
            .bufferedReader(Charsets.UTF_8)
            .use { it.readText() }

        val result = CatalogV2ParserAndValidator.parseAndValidate(rawJson)
        assertTrue(
            "Expected Valid catalog, got: $result",
            result is CatalogV2ValidationResult.Valid
        )

        val parsed = (result as CatalogV2ValidationResult.Valid).catalog
        assertEquals(366, parsed.editions.size)
        assertEquals(366, parsed.editions.map { it.editionId }.toSet().size)
        assertEquals(254, parsed.families.size)
        assertEquals(2, parsed.snapshot.schemaVersion)

        // All grades 0 (KG) through 12 must be present.
        assertEquals((0..12).toSet(), parsed.editions.map { it.gradeId }.toSet())

        // Hidden fallback tag `books-v1` must never appear as an edition.
        assertTrue(parsed.editions.none { it.releaseTag.equals("books-v1", ignoreCase = true) })

        // Every family must have exactly one default edition, preferring 2017 when available.
        parsed.editions.groupBy { it.bookFamilyId }.forEach { (familyId, familyEditions) ->
            val defaults = familyEditions.filter { it.isDefault }
            assertEquals("Family $familyId must have 1 default", 1, defaults.size)
            if (familyEditions.any { it.publicationYear == 2017 }) {
                assertEquals(
                    "Family $familyId should default to 2017 edition",
                    2017,
                    defaults.single().publicationYear
                )
            }
        }

        // Known dirty subject IDs from catalog.v2.json should normalize cleanly.
        assertTrue(parsed.editions.none { it.subjectId == "phylasophy_12th" })
        assertTrue(parsed.editions.none { it.subjectId == "neighborhoods" })
        assertTrue(parsed.editions.none { it.subjectId == "neighborhoodsactivities" })
        assertTrue(parsed.editions.none { it.subjectId == "physical_10th" })
        assertTrue(parsed.editions.none { it.subjectId == "al_eiman_10th" })
        assertTrue(parsed.editions.none { it.subjectId == "principlescartography" })

        // `biology_chapter` stays isolated from `biology`.
        assertNotEquals("biology", SubjectNormalizer.normalizeKey("biology_chapter"))

        // Known garbage titles in catalog.v2.json must be flagged needs_review while preserving originalTitle.
        val pageRangeSample = parsed.editions.first { it.originalTitle == "P€1-8" }
        assertTrue(pageRangeSample.needsReview)
        assertFalse(pageRangeSample.title == "P€1-8")

        val viewerSample = parsed.editions.first { it.originalTitle == "Books Viewer: Print Page(s)" }
        assertTrue(viewerSample.needsReview)
        assertFalse(viewerSample.title.contains("Books Viewer", ignoreCase = true))

        val unitSample = parsed.editions.first { it.originalTitle == "UNIT 0" }
        assertTrue(unitSample.needsReview)

        // All download URLs must be HTTPS GitHub URLs with valid SHA-256 checksums.
        assertTrue(parsed.editions.all { it.downloadUrl.startsWith("https://github.com/") })
        assertTrue(parsed.editions.all { it.sha256?.length == 64 })

        // Colliding legacy keys must be marked AMBIGUOUS with null confirmedEditionId.
        val ambiguous = parsed.legacyMappings.filter { it.mappingStatus == "AMBIGUOUS" }
        assertTrue("Expected ambiguous colliding legacy groups", ambiguous.isNotEmpty())
        assertTrue(ambiguous.all { it.confirmedEditionId == null })
    }

    @Test
    fun `title auditor flags junk titles and keeps valid Arabic titles`() {
        val junk = listOf("6-1", "P 1-16", "P€1-8", "Books Viewer: Print Page(s)", "Unit 1", "Unite 1", "UNIT 0", "Cavr 10", "........eps")
        junk.forEach { raw ->
            val res = BookTitleQualityAuditor.audit(
                rawTitle = raw,
                originalFileName = "sample.pdf",
                subjectId = "math",
                gradeId = 5,
                publicationYear = 2017,
                track = "GENERAL",
                partNumber = 1,
                upstreamNeedsReview = false
            )
            assertTrue("Expected '$raw' to be flagged needsReview", res.needsReview)
            assertEquals(raw, res.originalTitle)
        }

        val valid = BookTitleQualityAuditor.audit(
            rawTitle = "الرياضيات للصف الخامس الأساسي",
            originalFileName = "math_5.pdf",
            subjectId = "math",
            gradeId = 5,
            publicationYear = 2017,
            track = "GENERAL",
            partNumber = 1,
            upstreamNeedsReview = false
        )
        assertFalse(valid.needsReview)
        assertNull(valid.reviewReason)
        assertEquals("الرياضيات للصف الخامس الأساسي", valid.displayTitle)
    }
}
