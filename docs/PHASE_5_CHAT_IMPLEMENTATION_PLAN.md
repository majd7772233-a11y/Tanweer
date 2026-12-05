# Phase 5 — Chat: WhatsApp-sized messaging experience

## Delivery structure

Phase 5 is split into two independently verifiable tracks so the chat system is upgraded without destabilising school workflows.

### Phase 5A — Reliable conversation foundation
1. Correct message state semantics: server-persisted, delivered-to-recipient, and read-by-recipient are distinct states. A WebSocket enqueue or D1 insert must never be shown as delivery/read.
2. Structured system events for joins, leaves, role changes, group metadata changes, moderation, and pins. System events must not impersonate a real account.
3. Replies/quotes with a stable parent message reference and in-chat navigation.
4. Reactions with one reaction per user/emoji/message, safe toggling, and live updates.
5. Edit own messages with bounded edit window and retained edit history; delete for everyone with tombstones and synchronized removal.
6. Per-recipient delivery/read receipts, opt-out settings, membership snapshots, deduplication, and privacy-preserving aggregation.
7. Robust multiline text, Unicode/RTL wrapping, keyboard-safe composer, drafts, and Markdown formatting/preview.

### Phase 5B — Full lightweight messenger
1. One-to-one private conversations with strict participant ACLs, blocking/reporting, unread state, per-chat mute, and conversation discovery.
2. Group information screen: description, icon, member roles/count, permissions, media/pins, invite/join state, and admin actions.
3. In-app notifications, notification preferences, quiet hours, per-chat mute, deep links, and notification deduplication. Android push delivery is a separate provider integration and must not be claimed until FCM credentials and real-device tests exist.
4. Attachments: images/files with MIME and size validation, private object access, upload progress, thumbnails, retry, and deletion.
5. Search across conversations, pinned messages, mentions, polls/quizzes, typing/presence, threads/topics, and mark-unread.
6. Voice messages and gallery/media browser as later optional enhancements after storage and privacy review.

## Cross-cutting requirements

- Preserve the current offline-first Room cache, outbox behaviour, and reconnect reconciliation.
- All message actions re-check authentication, active membership, group policy, ownership/moderation permission, and rate limits on the server. Read receipts must remain available to read-only members and must not be treated as send permission.
- Derive actor/recipient identity from the authenticated session; never trust user IDs from client payloads.
- Every mutation is idempotent and confirmed by the server before optimistic local state becomes authoritative.
- Keep Arabic/RTL and English/LTR resources complete; no hardcoded user-facing strings in production UI.
- No raw message text, attachments, or tokens in logs.
- Do not describe transport encryption as end-to-end encryption unless a real E2EE protocol and key lifecycle have been designed and independently verified.
- No remote D1 migration or Worker deployment during this implementation pass.

## Acceptance gates

Each feature must have backend authorization and validation tests, Android model/Room migration tests where applicable, and UI state tests. Before completion, run all server tests/typecheck, Android compile/unit tests, build the staging APK, inspect the final diff, and confirm the working branch is clean and pushed. Device-level push/realtime checks remain explicitly NOT RUN until real devices and provider configuration are available.

## Phase 5A implementation checkpoint - 2026-12-02 (verified closeout)

**Implementation and automated acceptance: PASS on `work/release-readiness`.** Phase 5A is closed at the code-and-automated-test level. This is not a claim of production deployment or real-device certification.

### Feature status

