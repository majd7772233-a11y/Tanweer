# Phase 6.2 — Search within group chat

**Status:** Implemented and locally verified. Not deployed.

## Behavior

The group chat header now exposes a dedicated search dialog. Search runs against the group's full server-side message history rather than only the most recent 100 messages held by the normal chat-history refresh.

Users can search message text and attachment file names, optionally limit results to a sender and choose all history, the last 7 days, or the last 30 days. Results include the sender, date, message preview and attachment name when present. Selecting a result returns to the group conversation and jumps to that message. Results are written to Room first so older messages can be resolved by the existing chat list.

Server results use cursor pagination ordered by timestamp DESC, id DESC; the client loads older pages on demand.

## Server

- Endpoint: GET /api/v1/groups/{groupId}/messages/search.
- The handler checks that the requester is still an active group member on every request. Membership failure stops before the search query executes.
- Query is NFKC-normalized, trimmed, 2–80 characters, and rejects control characters.
- Sender ID, date range, page size (1–50) and the paired timestamp/message-ID cursor are validated.
- Group chat action rate limiting is applied before querying.
- SQL is scoped to the selected group_id, excludes deleted messages and system events, and searches both message text and attachment file name. LIKE metacharacters are escaped and all user-provided filters use bound parameters.
- Results are ordered deterministically and use limit + 1 to determine whether another page exists.
- D1 errors return a safe 503 response. The current idx_chat_messages_timeline index already covers (group_id, timestamp DESC, id); no duplicate index or schema migration was added.

## Android

- Retrofit DTO/API supports the result page, cursor, sender and date filters.
- Repository validates response group scope and each returned message before storing it in Room.
- HTTP authorization/rate-limit/server errors are surfaced; they never fall back to cached results.
- Only a transport-level IOException permits a local Room search fallback. The UI clearly labels these as device-cached results, not the full group archive.
- Local search remains scoped to the selected group, sender and date range, and excludes deleted messages and system events.
- Room search supports both message text and attachment file names.
- The group search dialog includes sender/date filters, loading/error/empty states, offline-only notice, pagination and deep-link navigation to the selected message.

## Verification record — 2026-12-03 (re-run from current working tree)

| Check | Result |
|---|---:|
| Server TypeScript lint (`npm run lint`) | PASS |
| Full server Vitest suite | 59 files, 461 tests passed, 0 failed |
| Group chat search server tests | 6/6 passed |
| Android unit suite (`:app:testStagingDebugUnitTest`) | 96 XML reports, 419 tests, 0 failures/errors/skips |
| `GroupChatSearchDaoTest` | 3/3 passed |
| `GroupChatAttachmentDaoTest` | PASS |
| `GroupChatPinnedMessagesDaoTest` | 3/3 passed |
| `DatabaseMigrationTest` | PASS |
| Android APK (`:app:assembleStagingDebug`) | PASS |
| `git diff --check` | PASS (CRLF normalization warnings only) |

Built APK:
- `app/build/outputs/apk/staging/debug/app-staging-debug.apk`
- Size: 35,029,284 bytes (33.41 MiB)
- SHA-256: `033EEA66B36331A782F4240DA51F443B895CF2F139F4530938E3B6D9DE0B2D32`
- ZIP/container structure: 276 entries; `AndroidManifest.xml` present; 12 DEX files.

The working branch remains `work/release-readiness`; last commit remains `91cf7ecc1291f5caebca826fd147b3ea344577e1`. No commit, push, merge, deploy, or remote D1 migration was performed.
## Limitations and rollout gates

- Offline results are limited to messages already cached on this device and are explicitly labelled. A server-side authorization rejection never reveals cached results.
- Date filters currently expose presets (all history, 7 days, 30 days); arbitrary calendar date entry is not included.
- No live-device/emulator interaction test was run. No deployment was performed, and no remote database migration was required for this search-only feature.

## Next Phase 6 item

Phase 6.3 pinned-message enhancements are implemented and locally verified in docs/PHASE_6_3_GROUP_CHAT_PINS.md. Continue with the audit's next P2 item: the transient group typing indicator, followed by mentions, polls, and topics as separate features.
