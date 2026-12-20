# TanBoard Code

This folder mirrors the intended Tanweer asset location. Copy the contents of `app/src/main/assets/board/` into the already-existing `app/src/main/assets/board/` directory in Tanweer.

- `index.html` and `share.html` are the web entry points.
- `src/tanboard-resource-config.json` points to the published resource pack.
- `src/tanboard-resource-client.js` is loaded before `src/main.js` and calls the native bridge described in `RESOURCE-INTEGRATION.md`.
- `RESOURCE-INTEGRATION.md` documents the Android bridge and private resource-serving contract.

The Android downloader and WebView private-storage mapping are not part of this web-code folder; wire them in Tanweer using the documented bridge. No files in the Tanweer application project were changed.

AI code and behavior were deliberately left as-is. AI removal remains the user's task, as requested.
