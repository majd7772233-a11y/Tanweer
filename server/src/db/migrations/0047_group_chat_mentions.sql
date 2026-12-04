-- Phase 6.5: group-scoped mention records and one in-app notification per message/member.
ALTER TABLE user_notifications ADD COLUMN group_id TEXT REFERENCES groups(id) ON DELETE CASCADE;
ALTER TABLE chat_messages ADD COLUMN mention_user_ids_json TEXT NOT NULL DEFAULT '[]';

CREATE TABLE IF NOT EXISTS group_chat_mentions (
  message_id TEXT NOT NULL,
  group_id TEXT NOT NULL,
  mentioned_user_id TEXT NOT NULL,
  sender_id TEXT NOT NULL,
  created_at INTEGER NOT NULL,
  PRIMARY KEY(message_id, mentioned_user_id),
  FOREIGN KEY(message_id) REFERENCES chat_messages(id) ON DELETE CASCADE,
  FOREIGN KEY(group_id) REFERENCES groups(id) ON DELETE CASCADE,
  FOREIGN KEY(mentioned_user_id) REFERENCES users(id) ON DELETE CASCADE,
  FOREIGN KEY(sender_id) REFERENCES users(id) ON DELETE CASCADE
);
CREATE INDEX IF NOT EXISTS idx_group_chat_mentions_recipient_created
ON group_chat_mentions(mentioned_user_id, created_at DESC);
CREATE UNIQUE INDEX IF NOT EXISTS idx_user_notifications_group_mention
ON user_notifications(user_id, related_id)
WHERE type = 'GROUP_CHAT_MENTION' AND related_id IS NOT NULL;