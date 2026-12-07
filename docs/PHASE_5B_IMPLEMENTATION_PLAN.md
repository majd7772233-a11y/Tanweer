# Phase 5B — Private messaging and lightweight messenger expansion

## Entry decision

Phase 5A implementation and automated acceptance are closed. Phase 5B starts as an independent track. Private messages must not be routed through `chat_messages` or assigned fabricated group IDs.

## Baseline findings (2026-12-02)

- Group messages currently use `/api/v1/groups/{groupId}/messages`; account chat preferences use `/api/v1/chat/settings`.
- `chat_messages.group_id` is required and references `groups`; the current schema is group-only.
- `users` and `group_members` already provide account identity and active membership (`status = 'ACTIVE'`).
- No private-conversation, private-message, user-block or private-message-report tables/routes were present.
- The app already has a private account notification inbox and group receipt/settings infrastructure; Phase 5B must extend them rather than duplicate notifications.
- Authenticated media storage exists, but chat-specific attachment ownership and conversation-scoped fetch authorization do not yet exist.

## Stage 5B.1 — Private conversation backend (first slice)

### Data model — migration `0041_private_conversations.sql`

- `private_conversations`: canonical ordered participant pair (`participant_a_id < participant_b_id`), unique pair, timestamps and last-message time.
- `private_conversation_settings`: per-participant mute, archive, notification toggle and read watermark.
- `private_messages`: sender, plain-text body, timestamp, client idempotency nonce, edit/delete metadata.
- `private_message_receipts`: one account-level recipient row per message, delivery/read timestamps.
- `private_user_blocks`: directional blocks with a self-block constraint.
- `private_message_reports`: bounded reason code/details and moderation status; one report per message/reporter.

### Authorization invariants

1. A conversation contains exactly two distinct participants; IDs are canonicalized server-side and sender identity always comes from the authenticated session.
2. Creation requires both accounts to have active membership in at least one common group. This is the initial school-safety boundary; no arbitrary account directory is exposed.
3. Every read/write/report/settings request rechecks that the authenticated account is one of the participants. Nonparticipants receive the same not-found response whether or not the conversation exists.
4. A block in either direction prevents creating a conversation or sending new messages. Existing history remains readable to the two participants so context is preserved and reporting remains possible; blocking is not deletion.
5. Message, recipient receipt and conversation timestamp changes are committed in one D1 batch. Client nonce uniqueness makes retries idempotent; reusing a nonce with different content conflicts.
6. Bodies are plain text, non-empty, bounded by Unicode code points and never interpreted as HTML. Reports use an allowlist and bounded details.
7. Receipts/read state are account-level; additional installations do not inflate unread/read counts.

### API surface

- `GET/POST /api/v1/chat/private/conversations`
- `GET/POST /api/v1/chat/private/conversations/{conversationId}/messages`
- `POST /api/v1/chat/private/conversations/{conversationId}/read`
- `PATCH /api/v1/chat/private/conversations/{conversationId}/settings`
- `POST/DELETE /api/v1/chat/private/users/{targetUserId}/block`
- `POST /api/v1/chat/private/messages/{messageId}/delivered`
- `POST /api/v1/chat/private/messages/{messageId}/report`
- `GET /api/v1/chat/private/contacts`

### Acceptance tests

- Pair canonicalization, self-conversation rejection, Unicode body length and report allowlist.
- No shared active group means no creation; pending/inactive memberships do not qualify.
- Either-direction block prevents creation/sending; unblock only removes the actor's block.
- Nonparticipant reads/writes/settings/reports return not found and do not mutate state.
- Idempotent message retry returns the original; nonce/body mismatch conflicts.
- Message+recipient receipt persistence is batched; failed batch is never reported as success.
- Read markers affect only the authenticated recipient's receipts and settings row.
- Mute/archive settings affect only the current participant.

## Later Phase 5B slices

- **5B.2 Group information:** description/icon, role-aware member roster/count, pinned messages, membership state and manager-only metadata/member actions.
- **5B.3 Notifications:** connect the existing inbox to private-message events, quiet hours, per-conversation mute, deep links and deduplication. Provider push stays NOT RUN until FCM credentials and real devices are available.
- **5B.4 Attachments:** private image/file objects, MIME/size validation, conversation authorization on every fetch, upload progress/retry and deletion policy.
- **5B.5 Discovery/productivity:** search, mark-unread, mentions and media browser. Typing/presence, threads and voice messages need separate privacy/storage reviews first.

