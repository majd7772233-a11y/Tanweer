package com.magd.tanweer.data.model

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.magd.tanweer.util.BookTitleQualityAuditor
import com.magd.tanweer.util.SubjectNormalizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class CatalogV2ParserAndValidatorTest {

    private fun loadBundledCatalog(): String {
        val context = ApplicationProvider.getApplicationContext<Context>()
        return context.assets.open(CatalogV2ParserAndValidator.BUNDLED_CATALOG_ASSET_PATH)
            .bufferedReader(Charsets.UTF_8)
            .use { it.readText() }
    }

    @Test
    fun `bundled real catalog v2 parses cleanly with all 362 records and 203 families`() {
        val result = CatalogV2ParserAndValidator.parseAndValidate(loadBundledCatalog())
        assertTrue("Expected Valid catalog, got: $result", result is CatalogV2ValidationResult.Valid)

        val parsed = (result as CatalogV2ValidationResult.Valid).catalog
        assertEquals(362, parsed.editions.size)
        assertEquals(362, parsed.editions.map { it.editionId }.toSet().size)
        assertEquals(203, parsed.families.size)
        assertEquals(2, parsed.snapshot.schemaVersion)
        assertEquals(0, parsed.snapshot.needsReviewCount)

        // All grades 0 (KG) through 12 must be present.
        assertEquals((0..12).toSet(), parsed.editions.map { it.gradeId }.toSet())

        // Hidden fallback tag `books-v1` must never appear as an edition.
        assertTrue(parsed.editions.none { it.releaseTag.equals("books-v1", ignoreCase = true) })

        // Same Yemeni national curriculum for both 2014 & 2017 cover variants.
        assertEquals("yemen-national-curriculum", parsed.curriculumId)
        assertEquals("المنهج اليمني", parsed.curriculumName)
        assertEquals("نسخة الغلاف 2017", parsed.editionLabelsByYear[2017])
        assertEquals("نسخة الغلاف 2014", parsed.editionLabelsByYear[2014])
        assertTrue(parsed.families.all { it.curriculum == "yemen-national-curriculum" })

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

        // Distinct subjects remain distinct and dirty IDs are absent.
        val subjectIds = parsed.editions.map { it.subjectId }.toSet()
        assertTrue(subjectIds.contains("cartography"))
        assertTrue(subjectIds.contains("english_handwriting"))
        assertTrue(subjectIds.contains("english_handwriting_work"))
        assertTrue(subjectIds.contains("math_exercises"))
        assertFalse(subjectIds.contains("principlescartography"))
        assertFalse(subjectIds.contains("phylasophy_12th"))
        assertFalse(subjectIds.contains("neighborhoods"))
        assertFalse(subjectIds.contains("neighborhoodsactivities"))
        assertFalse(subjectIds.contains("physical_10th"))
        assertFalse(subjectIds.contains("al_eiman_10th"))
        assertNotEquals("biology", SubjectNormalizer.normalizeKey("biology_chapter"))
        assertNotEquals("geography", SubjectNormalizer.normalizeKey("cartography"))

        // All download URLs must be HTTPS GitHub URLs with valid SHA-256 checksums and positive byte sizes.
        assertTrue(parsed.editions.all { it.downloadUrl.startsWith("https://github.com/") })
        assertTrue(parsed.editions.all { it.sha256?.length == 64 })
        assertTrue(parsed.editions.all { it.sizeBytes > 0L })

        // Colliding legacy keys must be marked AMBIGUOUS with null confirmedEditionId.
        val ambiguous = parsed.legacyMappings.filter { it.mappingStatus == "AMBIGUOUS" }
        assertTrue("Expected ambiguous colliding legacy groups", ambiguous.isNotEmpty())
        assertTrue(ambiguous.all { it.confirmedEditionId == null })
    }

    @Test
    fun `families group print editions while keeping part 1 part 2 combined and unsegmented distinct`() {
        val parsed = (CatalogV2ParserAndValidator.parseAndValidate(loadBundledCatalog())
            as CatalogV2ValidationResult.Valid).catalog

        // (1) Same family groups 2017 and 2014 cover variants under the SAME curriculum.
        val math2P1 = parsed.editions.filter { it.bookFamilyId == "family-2-general-math-p1" }
        assertEquals(2, math2P1.size)
        assertEquals(setOf(2014, 2017), math2P1.mapNotNull { it.publicationYear }.toSet())
        val math2P1Family = parsed.families.first { it.bookFamilyId == "family-2-general-math-p1" }
        assertEquals("yemen-national-curriculum", math2P1Family.curriculum)

        // (2) Part 1 and Part 2 remain separate families and never collapse into editions of one book.
        val math1P1 = parsed.editions.filter { it.bookFamilyId == "family-1-general-math-p1" }
        val math1P2 = parsed.editions.filter { it.bookFamilyId == "family-1-general-math-p2" }
        assertTrue(math1P1.isNotEmpty() && math1P2.isNotEmpty())
        assertTrue(math1P1.all { it.partNumber == 1 })
        assertTrue(math1P2.all { it.partNumber == 2 })

        // (3) combined_full_copy stays separate from part 1 / part 2 and is never invented as part 3.
        val combined = parsed.editions.first { it.editionId == "book-178ff7b802e41083df4a" }
        assertEquals("family-3-general-science-p0", combined.bookFamilyId)
        assertNull(combined.partNumber)
        assertEquals("COMBINED_FULL_COPY", combined.bookType)
        val combinedMeta = parsed.editionMetadataById[combined.editionId]
        assertNotNull(combinedMeta)
        assertEquals("combined_full_copy", combinedMeta!!.volumeKind)
        assertEquals(listOf(1, 2), combinedMeta.containsParts)

        // (4) unsegmented_complete preserves explicit volumeKind without fabricating part_number.
        val unsegmented = parsed.editions.first { it.editionId == "book-89d1191a0ca49deb02bb" }
        assertEquals("family-2-general-science-p0", unsegmented.bookFamilyId)
        assertNull(unsegmented.partNumber)
        assertEquals("UNSEGMENTED_COMPLETE", unsegmented.bookType)
        assertEquals("unsegmented_complete", parsed.editionMetadataById[unsegmented.editionId]?.volumeKind)
    }

    @Test
    fun `validator strictly rejects missing sha256 invalid sha256 and non positive size_bytes`() {
        val validSha = "a".repeat(64)
        fun sampleJson(sha256Field: String, sizeBytes: Long): String = """
            {
              "version": 2,
              "generated_at": "2026-12-27T05:17:41Z",
              "curriculum": { "id": "yemen-national-curriculum", "name": "المنهج اليمني" },
              "editions": [
                { "id": "yemen-curriculum-2017", "year": 2017, "label": "نسخة الغلاف 2017", "is_default": true }
              ],
              "books": [
                {
                  "id": "book-test-1",
                  "book_family_id": "family-test-1",
                  "grade_id": 1,
                  "subject_id": "math",
                  "title": "الرياضيات للصف الأول",
                  "print_year": 2017,
                  "download_url": "https://github.com/majd7772233-a11y/tanweer-books/releases/download/v2/sample.pdf",
                  "size_bytes": $sizeBytes,
                  $sha256Field
                  "part_number": 1
                }
              ]
            }
        """.trimIndent()

        val valid = CatalogV2ParserAndValidator.parseAndValidate(
            sampleJson("\"sha256\": \"$validSha\",", 1024L)
        )
        assertTrue(valid is CatalogV2ValidationResult.Valid)

        val missingSha = CatalogV2ParserAndValidator.parseAndValidate(
            sampleJson("", 1024L)
        )
        assertTrue(missingSha is CatalogV2ValidationResult.Invalid)
        assertTrue((missingSha as CatalogV2ValidationResult.Invalid).reasons.any { it.contains("MISSING_SHA256") })

        val badSha = CatalogV2ParserAndValidator.parseAndValidate(
            sampleJson("\"sha256\": \"1234\",", 1024L)
        )
        assertTrue(badSha is CatalogV2ValidationResult.Invalid)
        assertTrue((badSha as CatalogV2ValidationResult.Invalid).reasons.any { it.contains("INVALID_SHA256") })

        val zeroSize = CatalogV2ParserAndValidator.parseAndValidate(
            sampleJson("\"sha256\": \"$validSha\",", 0L)
        )
        assertTrue(zeroSize is CatalogV2ValidationResult.Invalid)
        assertTrue((zeroSize as CatalogV2ValidationResult.Invalid).reasons.any { it.contains("INVALID_SIZE_BYTES") })

        val negSize = CatalogV2ParserAndValidator.parseAndValidate(
            sampleJson("\"sha256\": \"$validSha\",", -5L)
        )
        assertTrue(negSize is CatalogV2ValidationResult.Invalid)
        assertTrue((negSize as CatalogV2ValidationResult.Invalid).reasons.any { it.contains("INVALID_SIZE_BYTES") })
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

    @Test
    fun `source anomalies age_range_years and null curriculumYear match real catalog v2`() {
        val parsed = (CatalogV2ParserAndValidator.parseAndValidate(loadBundledCatalog())
            as CatalogV2ValidationResult.Valid).catalog

        // curriculumYear must NEVER be fabricated from printYear.
        assertTrue(parsed.editions.all { it.curriculumYear == null })

        // Exactly 3 top-level source anomalies matched onto the real editions.
        assertEquals(3, parsed.sourceAnomalies.size)
        assertEquals(
            "inferred_part_1",
            parsed.editionMetadataById["book-33e55b8fc79463f3527a"]?.anomalyTreatment
        )
        assertEquals(
            "combined_full_copy",
            parsed.editionMetadataById["book-178ff7b802e41083df4a"]?.anomalyTreatment
        )
        assertEquals(
            "unsegmented_complete_with_part_1_only",
            parsed.editionMetadataById["book-89d1191a0ca49deb02bb"]?.anomalyTreatment
        )

        // Exactly 3 KG records carry age_range_years.
        val withAgeRange = parsed.editionMetadataById.filterValues { !it.ageRangeYears.isNullOrBlank() }
        assertEquals(3, withAgeRange.size)
        assertEquals("5-6", withAgeRange["book-071093209910df9b0987"]?.ageRangeYears)
        assertEquals("4-5", withAgeRange["book-2d008e7fd684f538c3ba"]?.ageRangeYears)
        assertEquals("3-4", withAgeRange["book-b01fcb07a8a073b35e76"]?.ageRangeYears)
    }

    @Test
    fun `real v1 subject rename aliases are registered in legacyMappings and collisions stay ambiguous`() {
        val parsed = (CatalogV2ParserAndValidator.parseAndValidate(loadBundledCatalog())
            as CatalogV2ValidationResult.Valid).catalog
        val byLegacyId = parsed.legacyMappings.associateBy { it.legacyBookId }

        // Check that aliases derived from real asset_subject_token / v1 renames exist.
        assertTrue(SubjectNormalizer.legacyTokenAliasesForSubject("cartography").contains("principlescartography"))
        assertTrue(SubjectNormalizer.legacyTokenAliasesForSubject("biology").contains("neighborhoods"))
        assertTrue(SubjectNormalizer.legacyTokenAliasesForSubject("math_exercises").contains("math"))
        assertTrue(SubjectNormalizer.legacyTokenAliasesForSubject("english_handwriting").contains("englishpupils"))

        val cartographyAliases = byLegacyId.values.filter { it.legacyBookId.contains("principlescartography") }
        assertTrue("Expected principlescartography alias in legacyMappings", cartographyAliases.isNotEmpty())
        cartographyAliases.forEach { mapping ->
            if (mapping.mappingStatus == "AMBIGUOUS") {
                assertNull(mapping.confirmedEditionId)
            } else {
                assertNotNull(mapping.confirmedEditionId)
            }
        }

        val ambiguousWithTarget = parsed.legacyMappings.filter {
            it.mappingStatus == "AMBIGUOUS" && it.confirmedEditionId != null
        }
        assertTrue("AMBIGUOUS mappings must never carry a confirmedEditionId", ambiguousWithTarget.isEmpty())
    }

    @Test
    fun `SubjectNormalizer localizes the 4 formerly hardcoded subjects in Arabic and English`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        com.magd.tanweer.util.AppLocaleManager.registerApplicationContext(context)
        val original = com.magd.tanweer.util.AppLocaleManager.getLanguage(context)
        try {
            com.magd.tanweer.util.AppLocaleManager.setLanguage(context, "ar")
            val arCartography = SubjectNormalizer.subjectMeta("cartography").second
            val arMathEx = SubjectNormalizer.subjectMeta("math_exercises").second
            val arEngHw = SubjectNormalizer.subjectMeta("english_handwriting").second
            val arEngHwWork = SubjectNormalizer.subjectMeta("english_handwriting_work").second

            com.magd.tanweer.util.AppLocaleManager.setLanguage(context, "en")
            val enCartography = SubjectNormalizer.subjectMeta("cartography").second
            val enMathEx = SubjectNormalizer.subjectMeta("math_exercises").second
            val enEngHw = SubjectNormalizer.subjectMeta("english_handwriting").second
            val enEngHwWork = SubjectNormalizer.subjectMeta("english_handwriting_work").second

            assertNotEquals(arCartography, enCartography)
            assertNotEquals(arMathEx, enMathEx)
            assertNotEquals(arEngHw, enEngHw)
            assertNotEquals(arEngHwWork, enEngHwWork)
            assertTrue(enCartography.any { ch -> ch in 'A'..'Z' || ch in 'a'..'z' })
            assertTrue(enMathEx.any { ch -> ch in 'A'..'Z' || ch in 'a'..'z' })
            assertTrue(enEngHw.any { ch -> ch in 'A'..'Z' || ch in 'a'..'z' })
            assertTrue(enEngHwWork.any { ch -> ch in 'A'..'Z' || ch in 'a'..'z' })
        } finally {
            com.magd.tanweer.util.AppLocaleManager.setLanguage(context, original)
        }
    }
}
