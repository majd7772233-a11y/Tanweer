# Phase 6.1 — Group chat attachments

**Status:** Implemented and locally verified. Not deployed.

## Scope delivered

Group messages can now carry one private file attachment. The supported formats are JPEG, PNG, WebP, GIF and PDF. The maximum file size is 1,800,000 bytes. The upload is stored as a normal group message plus attachment metadata; the BLOB is not included in group-history responses.

### Server

- Migration: server/src/db/migrations/0046_group_chat_attachments.sql.
- Table: group_chat_attachments, with unique message/media references, group/uploader ownership, sanitized display name, MIME, size, SHA-256 checksum and creation time.
- The migration adds chat_messages.client_nonce and a scoped idempotency index on (group_id, sender_id, client_nonce).
- Upload: POST /api/v1/groups/{groupId}/attachments.
- Download: GET /api/v1/groups/{groupId}/attachments/{attachmentId}.
- Upload checks current group membership and send permission, rate limits, size, MIME declaration and actual file signature. Repeating the same nonce and checksum returns the existing message; reusing a nonce with different bytes returns a conflict.
- Download checks current membership again, hides deleted-message attachments, and sends private/no-store and nosniff headers.
- Message deletion removes the stored media bytes; the metadata row is removed by its foreign-key cascade.

### Android

- Room database schema is now version 27, with preserving migration 26 → 27.
- Cached group messages carry attachment ID/name/MIME/size metadata.
- cached_group_attachment_outbox stores account-scoped pending uploads keyed by (accountId, clientNonce).
- Uploads persist locally before network transfer; retry uses the original nonce. A successful response is inserted into the local chat cache before the outbox row is deleted.
- The group composer supports OpenDocument for the supported types, shows upload progress and pending/failed items, exposes manual retry and opens downloaded files through the existing FileProvider.
- The existing FileProvider cache-root mapping covers cache/group_chat_attachments; no manifest or XML widening was needed.

## Verification record — 2026-12-03

| Check | Result |
|---|---:|
| Server TypeScript lint (npm run lint) | PASS |
| Server Vitest suite | 57 files, 451 tests passed, 0 failed |
| Group attachment server tests | 6 passed |
| Android :app:testStagingDebugUnitTest | 94 suites, 413 tests, 0 failures/errors/skips |
| GroupChatAttachmentDaoTest | PASS |
| DatabaseMigrationTest | PASS |
| Android :app:assembleStagingDebug | PASS |
| SQLite replay of migrations 0001–0046 | 44 migrations, PASS |
| PRAGMA foreign_key_check after replay | Empty |
| Migrated SQLite schema | 70 tables; attachment table and indexes present |
| git diff --check | PASS |

Built APK:
- app/build/outputs/apk/staging/debug/app-staging-debug.apk
- Size: 34,991,473 bytes (33.37 MiB)
- SHA-256: FA980E1E3F8774A58E0FB79AA79D646AB28CE174CD96D4F7E0B02FF65DC65F66
- ZIP/container integrity: PASS

## Explicit limitations and rollout gates

- The Room outbox BLOB is currently stored in the app's local database without an additional application-layer encryption layer. This is a known local-at-rest limitation; do not describe this feature as end-to-end encrypted.
- Retry is manual; no WorkManager/background retry job was added in this feature.
- The client caps pending group attachments at three per account and does not offer arbitrary file formats.
- No emulator/physical-device interaction test was run. The test suite and APK build are local validation only.
- No production/staging deployment was performed. Migration 0046 was replayed against a temporary local SQLite database only; no remote D1 migration was applied.

## Next item in Phase 6

Proceed to 6.2 — Search within group chat as a separate feature. Keep group membership/ACL checks on every query, constrain results to the requested group, and add Android offline/search presentation and regression tests. Do not bundle pins, mentions, polls, topics or typing into the search change.