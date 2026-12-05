# Phase 6.3 - Group chat pinned messages

**Status:** Implemented and locally verified. Not deployed.

## Behavior

- A group has at most five active pinned user messages.
- The pinned strip is ordered by the server-owned `pinnedAt` timestamp (newest first), with deterministic tie-breaking.
- Pin and unpin actions are authorized by the server. Active group membership is checked for ordinary group roles; privileged school roles follow the existing central authorization policy. The concealed global-owner role is never exposed in API payloads or UI labels.
- Pinning an already-pinned message is idempotent and preserves its original `pinnedAt` value.
- A successful state change records a system event and broadcasts `message_pin_update` with `messageId`, `isPinned`, and canonical `pinnedAt`.
- The API returns the canonical pin timestamp and whether the operation changed state. Reaching the five-pin limit returns `PIN_LIMIT_REACHED` (HTTP 409).
- The client displays a localized, specific limit message rather than a generic action failure.

## Server

- Pin action validates group/message identifiers, message ownership/scope, deletion state, role policy, active membership, and the group chat action rate limit before writing.
- The D1 insert is guarded by a group-scoped count predicate and `INSERT OR IGNORE`; the database write is the authority for enforcing the five-pin cap.
- A duplicate pin request reads and returns the existing timestamp and does not create a second system event or WebSocket broadcast.
- Unpin removes the group/message pin row and emits the matching system event/broadcast only when a row changed.
- The authoritative list endpoint returns no more than five active, non-deleted pins ordered by `pinned_at DESC, message_id ASC`.
- If the realtime broadcast fails, D1 remains authoritative and clients reconcile from the pins endpoint on reconnect.

## Android

- `GroupChatPinActionResult` distinguishes `SUCCESS`, `LIMIT_REACHED`, and `FAILED`.
- The repository validates the response state and canonical timestamp, updates the local pin fields, then refreshes the authoritative group snapshot.
- A `message_pin_update` WebSocket event immediately applies the event fields and triggers a full pins refresh. This also loads older pinned messages that are not present in the most recent chat-history page.
- Room replaces only the pin snapshot for the selected group. Existing cached messages have only `isPinned` and `pinnedAt` updated, preserving receipt counts/status, reactions, attachment metadata, and send state. A pinned message missing from Room is inserted from the authoritative snapshot.
- The pinned strip remains capped at five entries and uses deterministic pin-time ordering.
- Arabic and English strings explain the five-message limit.

## Verification - 2026-12-03

| Check | Result |
|---|---:|
| Server `npm run lint` / TypeScript | PASS |
| Full server Vitest suite | 60 files, 470 tests passed, 0 failed |
| `group-chat-pin-actions.test.ts` | 9/9 passed |
| `group-chat-pins.test.ts` | 4/4 passed |
| Android `:app:testStagingDebugUnitTest` | 96 XML reports, 420 tests, 0 failures, 0 errors, 0 skipped |
| `GroupChatPinnedMessagesDaoTest` | 4 cases passed within the Android suite |
| Android `:app:assembleStagingDebug` | PASS |
| `git diff --check` | PASS (line-ending normalization warnings only) |

## Staging APK

- Path: `app/build/outputs/apk/staging/debug/app-staging-debug.apk`
- Size: 35,029,935 bytes
- SHA-256: `56C459851C62A1BBADCC152CB6A8D54B20B86F4D1B996232261A4827B7CA08DF`

## Limitations and rollout gates

- No live multi-device or physical-device interaction test was run.
- No Worker deployment or remote D1 migration was performed.
- The change remains local and uncommitted.

## Next Phase 6 item

Phase 6.4 transient typing indicators are implemented and locally verified in docs/PHASE_6_4_GROUP_CHAT_TYPING_INDICATOR.md. Continue with group-message @mentions as the next separate feature.
