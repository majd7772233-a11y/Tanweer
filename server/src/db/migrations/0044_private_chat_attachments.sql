-- Private chat attachments use a conversation-scoped authorization path.
CREATE TABLE IF NOT EXISTS private_chat_attachments (
    id TEXT PRIMARY KEY,
    conversation_id TEXT NOT NULL,
    message_id TEXT NOT NULL UNIQUE,
    media_id TEXT NOT NULL UNIQUE,
    uploader_id TEXT NOT NULL,
    file_name TEXT NOT NULL CHECK (length(file_name) BETWEEN 1 AND 120),
    mime_type TEXT NOT NULL CHECK (mime_type IN ('image/jpeg', 'image/png', 'image/webp', 'image/gif', 'application/pdf')),
    file_size INTEGER NOT NULL CHECK (file_size BETWEEN 1 AND 1800000),
    checksum TEXT NOT NULL CHECK (length(checksum) = 64),
    created_at INTEGER NOT NULL,
    deleted_at INTEGER,
    FOREIGN KEY (conversation_id) REFERENCES private_conversations(id) ON DELETE CASCADE,
    FOREIGN KEY (message_id) REFERENCES private_messages(id) ON DELETE CASCADE,
    FOREIGN KEY (media_id) REFERENCES media_blobs(id) ON DELETE CASCADE,
    FOREIGN KEY (uploader_id) REFERENCES users(id) ON DELETE CASCADE
);
CREATE INDEX IF NOT EXISTS idx_private_chat_attachments_conversation
ON private_chat_attachments(conversation_id, created_at DESC);
