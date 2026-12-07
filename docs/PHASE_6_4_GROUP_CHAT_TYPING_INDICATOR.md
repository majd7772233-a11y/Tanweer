# Phase 6.4 - Group chat typing indicator

**Status:** Implemented and locally verified. Not deployed.

## Behavior and protocol

- Typing uses two transient WebSocket packets: `typing_start` and `typing_stop`.
- The client sends only the current group identifier and action. It never sends the text being typed, cursor data, or draft contents.
- The Durable Object derives `groupId`, `userId`, and `fullName` from the authenticated socket session; client-supplied identity fields are ignored.
- Every start packet is checked against the socket's send capability and a fresh `getGroupChatSendPermission` result. A member who has been removed, disabled, or changed to a read-only role cannot broadcast a typing indicator.
- Typing packets are handled before persistent chat-message handling and do not enter D1, Room, the system-message history, message receipts, or the durable chat message rate counter.
- Per-socket refreshes are throttled to at least 2.2 seconds. The client refreshes at 2.5-second intervals while the user continues typing.
- Server-side typing expires after 6.5 seconds. The client independently removes a remote indicator after 7 seconds if a stop packet is lost.
- The registry aggregates multiple active sockets for the same `(groupId, userId)`: stopping or disconnecting one device does not send `typing_stop` while another device for that account remains active.
- A typing event is delivered only to other users connected to the same group. It is not delivered to another device belonging to the sender and is never broadcast across groups.
- A delayed permission check cannot resurrect a typing state after a stop packet has already removed that socket's generation.
- Socket `close` and `error`, explicit stop, app background (`ON_STOP`), input clearing, message send, group switch, and chat-connection invalidation all clear the local typing state best-effort.

## Server implementation

- `server/src/realtime/GroupTypingRegistry.ts` stores state in memory only. It has no Durable Object storage or D1 persistence.
- `GroupChatDO` accepts `typing_start` / `typing_stop` as transient actions, rechecks the current send permission, derives identity from the session, and broadcasts to same-group peers only.
- The registry handles TTL, per-socket throttling, multi-device aggregation, disconnect cleanup, and asynchronous start/stop races.
- `shouldDeliverGroupTypingEvent` centralizes recipient filtering so the sender's other devices and all other groups are excluded.

## Android implementation

- `RealtimeChatManager.sendTypingState` sends the typed packet over the current group WebSocket only.
- `TanweerRepository` validates the event group and user identifier and exposes a non-persistent `SharedFlow<GroupChatTypingEvent>`.
- `TanweerViewModel` maintains a transient per-group user list, ignores the current account, deduplicates by user ID, and expires remote names locally.
- Outgoing typing is debounced: first packet is sent immediately, refreshes are limited to 2.5 seconds, and inactivity triggers a stop after the 4.5-second idle threshold.
- `GroupsScreen` displays localized Arabic/English typing text and stops the indicator when the screen is disposed or the app enters `ON_STOP`.
- `GroupChatTypingPolicy` holds the client timing boundaries so they can be unit-tested independently.

## Verification - 2026-12-03

| Check | Result |
|---|---:|
| Server `npm run lint` / TypeScript | PASS |
| Full server Vitest suite | 61 files, 477 tests passed, 0 failed |
| `group-chat-typing.test.ts` | 7/7 passed |
| Android `:app:testStagingDebugUnitTest` | 97 XML reports, 424 tests, 0 failures, 0 errors, 0 skipped |
| `GroupChatTypingPolicyTest` | 4/4 passed |
| Android `:app:assembleStagingDebug` | PASS |
| Arabic and English resource XML | PASS |
| `git diff --check` | PASS (line-ending normalization warnings only) |

## Staging APK

- Path: `app/build/outputs/apk/staging/debug/app-staging-debug.apk`
- Size: 35,032,245 bytes
- SHA-256: `0AF27DC70FCFD82238F203F31DD4992B932ABB974D8FCCAD0903C1960A029F22`

## Limitations and rollout gates

- No live multi-device Durable Object/WebSocket integration test was run. Registry and recipient policy are covered by unit tests, while TypeScript and Android compilation verify the event wiring.
- No physical-device test was performed for background/foreground transitions or typing latency.
- No Worker deployment, remote D1 migration, commit, or push was performed.
- This implementation is an ephemeral presence hint, not delivery/read state and not a guarantee that the peer is actively looking at the conversation.

## Next Phase 6 item

Proceed to group-message `@mentions` as the next separate feature. Keep mention resolution server-authoritative, group-scoped, and based on active members; do not expose hidden owner roles or allow client-supplied arbitrary user IDs to create notifications.