| Requirement | Implementation evidence | Status |
|---|---|---|
| Message lifecycle | Server persistence is distinct from recipient-device receipts; active-session recipient snapshots are created in the same D1 batch; delivery/read counts aggregate per recipient account. Android Room preserves authoritative receipt counts and prevents delayed ACKs downgrading `DELIVERED_TO_ALL` / `READ_BY_ALL`. | PASS |
| Structured system events | Join/leave, role, moderation, metadata, and pin operations write typed `chat_group_events`; events broadcast as `SYSTEM` timeline entries and return in history. Synthetic system identity avoids impersonating a real account. | PASS |
| Replies | Stable `reply_to_message_id`, same-group parent validation, local preview, and navigation to the referenced message when loaded. | PASS; dedicated Compose coverage added |
| Reactions | Unique `(message_id, user_id, emoji)` rows, explicit desired-state toggle, membership/message validation and live updates. | PASS |
| Edit and delete | Fifteen-minute edit window, optimistic concurrency and edit audit history; delete-for-everyone uses tombstones and batch cleanup of pins, reactions and edit history. Legacy WebSocket deletion mutation is disabled; clients use the authenticated HTTP endpoint. | PASS |
| Delivery/read receipts | Per-installation snapshot, per-account privacy-preserving aggregate, opt-out-aware read counts, active-membership/message/group checks. Receipts are accepted for active read-only members. Android sends automatic receipts only for the active chat. | PASS |
| Composer and rendering | Multiline input, user+group scoped drafts, keyboard insets, Arabic/RTL and English/LTR resources, Markdown rendering/preview and send-failure draft restoration. | PASS |

### Verification evidence

- Server `npm run lint`: **PASS** (`tsc --noEmit`).
- Server `npm test -- --run`: **401 passed / 401 total, 54 test files**.
- SQLite migration replay: **38 migrations applied** in an in-memory database with foreign keys enabled; Phase 5A tables and columns present; `PRAGMA foreign_key_check` returned no violations.
- Android full `:app:testStagingDebugUnitTest`: **407 passed / 407 total, 92 suites, zero failures, zero errors, zero skipped**.
- Android chat UI coverage: `ChatMessageComponentsTest` **10/10** Compose tests; `ChatMessageInteractionPolicyTest` **4/4** policy tests; `ChatMarkdownTextTest` **3/3** Compose tests; `ChatMessageReceiptStatusTest` **2/2**; timeline presentation and app-label tests pass.
- `StudentNotebookManagerTest`: **4/4 PASS**. A test-only `WindowsAtomicFileShadow` models the `AtomicFile` backup/commit contract using `Files.move(REPLACE_EXISTING)` because Windows Robolectric does not replace an existing target with the same semantics as Android/Linux. Production `StudentNotebookManager` and production AtomicFile usage were not changed; the temporary probe was deleted.
- Android `:app:compileStagingDebugKotlin`: **PASS**.
- Android `:app:assembleStagingDebug`: **PASS**. Artifact: `app/build/outputs/apk/staging/debug/app-staging-debug.apk`; **34,763,725 bytes (33.15 MiB)**; SHA-256 `DC35F8A3B9D7E39C72E76C8E449694A66A9C87F930186FFB0CE0200B61C8F920`.
- Arabic/English production resources and staging resources parse; production Arabic/English key parity remains intact.
- `git diff --check`: **PASS** (Git prints expected LF-to-CRLF autocrlf notices only).

### Explicit limits and follow-up

1. Real-device multi-installation and live WebSocket behaviour were **NOT RUN**. Push-provider delivery was **NOT RUN**; no FCM credentials or device acceptance are claimed.
2. Migration `0040` was replayed locally only. No remote D1 migration or Worker deployment was performed.
3. Structured group-event persistence follows the primary group mutation as a secondary write. If that secondary operation fails, the group action remains successful but its timeline audit event may be missing; durable outbox/atomic event publication remains a reliability follow-up.
4. Code and automated acceptance for Phase 5A are complete. Live-device acceptance remains a separate release gate.
5. Changes remain uncommitted and unpushed on `work/release-readiness`; `main` was not modified and PR #6 remains open/draft/unmerged.

**Readiness decision:** Phase 5A is complete for implementation and automated acceptance. Production release acceptance remains pending real-device/WebSocket and push-provider checks, and no production deployment has been performed.
