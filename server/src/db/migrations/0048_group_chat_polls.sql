-- Phase 6.6: durable group chat polls.
CREATE TABLE IF NOT EXISTS group_chat_polls (
  id TEXT PRIMARY KEY,
  group_id TEXT NOT NULL,
  message_id TEXT NOT NULL UNIQUE,
  question TEXT NOT NULL CHECK(length(question) BETWEEN 1 AND 180),
  allow_multiple INTEGER NOT NULL DEFAULT 0 CHECK(allow_multiple IN (0, 1)),
  hide_voters INTEGER NOT NULL DEFAULT 0 CHECK(hide_voters IN (0, 1)),
  closes_at INTEGER,
  closed_at INTEGER,
  created_by TEXT NOT NULL,
  created_at INTEGER NOT NULL,
  FOREIGN KEY(group_id) REFERENCES groups(id) ON DELETE CASCADE,
  FOREIGN KEY(message_id) REFERENCES chat_messages(id) ON DELETE CASCADE,
  FOREIGN KEY(created_by) REFERENCES users(id) ON DELETE CASCADE
);
CREATE INDEX IF NOT EXISTS idx_group_chat_polls_group_created
ON group_chat_polls(group_id, created_at DESC);
CREATE TABLE IF NOT EXISTS group_chat_poll_options (
  id TEXT NOT NULL,
  poll_id TEXT NOT NULL,
  position INTEGER NOT NULL CHECK(position BETWEEN 0 AND 5),
  option_text TEXT NOT NULL CHECK(length(option_text) BETWEEN 1 AND 80),
  PRIMARY KEY(poll_id, id),
  UNIQUE(poll_id, position),
  FOREIGN KEY(poll_id) REFERENCES group_chat_polls(id) ON DELETE CASCADE
);
CREATE TABLE IF NOT EXISTS group_chat_poll_votes (
  poll_id TEXT NOT NULL,
  option_id TEXT NOT NULL,
  user_id TEXT NOT NULL,
  created_at INTEGER NOT NULL,
  PRIMARY KEY(poll_id, option_id, user_id),
  FOREIGN KEY(poll_id, option_id) REFERENCES group_chat_poll_options(poll_id, id) ON DELETE CASCADE,
  FOREIGN KEY(user_id) REFERENCES users(id) ON DELETE CASCADE
);
CREATE INDEX IF NOT EXISTS idx_group_chat_poll_votes_user
ON group_chat_poll_votes(poll_id, user_id);