## Non-goals and safety constraints

- No E2EE claim; transport security is not end-to-end encryption.
- No account phone-number exposure or arbitrary user directory.
- No remote D1 migration or Worker deployment during this pass.
- No push-delivery claim without provider credentials and real-device checks.
- Preserve Room offline cache/outbox reconciliation; each client slice includes migration, model/state and UI tests.
- No commit, push, merge or main-branch modification without an explicit user request.


## Verified checkpoint ? 2026-12-02 (Stage 5B.1)

Stage 5B.1 implementation and local automated acceptance are closed for this checkpoint. This does **not** close all of Phase 5B; stages 5B.2 through 5B.5 remain planned.

### Implemented in the current worktree

- Migrations `0041_private_conversations.sql` and `0042_private_message_rate_limits.sql`; the latter applies an atomic database-side per-account rate guard (30 messages per minute) so concurrent requests cannot race a read-then-insert counter.
- Private contacts discovery, canonical two-person conversations, messages, account-level delivered/read receipts, idempotent sends, settings, directional blocks and private-message reports.
- Explicit `clearMute` settings contract; a request cannot clear and set a new mute timestamp simultaneously. Android sends the explicit flag because null-valued JSON fields are omitted by the configured serializer.
- Room entities/DAO/database migration, API DTOs and repository integration, account-scoped ViewModel actions, and a dedicated Arabic/English private inbox and conversation screen reachable from the extra-sections hub.
- Inbox active/archived filters, start-conversation flow from shared-group contacts, cached message history, send/retry state, sent/delivered/read status, notifications toggle, one-hour mute/unmute, archive, block/unblock, and message reporting.
- Corrected the DAO test fixture so two conversations for one account use distinct composite primary keys. Restored 39 legacy Arabic resource values that had been corrupted to question marks and verified AAPT can process the resource set.

### Verified acceptance results

- Android: `:app:testStagingDebugUnitTest` ? **410/410 passed**, 93 XML test reports, zero failures/errors/skips.
- Android: `:app:compileStagingDebugKotlin` and `:app:assembleStagingDebug` ? passed.
- Staging APK: `app/build/outputs/apk/staging/debug/app-staging-debug.apk` ? 34,914,796 bytes; SHA-256 `f5a365c88c716de014c1399ca16d071ff6b2fd7f382c936d0e27d6121f942bb0`.
- Server: `npm run lint` ? passed; `npm test -- --run` ? **425/425 passed** across 55 test files.
- Focused private-chat contract suite ? **24/24 passed**, including explicit mute-clear and conflicting-mute-field cases.
- Local SQLite replay: all 40 migration files present through `0042` applied in order with foreign keys enabled; `PRAGMA foreign_key_check` returned no violations. The rate-limit trigger accepted 30 events, rejected the 31st for the same account, and allowed an independent account event.
- `git diff --check` passed; only Git line-ending notices were emitted.

### Acceptance boundaries still open

- No physical-device or two-account live-session test; no deployed Worker/remote D1 migration; no FCM credential/provider or push-delivery verification.
- Private chats do not yet have their own realtime WebSocket fan-out, file/image attachment flow, edit/delete endpoints, or E2EE. The UI refreshes/pulls state and uses the local Room cache; it must not be described as end-to-end encrypted or production-live.
- Service tests use a D1 contract fake; migration constraints/rate limiting were separately exercised with local SQLite, but that is not a deployed D1 acceptance test.

### Worktree checkpoint

- Branch: `work/release-readiness`.
- HEAD remains `91cf7ecc1291f5caebca826fd147b3ea344577e1` (`docs: record phase four attendance delivery and CI`, 2026-12-01).
- All work remains uncommitted and local. No commit, push, merge, deployment or remote migration was performed.

## Remaining Phase 5B work (historical plan snapshot; superseded by the 2026-12-03 checkpoint below)

- Stage 5B.2: group information, role-aware member/manager surface and metadata/member actions.
- Stage 5B.3: private-message notification inbox integration, deep links, deduplication and quiet-hours/mute evaluation; actual push provider remains gated by credentials and device testing.
- Stage 5B.4: conversation-scoped image/file attachments, validated MIME/size and authorized fetch, offline retry and retention/deletion policy.
- Stage 5B.5: private/group search, mark-unread and media browsing, after permission and indexing review.


