# Phase 6.8 — Group chat voice notes

**Status:** Implemented and locally verified as part of the complete Phase 6 package. No Staging D1 apply or Worker deployment was performed in this verification run.

## User behavior

- A microphone action in the group composer requests `RECORD_AUDIO` at runtime only when the user chooses to record. The app does not request microphone access on screen entry.
- Recording uses AAC in an MPEG-4/M4A container. The user can stop and preview playback, cancel/discard, or explicitly send the recording.
- Recording is capped at 120 seconds and 1,800,000 bytes. The minimum accepted duration is one second. The composer prevents starting another recording while an attachment upload is active.
- Voice notes appear as an in-app player. Playback downloads the attachment through the existing authorized group-attachment endpoint and uses Android `MediaPlayer`; it does not hand audio to an unrelated external viewer.
- Temporary downloaded playback files are deleted when their player/file leaves composition. The recorder's working/preview files are cleaned on discard or composable disposal.
- Arabic and English strings describe microphone permission, record/stop/cancel/preview/send, playback, download, and failure/size states.

## Server-side media validation

- `audio/mp4` is added to the existing group attachment MIME allowlist; the common group attachment size cap remains 1,800,000 bytes.
- The server does not trust the multipart MIME or declared duration by itself. `inspectGroupChatM4a()` parses the ISO-BMFF box structure, checks a supported M4A/M4B or standard ISO brand, reads the `moov/mvhd` timescale/duration, and inspects `trak/mdia/hdlr` handlers.
- The container must have a sound track and must not contain a video track. A malformed/truncated MP4, no audio track, video-backed MP4, duration outside 1–120 seconds, missing duration field, nonnumeric duration, or client/server duration difference greater than two seconds is rejected before persistence.
- The database stores the duration parsed from the media container, not the caller's duration. A reused attachment nonce must match the stored checksum and canonical duration.
- The attachment API response and real-time broadcast include `attachmentDurationMs`, and the Android message model maps it into Room.

## Storage and local cache

- `0050_group_chat_voice_notes.sql` adds nullable `duration_ms` to `group_chat_attachments` with a 1,000–120,000 ms constraint. Existing image/PDF attachment rows remain valid with `NULL` duration.
- Room migration `29 -> 30` adds `attachmentDurationMs` to cached chat messages and `durationMs` to the account-scoped attachment outbox.
- The pending-upload outbox retains the original nonce, bytes, declared MIME, and duration across retries. The client validates the container brand and duration bounds before queueing; the server independently performs the authoritative full structural validation.

## Verification record — 2026-12-04

- Server tests include structurally generated MP4/M4A fixtures for valid AAC audio, generic Android ISO brands, malformed data, audio/video track distinction, max duration, valid upload persistence, missing/forged/mismatched duration, and video-backed rejection.
- `npm run types`: PASS; full server suite: 64 files / 505 tests passed, 0 failed. The picomatch ReDoS subprocess regression also passed independently (4/4 tests; crafted-input test completed in 158 ms); its 2-second timeout was not changed.
- SQLite migration replay covers migration 0050. Room v1-to-v30 migration verifies both duration fields and preserves account-scoped outbox rows.
- Android: 97 XML reports / 424 unit tests / 0 failures / 0 errors / 0 skipped; `:app:assembleStagingDebug`: PASS. APK: `app/build/outputs/apk/staging/debug/app-staging-debug.apk`, 35,103,783 bytes, SHA-256 `BBCC7F66EADAB0A1AF6F5C919170EADA46B811F019203E9EABEFF3E177F5BED3`.
- SQLite replay: all 48 migrations through 0050 passed with foreign keys enabled. Worker wrangler deploy --dry-run --env staging: PASS, with no publication.

## Limitations and rollout gates

- No physical microphone/audio-routing, Bluetooth headset, background playback, or multi-device test is claimed; these remain Phase 5/manual acceptance work.
- The current recorder creates a local M4A preview and deletes it after an explicit send handoff; it uses the common attachment outbox for persistence/retry. The server validates the media bytes before D1 persistence.
- No Staging/Production D1 migration apply or Worker deployment is part of this implementation checkpoint. Migration 0050 must be deployed in the same complete Phase 6 rollout as 0049 and all earlier Phase 6 migrations.
## Consolidated Phase 6 Staging rollout

After the full Phase 6 verification and pushed completion commit `f9cbe8e`, migration `0050_group_chat_voice_notes.sql` was applied successfully to Staging with `0049_group_chat_topics.sql`. Worker `tanweer-staging` was deployed as version `a183e8da-b271-4a47-8b9b-b7b46ffebd9a`; its `/api/v1/health` endpoint returned HTTP 200. The full record is in `PHASE_6_GROUP_CHAT_FEATURES.md`. No Production deployment occurred.