-- 0040: Group chat foundation. Existing message rows are preserved.
ALTER TABLE chat_messages ADD COLUMN reply_to_message_id TEXT;
ALTER TABLE chat_messages ADD COLUMN edited_at INTEGER;
ALTER TABLE chat_messages ADD COLUMN deleted_at INTEGER;
ALTER TABLE chat_messages ADD COLUMN message_type TEXT NOT NULL DEFAULT 'USER';
ALTER TABLE chat_messages ADD COLUMN recipients_snapshotted_at INTEGER;
UPDATE chat_messages SET recipients_snapshotted_at = timestamp WHERE recipients_snapshotted_at IS NULL;

CREATE INDEX IF NOT EXISTS idx_chat_reply_parent
ON chat_messages(group_id, reply_to_message_id);
CREATE INDEX IF NOT EXISTS idx_chat_messages_timeline
ON chat_messages(group_id, timestamp DESC, id);

-- One receipt row per recipient installation, frozen when the message is sent.
-- device_id is deliberately not a FK: revoking an installation must not rewrite history.
CREATE TABLE IF NOT EXISTS chat_message_recipients (
    message_id TEXT NOT NULL,
    user_id TEXT NOT NULL,
    device_id TEXT NOT NULL,
    read_receipts_enabled INTEGER NOT NULL DEFAULT 1,
    delivered_at INTEGER,
    read_at INTEGER,
    PRIMARY KEY (message_id, user_id, device_id),
    FOREIGN KEY (message_id) REFERENCES chat_messages(id) ON DELETE CASCADE,
    FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE
);

CREATE INDEX IF NOT EXISTS idx_chat_receipts_user_unread
ON chat_message_recipients(user_id, read_at, message_id);
CREATE INDEX IF NOT EXISTS idx_chat_receipts_message
ON chat_message_recipients(message_id, delivered_at, read_at);

CREATE TABLE IF NOT EXISTS chat_message_reactions (
    message_id TEXT NOT NULL,
    user_id TEXT NOT NULL,
    emoji TEXT NOT NULL,
    created_at INTEGER NOT NULL,
    PRIMARY KEY (message_id, user_id, emoji),
    FOREIGN KEY (message_id) REFERENCES chat_messages(id) ON DELETE CASCADE,
    FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE
);

CREATE INDEX IF NOT EXISTS idx_chat_reactions_message
ON chat_message_reactions(message_id, created_at);

CREATE TABLE IF NOT EXISTS chat_message_edits (
    id TEXT PRIMARY KEY,
    message_id TEXT NOT NULL,
    actor_id TEXT NOT NULL,
    previous_text TEXT NOT NULL,
    updated_text TEXT NOT NULL,
    edited_at INTEGER NOT NULL,
    FOREIGN KEY (message_id) REFERENCES chat_messages(id) ON DELETE CASCADE,
    FOREIGN KEY (actor_id) REFERENCES users(id) ON DELETE CASCADE
);

CREATE INDEX IF NOT EXISTS idx_chat_edits_message
ON chat_message_edits(message_id, edited_at ASC);

CREATE TABLE IF NOT EXISTS chat_group_events (
    id TEXT PRIMARY KEY,
    group_id TEXT NOT NULL,
    event_type TEXT NOT NULL,
    actor_id TEXT,
    target_user_id TEXT,
    payload_json TEXT NOT NULL DEFAULT '{}',
    created_at INTEGER NOT NULL,
    FOREIGN KEY (group_id) REFERENCES groups(id) ON DELETE CASCADE,
    FOREIGN KEY (actor_id) REFERENCES users(id) ON DELETE SET NULL,
    FOREIGN KEY (target_user_id) REFERENCES users(id) ON DELETE SET NULL
);

CREATE INDEX IF NOT EXISTS idx_chat_group_events_timeline
ON chat_group_events(group_id, created_at DESC, id);

CREATE TABLE IF NOT EXISTS chat_user_settings (
    user_id TEXT PRIMARY KEY,
    read_receipts_enabled INTEGER NOT NULL DEFAULT 1,
    notifications_enabled INTEGER NOT NULL DEFAULT 1,
    updated_at INTEGER NOT NULL DEFAULT 0,
    FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE
);


CREATE TABLE IF NOT EXISTS chat_message_pins (
    group_id TEXT NOT NULL,
    message_id TEXT NOT NULL,
    pinned_by TEXT NOT NULL,
    pinned_at INTEGER NOT NULL,
    PRIMARY KEY (group_id, message_id),
    FOREIGN KEY (group_id) REFERENCES groups(id) ON DELETE CASCADE,
    FOREIGN KEY (message_id) REFERENCES chat_messages(id) ON DELETE CASCADE,
    FOREIGN KEY (pinned_by) REFERENCES users(id) ON DELETE CASCADE
);

CREATE INDEX IF NOT EXISTS idx_chat_message_pins_group
ON chat_message_pins(group_id, pinned_at DESC);
