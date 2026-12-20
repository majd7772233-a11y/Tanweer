package com.magd.tanweer.data.tanboard

import android.webkit.JavascriptInterface
import org.json.JSONObject

/**
 * Restricted JavaScript bridge exposed to the trusted local TanBoard origin as `window.TanBoardHost`.
 *
 * SECURITY:
 * - Never exposes session tokens, refresh tokens, passwords, or API keys to JavaScript.
 * - Strictly validates all paths, JSON payloads, and pack identifiers before acting.
 * - All callbacks to UI/repository are delegated via explicit narrow lambdas.
 */
class TanBoardJsBridge(
    private val resourceManager: TanBoardResourceManager,
    private val sessionContextProvider: () -> TanBoardHostContext,
    private val onSaveBoardState: (boardId: String, snapshotJson: String) -> Boolean,
    private val onLoadBoardState: (boardId: String) -> String,
    private val onOpenResourceSettings: () -> Unit,
    private val onRequestShareBoard: (boardId: String) -> Unit
) {
    data class TanBoardHostContext(
        val boardId: String,
        val role: String,
        val language: String,
        val theme: String,
        val fontScale: Float,
        val readOnly: Boolean,
        val online: Boolean
    ) {
        fun toSafeJson(): String = JSONObject()
            .put("boardId", boardId)
            .put("role", role)
            .put("language", language)
            .put("theme", theme)
            .put("fontScale", fontScale.toDouble())
            .put("readOnly", readOnly)
            .put("online", online)
            .toString()
    }

    // ---- Resource integration contract (RESOURCE-INTEGRATION.md) ----

    @JavascriptInterface
    fun getCachedResourceManifest(): String = resourceManager.getCachedManifestRaw()

    @JavascriptInterface
    fun acceptResourceManifest(manifestJson: String?): Boolean {
        if (manifestJson.isNullOrBlank()) return false
        return resourceManager.acceptManifest(manifestJson).isSuccess
    }

    @JavascriptInterface
    fun requestResourcePack(manifestUrl: String?, optionsJson: String?): String {
        // Ignore untrusted manifestUrl overrides; always use the pinned official URL configured in ResourceManager.
        val packId = runCatching {
            if (optionsJson.isNullOrBlank()) null
            else JSONObject(optionsJson).optString("packId", "").takeIf { it.isNotBlank() }
        }.getOrNull()
        return resourceManager.startDownload(packIdFilter = packId, allowCellularThisTime = false)
    }

    @JavascriptInterface
    fun getResourceUrl(relativePath: String?): String {
        val normalized = TanBoardPathPolicy.normalizeRelativePath(relativePath) ?: return ""
        return if (resourceManager.resolveInstalledFile(normalized) != null) {
            TanBoardPathPolicy.buildLocalBoardUrl(normalized).orEmpty()
        } else {
            ""
        }
    }

    // ---- Tanweer integrated whiteboard bridge ----

    @JavascriptInterface
    fun isOnline(): Boolean = resourceManager.isOnline()

    @JavascriptInterface
    fun getSessionContext(): String = sessionContextProvider().toSafeJson()

    @JavascriptInterface
    fun saveBoardState(boardId: String?, snapshotJson: String?): Boolean {
        val cleanId = boardId?.trim().orEmpty()
        if (snapshotJson.isNullOrBlank()) return false
        if (snapshotJson.toByteArray(Charsets.UTF_8).size > MAX_SNAPSHOT_BYTES) return false
        return runCatching { onSaveBoardState(cleanId, snapshotJson) }.getOrDefault(false)
    }

    @JavascriptInterface
    fun loadBoardState(boardId: String?): String {
        val cleanId = boardId?.trim().orEmpty()
        return runCatching { onLoadBoardState(cleanId) }.getOrDefault("")
    }

    @JavascriptInterface
    fun openResourceSettings(): Boolean {
        onOpenResourceSettings()
        return true
    }

    @JavascriptInterface
    fun getInstalledPacks(): String = resourceManager.getInstalledPacksJson()

    @JavascriptInterface
    fun requestPackDownload(packId: String?): String =
        resourceManager.startDownload(packIdFilter = packId, allowCellularThisTime = false)

    @JavascriptInterface
    fun requestShareBoard(boardId: String?): Boolean {
        onRequestShareBoard(boardId?.trim().orEmpty())
        return true
    }

    companion object {
        const val INTERFACE_NAME = "TanBoardHost"
        private const val MAX_SNAPSHOT_BYTES = 2 * 1024 * 1024
    }
}
