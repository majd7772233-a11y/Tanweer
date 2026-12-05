package com.magd.tanweer.data.simulations

import android.content.Context
import com.magd.tanweer.BuildConfig
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class SimulationInfo(
    val id: String,
    val slug: String,
    val category: String,
    val titleEn: String,
    val titleAr: String,
    val version: String,
    val htmlUrl: String,
    val thumbnailUrl: String,
    val htmlSizeBytes: Long,
    val htmlSha256: String
)

class SimulationRepository(context: Context) {
    private val root = File(context.applicationContext.filesDir, "simulations").apply { mkdirs() }
    private val catalogFile = File(root, "catalog.json")
    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
        .callTimeout(3, TimeUnit.MINUTES)
        .build()

    private val baseUrl by lazy { BuildConfig.SIMULATIONS_BASE_URL.trimEnd('/') }

    fun assetUrl(path: String): String {
        require(SimulationAssetPathPolicy.isAllowed(path)) {
            "Unsupported or unsafe simulations asset path"
        }
        val base = (baseUrl + "/").toHttpUrl()
        return requireNotNull(base.resolve(path.removePrefix("/"))) { "Invalid simulations asset URL" }.toString()
    }

    suspend fun loadCatalog(): List<SimulationInfo> = withContext(Dispatchers.IO) {
        try {
            val request = Request.Builder().url(assetUrl("/catalog.json")).get().build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) throw IOException("Catalog request failed: HTTP " + response.code)
                val body = response.body ?: throw IOException("Catalog response is empty")
                val bytes = body.bytes()
                if (bytes.size > 5 * 1024 * 1024) throw IOException("Catalog is unexpectedly large")
                val parsed = parseCatalog(String(bytes, Charsets.UTF_8))
                val temporary = File(root, "catalog.json.part")
                temporary.writeBytes(bytes)
                if (catalogFile.exists() && !catalogFile.delete()) {
                    temporary.delete()
                    throw IOException("Could not replace cached catalog")
                }
                if (!temporary.renameTo(catalogFile)) throw IOException("Could not save catalog cache")
                parsed
            }
        } catch (error: Exception) {
            if (!catalogFile.isFile) throw error
            try {
                parseCatalog(catalogFile.readText(Charsets.UTF_8))
            } catch (cacheError: Exception) {
                cacheError.addSuppressed(error)
                throw cacheError
            }
        }
    }

    private fun parseCatalog(raw: String): List<SimulationInfo> {
        val document = JSONObject(raw)
        require(document.optInt("schemaVersion") == 1) { "Unsupported catalog schema" }
        val source = document.optJSONArray("simulations")
            ?: throw IOException("Catalog does not contain simulations")
        require(source.length() in 1..1000) { "Catalog simulation count is invalid" }
        return buildList(source.length()) {
            for (index in 0 until source.length()) {
                val item = source.getJSONObject(index)
                val id = item.getString("id")
                val slug = item.getString("slug")
                val category = item.getString("category")
                require(
                    SimulationAssetPathPolicy.isSafeIdentifier(id) &&
                        SimulationAssetPathPolicy.isSafeIdentifier(slug) &&
                        SimulationAssetPathPolicy.isSafeIdentifier(category)
                ) {
                    "Catalog contains an unsafe simulation identifier"
                }
                val htmlUrl = item.getString("htmlUrl")
                val thumbnailUrl = item.optString("thumbnailUrl")
                val hash = item.getString("htmlSha256").lowercase(Locale.ROOT)
                val size = item.getLong("htmlSizeBytes")
                require(hash.matches(SHA256)) { "Catalog contains an invalid file checksum" }
                require(size in 1..MAX_SIMULATION_BYTES) { "Catalog contains an invalid simulation size" }
                assetUrl(htmlUrl)
                if (thumbnailUrl.isNotBlank()) assetUrl(thumbnailUrl)
                add(
                    SimulationInfo(
                        id = id,
                        slug = slug,
                        category = category,
                        titleEn = item.optString("titleEn", id),
                        titleAr = item.optString("titleAr", item.optString("titleEn", id)),
                        version = item.optString("version"),
                        htmlUrl = htmlUrl,
                        thumbnailUrl = thumbnailUrl,
                        htmlSizeBytes = size,
                        htmlSha256 = hash
                    )
                )
            }
        }
    }

    fun getDownloadedFile(simulation: SimulationInfo): File? {
        val file = simulationFile(simulation)
        val checksum = File(file.parentFile, "index.html.sha256")
        if (!file.isFile || file.length() != simulation.htmlSizeBytes || !checksum.isFile) return null
        return file.takeIf {
            runCatching { checksum.readText(Charsets.US_ASCII).trim() }.getOrNull() == simulation.htmlSha256
        }
    }

    fun isDownloaded(simulation: SimulationInfo): Boolean = getDownloadedFile(simulation) != null

    suspend fun readDownloadedHtml(simulation: SimulationInfo): String? = withContext(Dispatchers.IO) {
        getDownloadedFile(simulation)?.readText(Charsets.UTF_8)
    }

    suspend fun download(simulation: SimulationInfo): File = withContext(Dispatchers.IO) {
        getDownloadedFile(simulation)?.let { return@withContext it }
        val target = simulationFile(simulation)
        val directory = target.parentFile ?: throw IOException("Invalid simulation storage path")
        if (!directory.exists() && !directory.mkdirs()) throw IOException("Cannot create simulation storage")
        val partial = File(directory, "index.html.part")
        val checksumPartial = File(directory, "index.html.sha256.part")
        val request = Request.Builder().url(assetUrl(simulation.htmlUrl)).get().build()
        try {
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) throw IOException("Simulation download failed: HTTP " + response.code)
                val body = response.body ?: throw IOException("Simulation response is empty")
                val contentLength = body.contentLength()
                if (contentLength > MAX_SIMULATION_BYTES ||
                    (contentLength >= 0 && contentLength != simulation.htmlSizeBytes)
                ) throw IOException("Simulation size does not match the catalog")
                val digest = MessageDigest.getInstance("SHA-256")
                var written = 0L
                body.byteStream().use { input ->
                    FileOutputStream(partial).use { output ->
                        val buffer = ByteArray(DEFAULT_BUFFER_SIZE * 8)
                        while (true) {
                            val read = input.read(buffer)
                            if (read < 0) break
                            written += read
                            if (written > simulation.htmlSizeBytes || written > MAX_SIMULATION_BYTES) {
                                throw IOException("Simulation exceeded its expected size")
                            }
                            digest.update(buffer, 0, read)
                            output.write(buffer, 0, read)
                        }
                        output.fd.sync()
                    }
                }
                val actualHash = digest.digest().joinToString("") { "%02x".format(it) }
                if (written != simulation.htmlSizeBytes || actualHash != simulation.htmlSha256) {
                    throw IOException("Simulation integrity check failed")
                }
                checksumPartial.writeText(actualHash, Charsets.US_ASCII)
            }
            val backup = File(directory, "index.html.previous")
            if (target.exists() && !target.renameTo(backup)) throw IOException("Cannot preserve the previous simulation")
            if (!partial.renameTo(target)) {
                if (backup.exists()) backup.renameTo(target)
                throw IOException("Cannot finalize the downloaded simulation")
            }
            val checksum = File(directory, "index.html.sha256")
            if (checksum.exists()) checksum.delete()
            if (!checksumPartial.renameTo(checksum)) {
                target.delete()
                if (backup.exists()) backup.renameTo(target)
                throw IOException("Cannot finalize simulation integrity metadata")
            }
            backup.delete()
            target
        } catch (error: Exception) {
            partial.delete()
            checksumPartial.delete()
            throw error
        }
    }

    fun deleteDownloaded(simulation: SimulationInfo): Boolean {
        val file = simulationFile(simulation)
        val checksum = File(file.parentFile, "index.html.sha256")
        val partial = File(file.parentFile, "index.html.part")
        val checksumPartial = File(file.parentFile, "index.html.sha256.part")
        val existed = file.exists() || checksum.exists()
        val removed = listOf(file, checksum, partial, checksumPartial).all { !it.exists() || it.delete() }
        return removed && existed
    }

    fun getDownloadedBytes(): Long =
        root.walkTopDown().filter { it.isFile && it.name == "index.html" }.sumOf { it.length() }

    private fun simulationFile(simulation: SimulationInfo): File {
        require(
            SimulationAssetPathPolicy.isSafeIdentifier(simulation.id) &&
                SimulationAssetPathPolicy.isSafeIdentifier(simulation.slug) &&
                SimulationAssetPathPolicy.isSafeIdentifier(simulation.category)
        ) { "Unsafe simulation identifier" }
        return File(File(File(root, simulation.category), simulation.slug), "index.html")
    }

    companion object {
        private const val MAX_SIMULATION_BYTES = 25L * 1024L * 1024L
        private val SHA256 = Regex("^[0-9a-f]{64}$")
    }
}