## Stage 5B.2 checkpoint ? group information and roster (2026-12-02)

### Implemented in the worktree

- Added the missing Android DTO, Retrofit PATCH call, repository operation, and ViewModel action for the existing `/api/v1/groups/{groupId}/metadata` endpoint.
- Added an edit dialog for group name, description and emoji/icon, with client input bounds matching server validation. The entry point is only shown to global `ADMIN` and `SYSTEM_OWNER`; the server still enforces the permission independently.
- Added a member-directory entry from group information. Non-managers receive a read-only roster; pending requests and their counts remain hidden, management controls stay disabled, and banned accounts are explicitly hidden in read-only mode.
- Bound the roster to its source group ID so data from a previously opened group is not briefly reused while another group's membership is loading.
- Added Arabic and English resources for the new actions and states.

### Automated checkpoint

- `:app:compileStagingDebugKotlin` ? passed after the final read-only/banned-member guard.
- `:app:assembleStagingDebug` ? passed after the final guard.
- Existing Android unit suite: **410/410 passed** across 93 XML reports (the full suite was run before the final two-line read-only visibility guard; the final guard was then verified by compile + APK assembly).
- APK: `app/build/outputs/apk/staging/debug/app-staging-debug.apk`, 34,925,116 bytes; SHA-256 `FA0F1FC762B7CC366A45BA524D858D6F7D9B2CC04A1EB1AD1A2B17CCF704AC50`.
- `git diff --check` ? passed.

### Acceptance boundary

- No real two-account role matrix/device verification yet. In particular, global admin, group moderator and ordinary member should be verified on separate accounts before production use.
- This checkpoint closes the Android integration gap only; existing server permission checks remain the security boundary.

## Stage 5B.3 ? private-message notification integration (initial implementation note; completed in the 2026-12-03 checkpoint below)

- Integrate a generic in-app notification with private message persistence, subject to each recipient's conversation notification and mute settings.
- Deduplicate active unread notification rows by recipient + conversation; refresh the pending notification's recency when another message arrives.
- Expose the conversation ID as the notification's related target and route the inbox action into the private conversation screen.
- Mark matching pending private-message notifications read when the conversation's read watermark is advanced.
- This is in-app inbox delivery only. OS push/FCM delivery still requires provider credentials and physical-device verification.


## Phase 5B implementation checkpoint - 2026-12-03 (verified local closeout)

**Implementation and local automated acceptance: PASS on work/release-readiness.** The five planned implementation slices are present in the worktree. This checkpoint confirms code, migration replay, tests and staging assembly only; it is not a production deployment or real-device certification.

### Feature status

| Slice | Delivered behaviour | Automated evidence |
|---|---|---|
| 5B.1 - Private conversations | Separate one-to-one domain; canonical participant pairs; contact discovery restricted to active shared-group contacts; participant ACLs; block/unblock/report; mute/archive/notification preferences; bounded, idempotent messages; per-recipient delivered/read receipts; 30-per-minute atomic rate limit; Room cache. | Private-chat authorization, validation, idempotency, read/write batch and rate-limit tests pass. |
| 5B.2 - Group information | Android group info, metadata edit for managers, member roster, readonly member view for ordinary members, manager-only moderation/request controls, and protection against showing a previous group's member snapshot while loading. | Android compile/unit suite passes. Role-matrix/two-account device exercise remains NOT RUN. |
| 5B.3 - Notifications and quiet hours | Generic PRIVATE_MESSAGE inbox event without private text; partial-unique deduplication by recipient/conversation; notification target is exposed only for private-message notices; open-conversation action; read-state synchronization; per-chat mute/archive/notifications; account-wide notification preference; IANA timezone quiet hours including overnight windows and DST. | Server notification, settings, timezone boundary, quiet-hours suppression and partial-update tests pass. |
| 5B.4 - Attachments | JPEG/PNG/WebP/GIF/PDF; signature-vs-declared-MIME validation; 1.8 MB file limit and bounded multipart body; SHA-256; private participant-only download; uploader-only permanent delete; message tombstone; media/metadata cleanup; Android picker, Room cache, FileProvider viewer and media browser. | Upload/MIME spoofing/oversize/ACL/delete tests pass. SQLite exercised search/notification/attachment-delete SQL and foreign-key checks. |
| 5B.5 - Search and unread | Private-message search is limited to conversations in which the authenticated account participates, bounded to 2-80 code points and 50 results; deleted messages and attachment bodies are excluded. Mark-unread updates incoming receipts, conversation watermark and corresponding private inbox notice atomically. | Search scoping/wildcard handling and mark-unread authorization/batch tests pass. |

