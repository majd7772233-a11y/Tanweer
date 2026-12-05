-- Phase 6.1: authenticated group-chat attachments.
ALTER TABLE chat_messages ADD COLUMN client_nonce TEXT;
CREATE UNIQUE INDEX IF NOT EXISTS idx_chat_messages_group_sender_client_nonce
ON chat_messages(group_id, sender_id, client_nonce)
WHERE client_nonce IS NOT NULL;

CREATE TABLE IF NOT EXISTS group_chat_attachments (
  id TEXT PRIMARY KEY,
  group_id TEXT NOT NULL,
  message_id TEXT NOT NULL UNIQUE,
  media_id TEXT NOT NULL UNIQUE,
  uploader_id TEXT NOT NULL,
  file_name TEXT NOT NULL,
  mime_type TEXT NOT NULL,
  file_size INTEGER NOT NULL CHECK(file_size > 0 AND file_size <= 1800000),
  checksum TEXT NOT NULL CHECK(length(checksum) = 64),
  created_at INTEGER NOT NULL,
  FOREIGN KEY(group_id) REFERENCES groups(id) ON DELETE CASCADE,
  FOREIGN KEY(message_id) REFERENCES chat_messages(id) ON DELETE CASCADE,
  FOREIGN KEY(media_id) REFERENCES media_blobs(id) ON DELETE CASCADE,
  FOREIGN KEY(uploader_id) REFERENCES users(id) ON DELETE CASCADE
);
CREATE INDEX IF NOT EXISTS idx_group_chat_attachments_group_created
ON group_chat_attachments(group_id, created_at DESC);
