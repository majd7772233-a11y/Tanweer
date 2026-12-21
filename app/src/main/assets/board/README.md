# TanBoard (Integrated Whiteboard for Tanweer)

This folder (`app/src/main/assets/board/`) contains the web UI of **TanBoard**, integrated directly inside the **Tanweer** Android application.

## Architecture Summary

- **Local Runtime (`WebView` over HTTPS)**: Loaded at `https://appassets.androidplatform.net/assets/board/index.html` via `TanBoardAssetInterceptor` (no `file://` URLs). The privileged `window.TanBoardHost` JS bridge is strictly bound to this local origin.
- **Official External Sharing Service (Isolated Secondary WebView)**: Live classroom room sharing intentionally uses `https://spahboard-meeting.ninjascribe.workers.dev` (`/share.html?room=<CODE>` → HTTP 307 → `/share?room=<CODE>`), unchanged, opened inside a dedicated `TanBoardExternalRoomWebView` with **NO `addJavascriptInterface`**, strict HTTPS/host/path allowlist, and no fake local fallback or fake sharing-mode controls (Spahboard UI is the sole authority for sharing modes).
- **Gateway Registration & 1-Tap Student Join**: Native Share saves via `requestId`, calls `window.TanBoardBridge.startOfficialShare()`, auto-captures `roomCode` + `shareUrl` via `window.TanBoardHost.onShareRoomCreated(roomCode, shareUrl)`, and registers via `POST /api/v1/tanboard/gateway/register`. Failed registration keeps the same `roomCode` for retry. Authorized group members see active rooms via `GET /api/v1/tanboard/rooms/active` and join in 1 tap.
- **Ack-Based Persistence (`requestId`)**: `TanBoardSaveCoordinator` pre-registers each `requestId` before dispatching JS, guards against duplicate `requestId`s via `putIfAbsent`, awaits specific requests via `awaitSaveRequest`, and reports local Room commit independently from optional cloud sync errors.
- **WorkManager-Only Resources & SHA-256 Verification**: `TanBoardResourceWorker` is the sole download path (no parallel UI downloads). Progress streams via `setProgressAsync` / `WorkInfo`, cancellation uses `cancelAllWorkByTag`, pause cancels work while preserving `.part`/staging files for HTTP Range resume, and installed/required files are verified by existence, size, and SHA-256.
- **AI & Legacy Local Cleanup**: Gemini/AI tools, `api-proxy.js`, Pixabay/Unsplash stock photo search, and legacy local Firebase SDK/config stubs (`getFirebaseDb`, `firebaseDb`, `_tbNoopDb`, `firebase.initializeApp`, etc.) have been removed from the local TanBoard bundle. The external Spahboard provider remains untouched.
- **Legacy Ops Table**: `tanboard_ops` / `POST /sessions/:id/ops` remain solely for optional audit/legacy compatibility with zero dual-write alongside Spahboard live rooms.
- **License Audit**: Full third-party asset license audit is explicitly **deferred** by the project owner; see `LICENSES-AUDIT.md` for current notes.
- **Bridge & Resources**: `src/tanboard-resource-client.js` and `src/tanboard-bridge-adapter.js` load before `src/main.js`. See `RESOURCE-INTEGRATION.md` for complete technical details.