### Attachment retry and progress hardening

- Room database version is now **26**. Migration 24 -> 25 adds attachment metadata to cached private messages; migration 25 -> 26 adds the account-scoped cached_private_attachment_outbox.
- The outbox stores the bytes, original filename/MIME type, conversation, state and a single client nonce before the first upload attempt. Up to **3 pending attachments per account** are retained locally.
- Failed or interrupted uploads stay in the outbox. The user can explicitly retry from the conversation. Every retry reuses the original nonce, allowing the server's checksum-backed idempotency check to return the existing message instead of creating a duplicate.
- The Android upload indicator reports byte progress for the file part. It does not represent background/OS-managed upload; retry is user initiated, not an automatic WorkManager job.
- Chat settings include an explicit settings-configured flag: a new account defaults to the device IANA zone, while an existing saved time zone is preserved when another chat preference is edited.
- A DAO test verifies byte persistence, retry status changes, and account isolation even when two accounts use the same nonce.

### Verification evidence

- Server npm run lint: **PASS** (tsc --noEmit).
- Server npm test -- --run: **445 passed / 445 total, 56 test files**. The focused private-chat suite includes 38 tests; chat-settings includes 6 tests.
- Server SQLite migration replay: **43 migrations through 0045_chat_quiet_hours.sql** applied in order with foreign keys enabled; PRAGMA foreign_key_check returned no violations.
- Executed the private-message search SQL against SQLite, including literal %, _ and backslash matching: **PASS**.
- Executed the notification upsert against SQLite: unread notification deduplication, recency refresh and quiet-hours suppression gate: **PASS**.
- Executed uploader-only attachment deletion SQL against SQLite: owner predicate, tombstone, metadata deletion, media blob deletion and FK check: **PASS**.
- Android :app:compileStagingDebugKotlin: **PASS**.
- Android full :app:testStagingDebugUnitTest: **412 passed / 412 total, 93 XML reports, zero failures, zero errors, zero skipped**. This includes the explicit legacy Room migration path through MIGRATION_25_26 and private attachment outbox DAO/account-isolation coverage.
- Arabic and English values resource XML parse: **PASS**.
- Android :app:assembleStagingDebug: **PASS**. Artifact: app/build/outputs/apk/staging/debug/app-staging-debug.apk; **34,982,775 bytes**; SHA-256 B9578CF40E391E2DDA1C2A4CA4357D36AA8E9FF9789F4EC8E8F41A59D1596B08.
- git diff --check: **PASS**. Git emits expected LF-to-CRLF autocrlf notices only.

### Explicit limits and release gates

1. Real-device, two-account and multi-installation chat tests were **NOT RUN**. Live WebSocket/presence and provider push/FCM delivery were **NOT RUN**. No push credentials or delivery guarantees are claimed.
2. No remote D1 migration, Worker deploy, production rollout, commit or push was performed. Server migrations 0043-0045 were replayed locally only.
3. No end-to-end encryption is implemented or claimed. Server-side private attachment access is participant-checked, but message/attachment storage is not an E2EE protocol.
4. Pending attachment bytes are held in the app's Room database under the Android app sandbox; this work does not add application-level encrypted local storage.
5. The media browser lists attachments present in the locally loaded message history; thumbnail generation and paginated media indexing are not implemented.
6. Search in this slice covers private messages only. Group-wide search, pinned-message indexing, mentions, polls/quizzes, typing/presence, threads/topics, and voice messages remain separate follow-up capabilities rather than delivered Phase 5B acceptance claims.
7. Quiet hours suppress in-app private-message inbox events. OS push suppression is not applicable until a push provider is integrated and tested.
8. Group manager/read-only role matrix and end-to-end attachment retry under real network interruption still need device-level acceptance.

**Readiness decision:** Phase 5B is complete at the implementation and local automated-acceptance level for the delivered slices above. Production/release acceptance remains pending real-device, two-account, realtime and push-provider verification. All changes remain uncommitted and unpushed on work/release-readiness; HEAD remains 91cf7ecc1291f5caebca826fd147b3ea344577e1. main was not modified.
