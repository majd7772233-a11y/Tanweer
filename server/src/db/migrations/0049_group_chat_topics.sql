-- Phase 6.7: message-anchored group discussion topics.
CREATE TABLE IF NOT EXISTS group_chat_topics (
  id TEXT PRIMARY KEY,
  group_id TEXT NOT NULL,
  root_message_id TEXT NOT NULL,
  title TEXT NOT NULL CHECK(length(title) BETWEEN 3 AND 80),
  created_by TEXT NOT NULL,
  created_at INTEGER NOT NULL,
  last_activity_at INTEGER NOT NULL,
  closed_at INTEGER,
  UNIQUE(group_id, root_message_id),
  FOREIGN KEY(group_id) REFERENCES groups(id) ON DELETE CASCADE,
  FOREIGN KEY(root_message_id) REFERENCES chat_messages(id) ON DELETE CASCADE,
  FOREIGN KEY(created_by) REFERENCES users(id) ON DELETE CASCADE
);
CREATE INDEX IF NOT EXISTS idx_group_chat_topics_group_activity
ON group_chat_topics(group_id, closed_at, last_activity_at DESC);
ALTER TABLE chat_messages ADD COLUMN topic_id TEXT REFERENCES group_chat_topics(id) ON DELETE CASCADE;
CREATE INDEX IF NOT EXISTS idx_chat_messages_group_topic_timeline
ON chat_messages(group_id, topic_id, timestamp ASC, id ASC);