package com.magd.tanweer.data.model

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Lightweight sidecar persistence + in-memory cache for catalog.v2.json metadata
 * (`curriculumName`, `source_anomalies`, `age_range_years`, `volume_kind`, `contains_parts`,
 * `source_note`, `part_detection_note`, `print_year`) without requiring a Room schema bump.
 */
object CatalogV2MetadataStore {
    private const val FILE_NAME = "catalog_v2_metadata_cache.json"

    data class SnapshotMetadata(
        val snapshotId: String,
        val curriculumId: String,
        val curriculumName: String,
        val editionLabelsByYear: Map<Int, String> = emptyMap(),
        val sourceAnomalies: List<CatalogV2SourceAnomaly> = emptyList(),
        val editionMetadataById: Map<String, CatalogV2EditionMetadata> = emptyMap()
    )

    private val memoryBySnapshot = ConcurrentHashMap<String, SnapshotMetadata>()
    @Volatile
    private var latestSnapshotId: String? = null

    fun put(parsed: ParsedCatalogV2, context: Context? = null) {
        val meta = SnapshotMetadata(
            snapshotId = parsed.snapshot.snapshotId,
            curriculumId = parsed.curriculumId,
            curriculumName = parsed.curriculumName,
            editionLabelsByYear = parsed.editionLabelsByYear,
            sourceAnomalies = parsed.sourceAnomalies,
            editionMetadataById = parsed.editionMetadataById
        )
        memoryBySnapshot[meta.snapshotId] = meta
        latestSnapshotId = meta.snapshotId
        if (context != null) {
            runCatching { persistToDisk(context, meta) }
        }
    }

    fun getForSnapshot(snapshotId: String?, context: Context? = null): SnapshotMetadata? {
        val requestedId = snapshotId?.trim()?.takeIf { it.isNotEmpty() }
        if (requestedId != null) {
            memoryBySnapshot[requestedId]?.let { return it }
            if (context != null) {
                val loaded = runCatching { loadFromDisk(context) }.getOrNull()
                if (loaded != null) {
                    memoryBySnapshot[loaded.snapshotId] = loaded
                    if (latestSnapshotId == null) {
                        latestSnapshotId = loaded.snapshotId
                    }
                    if (loaded.snapshotId == requestedId) {
                        return loaded
                    }
                }
                // Lazy hydrate from bundled catalog.v2.json ONLY when it matches the requested snapshotId.
                // Never overwrite a valid disk cache for a different snapshot.
                val hydrated = hydrateBundledCatalog(context)
                if (hydrated != null) {
                    val hydratedId = hydrated.snapshot.snapshotId
                    if (hydratedId == requestedId) {
                        val meta = toSnapshotMetadata(hydrated)
                        memoryBySnapshot[hydratedId] = meta
                        if (loaded == null) {
                            latestSnapshotId = hydratedId
                            runCatching { persistToDisk(context, meta) }
                        }
                        return meta
                    }
                }
            }
            return null
        }

        // Blank/null snapshotId: return latest known metadata or load disk/bundled without guessing a mismatched ID.
        latestSnapshotId?.let { id -> memoryBySnapshot[id]?.let { return it } }
        if (context != null) {
            val loaded = runCatching { loadFromDisk(context) }.getOrNull()
            if (loaded != null) {
                memoryBySnapshot[loaded.snapshotId] = loaded
                latestSnapshotId = loaded.snapshotId
                return loaded
            }
            val hydrated = hydrateBundledCatalog(context)
            if (hydrated != null) {
                put(hydrated, context)
                return memoryBySnapshot[hydrated.snapshot.snapshotId]
            }
        }
        return null
    }

    private fun toSnapshotMetadata(parsed: ParsedCatalogV2): SnapshotMetadata = SnapshotMetadata(
        snapshotId = parsed.snapshot.snapshotId,
        curriculumId = parsed.curriculumId,
        curriculumName = parsed.curriculumName,
        editionLabelsByYear = parsed.editionLabelsByYear,
        sourceAnomalies = parsed.sourceAnomalies,
        editionMetadataById = parsed.editionMetadataById
    )

    private fun hydrateBundledCatalog(context: Context): ParsedCatalogV2? = runCatching {
        val raw = context.assets.open(CatalogV2ParserAndValidator.BUNDLED_CATALOG_ASSET_PATH)
            .bufferedReader(Charsets.UTF_8)
            .use { it.readText() }
        (CatalogV2ParserAndValidator.parseAndValidate(raw) as? CatalogV2ValidationResult.Valid)?.catalog
    }.getOrNull()

    fun getEditionMetadata(editionId: String, snapshotId: String?, context: Context? = null): CatalogV2EditionMetadata? =
        getForSnapshot(snapshotId, context)?.editionMetadataById?.get(editionId)

    fun clearForTesting() {
        memoryBySnapshot.clear()
        latestSnapshotId = null
    }

