# Phase 6.6 - Group chat polls

**Status:** Implemented and locally verified as part of the complete Phase 6 feature set. Rollout remains gated on all Phase 6.1–6.8 checks passing together. No deployment is authorized by this implementation record.

## User behavior

- A group member can open polls from the group-chat toolbar; each `POLL` timeline message also has a direct **View poll and vote** action.
- Poll creation supports a question and two to six editable options, single-choice or multiple-choice voting, and an optional hidden-voter setting.
- Members can change a vote. For multiple-choice polls, clearing every selected option withdraws the member's current choices.
- The poll view shows option counts and, only when voter names are not hidden, a bounded list of voter names.
- Polls can be closed by their creator or an authorized group moderator. Closed or expired polls become read-only.
- The dialog refreshes its data every 15 seconds while open so other members' votes appear without reopening it.
- Arabic and English strings cover the poll composer, choices, vote counts, privacy hint, close action and timeline entry point.

## Server contracts and security

- `GET /api/v1/groups/{groupId}/polls`
- `POST /api/v1/groups/{groupId}/polls`
- `POST /api/v1/groups/{groupId}/polls/{pollId}/vote`
- `POST /api/v1/groups/{groupId}/polls/{pollId}/close`
- All handlers require active group membership. Poll creation is subject to the group's existing message-send permission, and mutating actions use the group chat action rate limit.
- The shared draft validator trims text, enforces question/option length, accepts two to six non-empty options, rejects duplicate options case-insensitively, and restricts optional close times to the next 30 days.
- Vote validation enforces poll ownership of option IDs, one option for single-choice polls, unique selections and the six-option limit.
- Vote replacement is performed as a D1 batch. Both delete and insert statements are guarded by an open-poll predicate, so a vote cannot be inserted after a close/expiry transition.
- Poll close is limited to its creator or a group moderator/authorized staff role, and close actions are rate-limited.
- Voter names for hidden polls are excluded at query time on the server. They are not merely hidden by the Android UI.
- Poll listing uses three batched D1 reads rather than per-option N+1 queries; visible voter names are limited to 30 per option.

## Database migration

- `0048_group_chat_polls.sql` creates group-scoped poll, option and vote tables with foreign keys and uniqueness constraints.
- Each poll is associated with its timeline message. Deleting the source message removes the related poll data through the database relations.
- The single-vote uniqueness key prevents duplicate votes for the same user/option.

## Verification - 2026-12-04

| Check | Result |
|---|---:|
| Server `npm run types` | PASS |
| Full server Vitest suite | 63 files, 493 tests passed, 0 failed |
| `group-chat-polls.test.ts` | 6/6 validation tests passed |
| Android `:app:compileStagingDebugKotlin` | PASS |
| Android `:app:testStagingDebugUnitTest` | 97 XML reports, 424 tests, 0 failures, 0 errors, 0 skipped |
| Android `:app:assembleStagingDebug` | PASS |
| SQLite replay of migrations 0047/0048, hidden-voter query and closed-poll guard | PASS |
| Worker `wrangler deploy --dry-run --env staging` | PASS |

## Rollout notes and limits

- Migration 0048 follows 0047 in the consolidated Phase 6 rollout sequence. Confirm the complete pending migration set before applying any Phase 6 schema changes.
- Poll refresh is periodic (15 seconds), not a push/WebSocket event. Immediate cross-device poll updates can be added later without changing vote persistence correctness.
- No physical-device test was performed for simultaneous voting or dialog refresh latency.
- Discussion topics and voice notes are implemented in the Phase 6.7 and Phase 6.8 records. All eight Phase 6 items are gated as one rollout package.