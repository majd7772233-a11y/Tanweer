-- 0041: Private two-person conversations. Kept separate from group chat rows.
CREATE TABLE IF NOT EXISTS private_conversations (
    id TEXT PRIMARY KEY,
    participant_a_id TEXT NOT NULL,
    participant_b_id TEXT NOT NULL,
    created_at INTEGER NOT NULL,
    updated_at INTEGER NOT NULL,
    last_message_at INTEGER,
    CHECK (participant_a_id < participant_b_id),
    UNIQUE (participant_a_id, participant_b_id),
    FOREIGN KEY (participant_a_id) REFERENCES users(id) ON DELETE CASCADE,
    FOREIGN KEY (participant_b_id) REFERENCES users(id) ON DELETE CASCADE
);

CREATE INDEX IF NOT EXISTS idx_private_conversations_a_recent
ON private_conversations(participant_a_id, last_message_at DESC, updated_at DESC);
CREATE INDEX IF NOT EXISTS idx_private_conversations_b_recent
ON private_conversations(participant_b_id, last_message_at DESC, updated_at DESC);

CREATE TABLE IF NOT EXISTS private_conversation_settings (
    conversation_id TEXT NOT NULL,
    user_id TEXT NOT NULL,
    muted_until INTEGER,
    archived_at INTEGER,
    last_read_at INTEGER NOT NULL DEFAULT 0,
    notifications_enabled INTEGER NOT NULL DEFAULT 1 CHECK (notifications_enabled IN (0, 1)),
    updated_at INTEGER NOT NULL,
    PRIMARY KEY (conversation_id, user_id),
    FOREIGN KEY (conversation_id) REFERENCES private_conversations(id) ON DELETE CASCADE,
    FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE
);

CREATE INDEX IF NOT EXISTS idx_private_settings_user_archive
ON private_conversation_settings(user_id, archived_at, updated_at DESC);

CREATE TABLE IF NOT EXISTS private_messages (
    id TEXT PRIMARY KEY,
    conversation_id TEXT NOT NULL,
    sender_id TEXT NOT NULL,
    body TEXT NOT NULL CHECK (length(trim(body)) BETWEEN 1 AND 4000),
    client_nonce TEXT NOT NULL CHECK (length(client_nonce) BETWEEN 8 AND 128),
    created_at INTEGER NOT NULL,
    edited_at INTEGER,
    deleted_at INTEGER,
    UNIQUE (conversation_id, sender_id, client_nonce),
    FOREIGN KEY (conversation_id) REFERENCES private_conversations(id) ON DELETE CASCADE,
    FOREIGN KEY (sender_id) REFERENCES users(id) ON DELETE CASCADE
);

CREATE INDEX IF NOT EXISTS idx_private_messages_timeline
ON private_messages(conversation_id, created_at DESC, id DESC);
CREATE INDEX IF NOT EXISTS idx_private_messages_sender_recent
ON private_messages(sender_id, created_at DESC);

CREATE TABLE IF NOT EXISTS private_message_receipts (
    message_id TEXT NOT NULL,
    user_id TEXT NOT NULL,
    delivered_at INTEGER,
    read_at INTEGER,
    PRIMARY KEY (message_id, user_id),
    CHECK (read_at IS NULL OR delivered_at IS NOT NULL),
    FOREIGN KEY (message_id) REFERENCES private_messages(id) ON DELETE CASCADE,
    FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE
);

CREATE INDEX IF NOT EXISTS idx_private_receipts_unread
ON private_message_receipts(user_id, read_at, message_id);

CREATE TABLE IF NOT EXISTS private_user_blocks (
    blocker_id TEXT NOT NULL,
    blocked_id TEXT NOT NULL,
    created_at INTEGER NOT NULL,
    PRIMARY KEY (blocker_id, blocked_id),
    CHECK (blocker_id <> blocked_id),
    FOREIGN KEY (blocker_id) REFERENCES users(id) ON DELETE CASCADE,
    FOREIGN KEY (blocked_id) REFERENCES users(id) ON DELETE CASCADE
);

CREATE INDEX IF NOT EXISTS idx_private_blocks_target
ON private_user_blocks(blocked_id, blocker_id);

CREATE TABLE IF NOT EXISTS private_message_reports (
    id TEXT PRIMARY KEY,
    conversation_id TEXT NOT NULL,
    message_id TEXT NOT NULL,
    reporter_id TEXT NOT NULL,
    reason_code TEXT NOT NULL CHECK (reason_code IN ('HARASSMENT', 'BULLYING', 'SPAM', 'INAPPROPRIATE_CONTENT', 'THREATS', 'OTHER')),
    details TEXT CHECK (details IS NULL OR length(details) <= 500),
    status TEXT NOT NULL DEFAULT 'OPEN' CHECK (status IN ('OPEN', 'REVIEWING', 'RESOLVED', 'DISMISSED')),
    created_at INTEGER NOT NULL,
    UNIQUE (message_id, reporter_id),
    FOREIGN KEY (conversation_id) REFERENCES private_conversations(id) ON DELETE CASCADE,
    FOREIGN KEY (message_id) REFERENCES private_messages(id) ON DELETE CASCADE,
    FOREIGN KEY (reporter_id) REFERENCES users(id) ON DELETE CASCADE
);

CREATE INDEX IF NOT EXISTS idx_private_reports_queue
ON private_message_reports(status, created_at ASC);
