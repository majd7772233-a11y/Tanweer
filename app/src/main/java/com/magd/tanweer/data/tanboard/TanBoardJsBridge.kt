package com.magd.tanweer.data.tanboard

import android.webkit.JavascriptInterface
import org.json.JSONObject

/**
 * Restricted JavaScript bridge exposed to the trusted local TanBoard origin as `window.TanBoardHost`.
 *
 * SECURITY:
 * - Never exposes session tokens, refresh tokens, passwords, or API keys to JavaScript.
 * - Strictly validates all paths, JSON payloads, snapshot byte limits (512 KiB unified),
 *   and external room codes before acting.
 * - All callbacks to UI/repository are delegated via explicit narrow lambdas.
 */
class TanBoardJsBridge(
    private val resourceManager: TanBoardResourceManager,
    private val sessionContextProvider: () -> TanBoardHostContext,
    private val onSaveBoardStateAsync: (requestId: String, boardId: String, snapshotJson: String) -> Boolean,
    private val onSaveSkipped: (requestId: String, reason: String) -> Unit = { _, _ -> },
    private val onLoadBoardState: (boardId: String) -> String,
    private val onOpenResourceSettings: () -> Unit,
    private val onRequestShareBoard: (boardId: String) -> Unit,
    private val onShareRoomCreatedCallback: (roomCode: String, canonicalShareUrl: String) -> Unit = { _, _ -> },
    private val onRequestPackDownload: (packId: String?) -> String = { _ -> "" },
    private val onSaveOversizedLocalAsync: ((requestId: String, boardId: String, snapshotJson: String) -> Boolean)? = null,
    private val onBoardLoadAck: (requestId: String, boardId: String, ok: Boolean, error: String) -> Unit = { _, _, _, _ -> }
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
            .put("maxSnapshotBytes", MAX_SNAPSHOT_BYTES)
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
        return onRequestPackDownload(packId)
    }

    @JavascriptInterface
    fun getResourceUrl(relativePath: String?): String {
        val normalized = TanBoardPathPolicy.normalizeRelativePath(relativePath) ?: return ""
        return if (resourceManager.resolveVerifiedInstalledFile(normalized) != null) {
            TanBoardPathPolicy.buildLocalBoardUrl(normalized).orEmpty()
        } else {
            ""
        }
    }

    @JavascriptInterface
    fun classifyResourceStatus(relativePath: String?): String =
        resourceManager.classifyResourceStatus(relativePath.orEmpty())

    // ---- Tanweer integrated whiteboard bridge ----

    @JavascriptInterface
    fun isOnline(): Boolean = resourceManager.isOnline()

    @JavascriptInterface
    fun getSessionContext(): String = sessionContextProvider().toSafeJson()

    /**
     * Ack-based asynchronous save entry point. Returns true ONLY if the save request was
     * validated (non-empty and <= 512 KiB) and accepted into the durable save coordinator;
     * final commit confirmation is dispatched back via `window.TanBoardBridge.onSaveAck(...)`.
     */
    @JavascriptInterface
    fun saveBoardStateAsync(requestId: String?, boardId: String?, snapshotJson: String?): Boolean {
        val cleanReqId = requestId?.trim().takeUnless { it.isNullOrBlank() } ?: return false
        val cleanId = boardId?.trim().orEmpty()
        if (snapshotJson.isNullOrBlank()) {
            onSaveSkipped(cleanReqId, "EMPTY_SNAPSHOT")
            return false
        }
        if (snapshotJson.toByteArray(Charsets.UTF_8).size > MAX_SNAPSHOT_BYTES) {
            onSaveSkipped(cleanReqId, "PAYLOAD_TOO_LARGE")
            return false
        }
        return runCatching { onSaveBoardStateAsync(cleanReqId, cleanId, snapshotJson) }.getOrDefault(false)
    }

    /**
     * Local-only compressed save path for heavily decorated boards (> 512 KiB raw UTF-8,
     * up to [TanBoardPathPolicy.MAX_LOCAL_RAW_SNAPSHOT_BYTES]) so drawings are preserved
     * locally in Room without silent loss while keeping cloud sync capped at 512 KiB.
     */
    @JavascriptInterface
    fun saveOversizedBoardStateAsync(requestId: String?, boardId: String?, snapshotJson: String?): Boolean {
        val cleanReqId = requestId?.trim().takeUnless { it.isNullOrBlank() } ?: return false
        val cleanId = boardId?.trim().orEmpty()
        if (snapshotJson.isNullOrBlank()) {
            onSaveSkipped(cleanReqId, "EMPTY_SNAPSHOT")
            return false
        }
        if (snapshotJson.toByteArray(Charsets.UTF_8).size > TanBoardPathPolicy.MAX_LOCAL_RAW_SNAPSHOT_BYTES) {
            onSaveSkipped(cleanReqId, "PAYLOAD_TOO_LARGE")
            return false
        }
        val handler = onSaveOversizedLocalAsync
        if (handler == null) {
            onSaveSkipped(cleanReqId, "PAYLOAD_TOO_LARGE")
            return false
        }
        return runCatching { handler(cleanReqId, cleanId, snapshotJson) }.getOrDefault(false)
    }

    @JavascriptInterface
    fun reportSaveSkipped(requestId: String?, reason: String?) {
        val cleanReqId = requestId?.trim().orEmpty()
        if (cleanReqId.isNotEmpty()) {
            onSaveSkipped(cleanReqId, reason?.trim().orEmpty().ifEmpty { "SKIPPED" })
        }
    }

    /**
     * Legacy boolean entrypoint retained for compatibility; delegates to the ack-based queue
     * and validates the unified 512 KiB limit strictly.
     */
    @JavascriptInterface
    fun saveBoardState(boardId: String?, snapshotJson: String?): Boolean {
        val syntheticReqId = "sync-${System.nanoTime()}"
        return saveBoardStateAsync(syntheticReqId, boardId, snapshotJson)
    }

    @JavascriptInterface
    fun loadBoardState(boardId: String?): String {
        val cleanId = boardId?.trim().orEmpty()
        return runCatching { onLoadBoardState(cleanId) }.getOrDefault("")
    }

    @JavascriptInterface
    fun onBoardLoadAck(requestId: String?, boardId: String?, ok: Boolean, error: String?) {
        val cleanReqId = requestId?.trim().orEmpty()
        if (cleanReqId.isEmpty()) return
        onBoardLoadAck(cleanReqId, boardId?.trim().orEmpty(), ok, error?.trim().orEmpty())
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
        onRequestPackDownload(packId?.trim()?.takeIf { it.isNotBlank() })

    @JavascriptInterface
    fun requestShareBoard(boardId: String?): Boolean {
        onRequestShareBoard(boardId?.trim().orEmpty())
        return true
    }

    /**
     * Auto-captures the room code generated by the board for the official
     * `spahboard-meeting.ninjascribe.workers.dev` sharing service.
     */
    @JavascriptInterface
    fun onShareRoomCreated(roomCode: String?, shareUrl: String?): Boolean {
        val cleanCode = TanBoardPathPolicy.extractExternalRoomCode(roomCode, shareUrl) ?: return false
        val canonicalUrl = TanBoardPathPolicy.buildCanonicalShareUrl(cleanCode) ?: return false
        onShareRoomCreatedCallback(cleanCode, canonicalUrl)
        return true
    }

    companion object {
        const val INTERFACE_NAME = "TanBoardHost"
        const val MAX_SNAPSHOT_BYTES = TanBoardPathPolicy.MAX_SNAPSHOT_BYTES
    }
}
