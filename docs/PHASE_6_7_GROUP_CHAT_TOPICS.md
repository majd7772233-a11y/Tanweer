# Phase 6.7 — Group chat discussion topics

**Status:** Implemented and locally verified as part of the complete Phase 6 package. No Staging D1 apply or Worker deployment was performed in this verification run.

## Behavior

- A group member can start a named discussion from a persisted, non-deleted message in the group's main timeline. A root message can have only one discussion topic.
- Titles are normalized and restricted to 3–80 characters. The topic list is scoped to the active group and shows the root-message preview, reply count, last activity, and closed state.
- Opening a topic loads its own chronological reply thread. Topic replies are stored in the existing `chat_messages` table with a `topic_id`; they are not mixed into the main chat timeline, general message search, or main pinned-message list.
- A topic reply uses the same active-member check, group send policy, rate limit, message text validation, reply-target validation, selected-member mention validation, canonical mention snapshot, and message recipient snapshot as ordinary group messages.
- A topic can be closed by its creator or an authorized moderator/staff role. Closed topics remain readable but reject new messages at both the handler and conditional database insert.
- The thread exposes the latest 100 replies in chronological order. This bounds the initial thread payload; older-reply pagination is not implemented in this feature increment.
- WebSocket deliveries retain `topicId`. The Android repository stores topic replies in a topic-scoped Room query and treats duplicate REST/WebSocket deliveries as already persisted, so a reply count is increased only for a genuinely new Room message.
- Arabic and English UI strings cover topic creation, listing, thread, replies, close state, and empty states.

## Server contracts

- `GET /api/v1/groups/{groupId}/topics`
- `POST /api/v1/groups/{groupId}/topics`
- `GET /api/v1/groups/{groupId}/topics/{topicId}/messages`
- `POST /api/v1/groups/{groupId}/topics/{topicId}/messages`
- `POST /api/v1/groups/{groupId}/topics/{topicId}/close`
- Requests are bound to the route's group and topic. The root must be a live `USER` message in that group's main timeline, and a reply target must belong to the topic or be its root.
- Topic/message persistence is group-scoped and idempotent. A message-ID replay whose topic identity differs is a conflict. Snapshot and mention SQL guards match `topic_id` as part of the persisted identity.
- Topic create/send/close use the existing group-chat action rate limit. List/read requires active membership; mutating operations also enforce the group's existing write policy.

## Storage and local cache

- `0049_group_chat_topics.sql` creates `group_chat_topics`, enforces one topic per `(group_id, root_message_id)`, cascades deletion with the group/root/creator, adds `chat_messages.topic_id`, and adds the group/topic timeline index.
- Room migration `28 -> 29` adds nullable `topicId` to cached messages and creates `cached_group_chat_topics`.
- `GroupChatTopicDao` owns the topic cache and activity/count/closed-state updates. `ChatDao.getMessages()` now returns only main-timeline messages; `getTopicMessages()` is the dedicated thread source.
- Message reads/receipt updates are applied when the topic thread is loaded. Incoming topic WebSocket messages are marked delivered only after a new local insert; they are not incorrectly marked read merely because the main group screen is open.

## Verification record — 2026-12-04

- Server tests cover title constraints, membership gating, root existence, unique-root collision, group write policy, list mapping, creator/moderator close policy, topic identity replay, and SQL placeholder/value alignment for `topic_id` in mention/recipient snapshots.
- `npm run types`: PASS; full server suite: 64 files / 505 tests passed, 0 failed (includes 7 topic tests and the additional topic-identity/SQL-bind tests).
- SQLite replay: all 48 migrations through `0050_group_chat_voice_notes.sql` passed on a fresh database with foreign keys enabled; topic/poll table and topic/audio column assertions passed.
- Android Room migration test upgrades the legacy v1 database to Room v30, verifies the topic table/columns, checks insert-if-absent idempotency for a topic reply, and preserves old daily-plan/outbox data.
- Android: 97 XML reports / 424 unit tests / 0 failures / 0 errors / 0 skipped; `:app:assembleStagingDebug`: PASS.

## Limitations and rollout gates

- No emulator, physical-device, or multi-device acceptance is claimed.
- No Staging/Production D1 migration apply or Worker deployment is part of this implementation checkpoint. Migrations 0049 and 0050 must be applied together only after the entire Phase 6 package is reviewed and the user authorizes rollout.
- Older topic-reply pagination, topic unread badges, and real-time topic typing indicators remain outside this increment.
## Consolidated Phase 6 Staging rollout

After the full Phase 6 verification and pushed completion commit `f9cbe8e`, D1 migrations `0049_group_chat_topics.sql` and `0050_group_chat_voice_notes.sql` were applied successfully to Staging. Worker `tanweer-staging` was deployed as version `a183e8da-b271-4a47-8b9b-b7b46ffebd9a`; its `/api/v1/health` endpoint returned HTTP 200. The full record is in `PHASE_6_GROUP_CHAT_FEATURES.md`. No Production deployment occurred.