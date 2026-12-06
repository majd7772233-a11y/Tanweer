# Phase 6.5 - Group chat @mentions and in-app notifications

**Status:** Implemented and locally verified as part of the Phase 6 feature set. Rollout is held until Phase 6.1–6.8 pass together; this document is an implementation record, not a separate deployment approval.

## User behavior

- Typing `@` in the group message composer opens suggestions from the currently loaded active group roster.
- The current sender is excluded from suggestions. A message can address at most ten distinct active members.
- Selecting a suggestion replaces the active token with the member's display name and records that member's account ID. Before sending, the client discards stale selections whose corresponding `@display name` token is no longer present in the final text.
- The notification inbox shows an action on a group-mention notification. Opening it marks the notification as read and navigates to the exact group/message deep link.
- Arabic and English labels are provided for the mention suggestion and message-opening action.

## Server authorization and persistence

- `validateGroupChatMentionSelection` resolves every selected account ID against `group_members` with `status = 'ACTIVE'` for the exact group. It rejects malformed IDs, duplicates, more than ten recipients, self-mentions, non-members, and selected IDs whose exact display-name token is absent from the message.
- WebSocket and HTTP message creation use the same server-side validation. Client-supplied names/roles are never trusted as recipient identity.
- `chat_messages.mention_user_ids_json` stores the canonical, sorted recipient-ID snapshot with the message insert. The snapshot is included in persisted-message identity checks, so reusing a message ID with a different recipient list is a conflict.
- `group_chat_mentions` is populated only for recipients in the stored message snapshot and only while they remain active group members.
- A `GROUP_CHAT_MENTION` notification is inserted in the same persistence batch, respects `chat_user_settings.notifications_enabled`, and is idempotent per `(user_id, message_id)`.
- Mention notifications store both `group_id` and `related_id` (the original message ID); the inbox response exposes these fields only for this notification type.
- Foreign-key cascades remove mention records and their group-linked notifications when the group or source message is deleted.

## Database migration

- `0047_group_chat_mentions.sql` creates the mention relation and its recipient index.
- It adds `group_id` to `user_notifications` for a safe group/message deep link.
- It adds `mention_user_ids_json` to `chat_messages` with an empty-array default for existing rows.
- A unique partial index prevents duplicate group-mention notifications for the same user/message pair.

## Verification - 2026-12-04

| Check | Result |
|---|---:|
| Server `npm run types` | PASS |
| Full server Vitest suite | 62 files, 487 tests passed, 0 failed |
| Mention validation and message-recipient identity tests | PASS |
| Notification deep-link isolation test | PASS |
| SQLite replay of migration 0047, recipient snapshot, notification idempotency, and group-delete cascade | PASS |
| Android `:app:compileStagingDebugKotlin` | PASS |
| Android `:app:testStagingDebugUnitTest` | 97 XML reports, 424 tests, 0 failures, 0 errors, 0 skipped |
| Android `:app:assembleStagingDebug` | PASS |
| Worker `wrangler deploy --dry-run --env staging` | PASS |
| `git diff --check` | PASS (line-ending normalization warnings only) |

## Staging APK

- Path: `app/build/outputs/apk/staging/debug/app-staging-debug.apk`
- Size: **35,039,550 bytes**
- SHA-256: `4AC9FC824CE8FB28B6F7D015803E1B2AD583B4B8A8CD71F5959225564A9D9834`

## Remaining limits

- This is an in-app notification; external push delivery (FCM) is not part of Phase 6.5.
- No physical-device or multi-device notification interaction test was performed in this checkpoint.
- The polls, discussion topics, and voice-note changes are documented in the Phase 6.6–6.8 records. No Phase 6 item is deployed separately under the consolidated rollout policy.
- No Production Worker or Production D1 migration was touched.