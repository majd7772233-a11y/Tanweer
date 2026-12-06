# Phase 6 — Complete group chat feature set

**Source branch:** `work/release-readiness`
**Starting commit:** `6fcd939` (Phase 6.6 polls)
**Scope:** Phase 6.1 through 6.8, delivered as one complete rollout package.
**Rollout policy:** no migration apply or Worker deployment until every Phase 6 item is implemented, locally verified, documented, committed, and explicitly approved for rollout.

## Feature map

| Item | Feature | Main implementation / migration | Detailed record |
|---|---|---|---|
| 6.1 | Group attachments with account-scoped outbox, retry and download | `groupChatAttachments.ts`, migration `0046` | `PHASE_6_1_GROUP_CHAT_ATTACHMENTS.md` |
| 6.2 | Group chat search with filters/cursors and local cache | `chat.ts`, repository and Groups UI | `PHASE_6_2_GROUP_CHAT_SEARCH.md` |
| 6.3 | Pinned messages with permission checks and bounded list | `chat.ts`, pin UI | `PHASE_6_3_GROUP_CHAT_PINS.md` |
| 6.4 | Ephemeral typing indicator on the group Durable Object | `GroupChatDO.ts`, chat UI | `PHASE_6_4_GROUP_CHAT_TYPING_INDICATOR.md` |
| 6.5 | Member mentions and in-app deep-link notifications | migration `0047` | `PHASE_6_5_GROUP_CHAT_MENTIONS.md` |
| 6.6 | Single/multiple-choice polls, hidden voters, close | migration `0048`, `groupChatFeatures.ts` | `PHASE_6_6_GROUP_CHAT_POLLS.md` |
| 6.7 | Message-anchored discussion topics and scoped replies | migration `0049`, `groupChatTopics.ts` | `PHASE_6_7_GROUP_CHAT_TOPICS.md` |
| 6.8 | AAC/M4A voice notes with server-side media inspection | migration `0050`, `groupChatAttachments.ts` | `PHASE_6_8_GROUP_CHAT_VOICE_NOTES.md` |

## Cross-feature integration requirements

- All new read/write APIs are group-scoped and require active membership. Mutations also reuse the existing group write policy and Durable Object action rate limit where applicable.
- Existing message identity and recipient snapshots remain authoritative. Topic replies include `topic_id` in idempotency checks, mention guards, recipient snapshots, and WebSocket payloads.
- Topic replies are excluded from the general timeline/search/pin surface and read from a dedicated topic timeline. Duplicate REST/WebSocket delivery must not double-insert or double-increment a topic's local reply count.
- Attachments and voice notes share the existing group attachment authorization, byte cap, nonce/idempotency, Room outbox, download endpoint, and D1 media storage. Duration is server-derived and nullable for older non-audio media.
- Hidden poll voters are filtered by the server query. The UI cannot reveal names that the API does not return.
- Room upgrades are non-destructive: version 28 → 29 adds topic storage, and 29 → 30 adds voice duration metadata. Existing attachment outbox and daily-plan data must survive the version-1-to-30 legacy migration test.
- Arabic and English UI strings are maintained together for all new topic/voice interactions.

## Database rollout sequence

Phase 6 migrations in order: `0046_group_chat_attachments.sql`, `0047_group_chat_mentions.sql`, `0048_group_chat_polls.sql`, `0049_group_chat_topics.sql`, `0050_group_chat_voice_notes.sql`.

Migrations 0047–0050 are intentionally grouped with the complete Phase 6 rollout. Do not apply only 0049/0050 to a database that has not received the earlier required schema. Use the normal migration list/check process and review the full pending set before any apply. This implementation checkpoint does not itself apply migrations or deploy the Worker.

## Final local verification gate

The complete Phase 6 source checkpoint is accepted for rollout only when all of these are green on the same working tree/commit:

1. Server `npm run types`.
2. Full Server Vitest suite, including the group-mentions, group-polls, group-topics, attachment/M4A, and picomatch security suites. Run the picomatch subprocess regression separately after resource-heavy concurrent builds if the local worker pool causes a timeout; do not weaken its timeout or bypass the security test.
3. SQLite replay of every migration through `0050` on a fresh database with foreign keys enabled.
4. Android `:app:testStagingDebugUnitTest` and `:app:assembleStagingDebug`, including the legacy Room upgrade to version 30 and topic-message insert-if-absent test.
5. `git diff --check` and `wrangler deploy --dry-run --env staging`.
6. Review the exact diff, ensure no generated restore snapshots remain, commit/push only `work/release-readiness`, and verify `main` remains untouched.

## Acceptance not claimed

- No emulator or physical-device test is included in this local implementation verification.
- No microphone hardware, Bluetooth route, background audio, multi-device voice playback, simultaneous poll voting, notification interaction, or topic cross-device UX acceptance is claimed.
- No emulator or physical-device acceptance is claimed. No Production Worker deployment or Production D1 migration was performed. The complete Staging rollout was executed only after all Phase 6.1–6.8 checks passed and commit `f9cbe8e` was pushed; see the rollout record below.

## Current feature boundaries

- Poll data refresh is periodic (15 seconds), not pushed over the chat WebSocket.
- Topic history initially exposes the latest 100 replies; older-page pagination is not part of this increment.
- Mention notifications are in-app notifications; external FCM push delivery is not included.
- Voice notes support the validated AAC/M4A path, not arbitrary audio containers.
## Final verification record — 2026-12-04

- Server TypeScript: `npm run types` PASS.
- Full server suite: **64 files / 505 tests passed / 0 failed**. The picomatch ReDoS child-process test also passed independently (4/4 tests; crafted non-match completed in 158 ms).
- Android unit tests: **97 XML reports / 424 tests / 0 failures / 0 errors / 0 skipped**.
- Android Staging Debug APK assembly: PASS. APK size: **35,103,783 bytes**. SHA-256: `BBCC7F66EADAB0A1AF6F5C919170EADA46B811F019203E9EABEFF3E177F5BED3`.
- SQLite fresh-database migration replay: **48 migrations through `0050_group_chat_voice_notes.sql` passed**, with foreign keys enabled; topic and voice schema assertions passed.
- `wrangler deploy --dry-run --env staging`: PASS; dry-run exited without publishing.
- `git diff --check`: PASS; Git reported only expected LF/CRLF working-copy normalization notices.
- No emulator/physical device was run. No remote D1 migration was applied and no Worker deployment was performed.
## Consolidated Staging rollout — 2026-12-04

The complete Phase 6 package was committed and pushed before deployment: `f9cbe8e` (`feat: complete group chat phase 6 (topics and voice notes)`). The remote D1 migration list showed only `0049_group_chat_topics.sql` and `0050_group_chat_voice_notes.sql` pending; both were applied successfully to `tanweer-staging-db` (`603edee6-c5f7-4158-8256-24b109110ec0`). A follow-up migration list returned **No migrations to apply**.

The Worker was then deployed to the Staging environment only:

- Worker: `tanweer-staging`
- URL: `https://tanweer-staging.magd.workers.dev`
- Version ID: `a183e8da-b271-4a47-8b9b-b7b46ffebd9a`
- Startup time: 7 ms
- Health: `GET /api/v1/health` returned HTTP 200 with `status: ok` and `app: Tanweer`.

No Production Worker, Production D1 database, or `main` branch was changed. The Android APK was built but not installed; no emulator or physical device was started.