    private fun persistToDisk(context: Context, meta: SnapshotMetadata) {
        val root = JSONObject().apply {
            put("snapshotId", meta.snapshotId)
            put("curriculumId", meta.curriculumId)
            put("curriculumName", meta.curriculumName)
            put("editionLabelsByYear", JSONObject().apply {
                meta.editionLabelsByYear.forEach { (yr, label) -> put(yr.toString(), label) }
            })
            put("sourceAnomalies", JSONArray().apply {
                meta.sourceAnomalies.forEach { a ->
                    put(
                        JSONObject().apply {
                            put("sourcePath", a.sourcePath)
                            put("grade", a.grade)
                            put("subject", a.subject)
                            put("treatment", a.treatment)
                            put("reason", a.reason)
                        }
                    )
                }
            })
            put("editionMetadataById", JSONObject().apply {
                meta.editionMetadataById.forEach { (edId, m) ->
                    put(
                        edId,
                        JSONObject().apply {
                            put("curriculumId", m.curriculumId)
                            put("curriculumName", m.curriculumName)
                            if (m.volumeKind != null) put("volumeKind", m.volumeKind)
                            if (m.containsParts.isNotEmpty()) put("containsParts", JSONArray(m.containsParts))
                            if (m.ageRangeYears != null) put("ageRangeYears", m.ageRangeYears)
                            if (m.sourceNote != null) put("sourceNote", m.sourceNote)
                            if (m.partDetectionNote != null) put("partDetectionNote", m.partDetectionNote)
                            if (m.anomalyTreatment != null) put("anomalyTreatment", m.anomalyTreatment)
                            if (m.printYear != null) put("printYear", m.printYear)
                        }
                    )
                }
            })
        }
        val target = File(context.filesDir, FILE_NAME)
        val tmp = File(context.filesDir, "$FILE_NAME.tmp")
        tmp.writeText(root.toString(), Charsets.UTF_8)
        if (!tmp.renameTo(target)) {
            target.writeText(root.toString(), Charsets.UTF_8)
            tmp.delete()
        }
    }

    private fun loadFromDisk(context: Context): SnapshotMetadata? {
        val file = File(context.filesDir, FILE_NAME)
        if (!file.exists()) return null
        val root = JSONObject(file.readText(Charsets.UTF_8))
        val snapshotId = root.optString("snapshotId", "").takeIf { it.isNotBlank() } ?: return null
        val curriculumId = root.optString("curriculumId", "yemen-national-curriculum")
        val curriculumName = root.optString("curriculumName", "المنهج اليمني")

        val labels = LinkedHashMap<Int, String>()
        root.optJSONObject("editionLabelsByYear")?.let { obj ->
            val keys = obj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                k.toIntOrNull()?.let { yr -> labels[yr] = obj.optString(k, "") }
            }
        }

        val anomalies = mutableListOf<CatalogV2SourceAnomaly>()
        root.optJSONArray("sourceAnomalies")?.let { arr ->
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                anomalies.add(
                    CatalogV2SourceAnomaly(
                        sourcePath = obj.optString("sourcePath", ""),
                        grade = obj.optInt("grade", -1),
                        subject = obj.optString("subject", ""),
                        treatment = obj.optString("treatment", ""),
                        reason = obj.optString("reason", "")
                    )
                )
            }
        }

        val byId = LinkedHashMap<String, CatalogV2EditionMetadata>()
        root.optJSONObject("editionMetadataById")?.let { obj ->
            val keys = obj.keys()
            while (keys.hasNext()) {
                val edId = keys.next()
                val m = obj.optJSONObject(edId) ?: continue
                val parts = mutableListOf<Int>()
                m.optJSONArray("containsParts")?.let { arr ->
                    for (i in 0 until arr.length()) {
                        val v = arr.optInt(i, -1)
                        if (v > 0) parts.add(v)
                    }
                }
                byId[edId] = CatalogV2EditionMetadata(
                    curriculumId = m.optString("curriculumId", curriculumId),
                    curriculumName = m.optString("curriculumName", curriculumName),
                    volumeKind = m.optString("volumeKind", "").takeIf { it.isNotBlank() },
                    containsParts = parts,
                    ageRangeYears = m.optString("ageRangeYears", "").takeIf { it.isNotBlank() },
                    sourceNote = m.optString("sourceNote", "").takeIf { it.isNotBlank() },
                    partDetectionNote = m.optString("partDetectionNote", "").takeIf { it.isNotBlank() },
                    anomalyTreatment = m.optString("anomalyTreatment", "").takeIf { it.isNotBlank() },
                    printYear = if (m.has("printYear")) m.optInt("printYear", 0).takeIf { it > 0 } else null
                )
            }
        }
        return SnapshotMetadata(
            snapshotId = snapshotId,
            curriculumId = curriculumId,
            curriculumName = curriculumName,
            editionLabelsByYear = labels,
            sourceAnomalies = anomalies,
            editionMetadataById = byId
        )
    }
}
