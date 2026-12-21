# TanBoard (Integrated Whiteboard for Tanweer)

This folder (`app/src/main/assets/board/`) contains the web UI of **TanBoard**, integrated directly inside the **Tanweer** Android application.

## Architecture Summary

- **Local Runtime (`WebView` over HTTPS)**: Loaded at `https://appassets.androidplatform.net/assets/board/index.html` via `TanBoardAssetInterceptor` (no `file://` URLs).
- **Official External Sharing Service**: Live classroom room sharing intentionally uses `https://spahboard-meeting.ninjascribe.workers.dev` (`/share.html?room=<CODE>`, which redirects HTTP 307 to `/share?room=<CODE>`), bridged through **TanBoardMeetingGateway** on the Tanweer backend (`server/src/services/tanboardMeetingGateway.ts`).
- **Gateway Registration & 1-Tap Student Join**: When a teacher creates a share room, `src/tanboard-bridge-adapter.js` captures the room code via `window.TanBoardHost.onShareRoomCreated(roomCode, shareUrl)`. Tanweer verifies the teacher's active assignment and group membership server-side, stores server-derived teacher/group names, and lists active rooms to authorized students for **1-tap join without manually entering a room code**.
- **AI & Legacy Local Firebase Removal**: Gemini/AI tools, Pixabay background search, `api-proxy.js`, and legacy local Firebase SDK/config (`sapah-board-95e6d`) have been removed from the local TanBoard bundle. See `RESOURCE-INTEGRATION.md` for full bridge, persistence, size limit, and external-service limitation details.
- **License Audit**: See `LICENSES-AUDIT.md` for verified bundled licenses vs assets requiring owner confirmation.
- **Bridge & Resources**: `src/tanboard-resource-client.js` and `src/tanboard-bridge-adapter.js` load before `src/main.js`. Optional resource packs download persistently via `WorkManager` (`TanBoardResourceWorker`).
