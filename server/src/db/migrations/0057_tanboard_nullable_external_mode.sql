-- 0057_tanboard_nullable_external_mode.sql
-- Makes tanboard_share_sessions.mode nullable so external Spahboard gateway rooms
-- do NOT store a guessed/defaulted Tanweer mode (e.g. VIEW_ONLY). Spahboard's own UI
-- is the sole authority for VIEW_ONLY / INTERACTIVE / COLLABORATIVE modes.
--
-- SAFETY / DATA PRESERVATION:
-- In SQLite / Cloudflare D1, PRAGMA defer_foreign_keys = ON does NOT suppress
-- ON DELETE CASCADE triggers fired by DROP TABLE on a parent table. Dropping
-- tanboard_share_sessions while tanboard_session_participants and tanboard_ops
-- still reference it silently deletes all child rows.
-- Therefore this migration backs up both child tables, drops them before dropping
-- the parent, rebuilds tanboard_share_sessions with nullable mode, recreates all
-- tables, foreign keys, CHECK constraints, and indexes, restores every row verbatim,
-- and drops the temporary backup tables.
--
-- Inventory of tables referencing tanboard_share_sessions(id):
--   - tanboard_session_participants (ON DELETE CASCADE)
--   - tanboard_ops (ON DELETE CASCADE)
-- NOTE: Do NOT apply to remote production D1 or deploy Worker without explicit approval.

CREATE TABLE _backup_0057_tanboard_session_participants AS
SELECT session_id, user_id, role, permission, joined_at, last_seen_at, left_at
FROM tanboard_session_participants;

CREATE TABLE _backup_0057_tanboard_ops AS
SELECT id, session_id, board_id, seq, client_op_id, author_id, op_type, payload_json, base_version, created_at
FROM tanboard_ops;

DROP TABLE tanboard_session_participants;
DROP TABLE tanboard_ops;

CREATE TABLE tanboard_share_sessions_new (
    id TEXT PRIMARY KEY,
    board_id TEXT NOT NULL,
    group_id TEXT NOT NULL,
    subject_id TEXT NOT NULL,
    host_user_id TEXT NOT NULL,
    teacher_name TEXT NOT NULL DEFAULT '',
    group_name TEXT NOT NULL DEFAULT '',
    mode TEXT NULL CHECK (mode IS NULL OR mode IN ('VIEW_ONLY', 'INTERACTIVE', 'COLLABORATIVE')),
    status TEXT NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE', 'CLOSED', 'EXPIRED')),
    join_code TEXT NOT NULL,
    external_provider TEXT NOT NULL DEFAULT 'spahboard-meeting',
    external_room_code TEXT,
    external_share_url TEXT,
    last_seq INTEGER NOT NULL DEFAULT 0,
    expires_at INTEGER,
    created_at INTEGER NOT NULL,
    closed_at INTEGER,
    updated_at INTEGER NOT NULL,
    FOREIGN KEY (board_id) REFERENCES tanboard_boards(id) ON DELETE CASCADE,
    FOREIGN KEY (host_user_id) REFERENCES users(id) ON DELETE CASCADE
);

INSERT INTO tanboard_share_sessions_new (
    id, board_id, group_id, subject_id, host_user_id, teacher_name, group_name,
    mode, status, join_code, external_provider, external_room_code, external_share_url,
    last_seq, expires_at, created_at, closed_at, updated_at
)
SELECT
    id, board_id, group_id, subject_id, host_user_id, teacher_name, group_name,
    mode, status, join_code, external_provider, external_room_code, external_share_url,
    last_seq, expires_at, created_at, closed_at, updated_at
FROM tanboard_share_sessions;

DROP TABLE tanboard_share_sessions;
ALTER TABLE tanboard_share_sessions_new RENAME TO tanboard_share_sessions;

CREATE INDEX IF NOT EXISTS idx_tanboard_sessions_group_status
    ON tanboard_share_sessions(group_id, status, updated_at DESC);
CREATE INDEX IF NOT EXISTS idx_tanboard_sessions_board
    ON tanboard_share_sessions(board_id, status);
CREATE UNIQUE INDEX IF NOT EXISTS idx_tanboard_sessions_active_code
    ON tanboard_share_sessions(join_code) WHERE status = 'ACTIVE';
CREATE UNIQUE INDEX IF NOT EXISTS idx_tanboard_sessions_active_external_room
    ON tanboard_share_sessions(external_provider, external_room_code)
    WHERE status = 'ACTIVE' AND external_room_code IS NOT NULL;

CREATE TABLE tanboard_session_participants (
    session_id TEXT NOT NULL,
    user_id TEXT NOT NULL,
    role TEXT NOT NULL,
    permission TEXT NOT NULL CHECK (permission IN ('VIEW', 'EDIT')),
    joined_at INTEGER NOT NULL,
    last_seen_at INTEGER NOT NULL,
    left_at INTEGER,
    PRIMARY KEY (session_id, user_id),
    FOREIGN KEY (session_id) REFERENCES tanboard_share_sessions(id) ON DELETE CASCADE,
    FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE
);

CREATE INDEX IF NOT EXISTS idx_tanboard_participants_user
    ON tanboard_session_participants(user_id, last_seen_at DESC);

CREATE TABLE tanboard_ops (
    id TEXT PRIMARY KEY,
    session_id TEXT NOT NULL,
    board_id TEXT NOT NULL,
    seq INTEGER NOT NULL,
    client_op_id TEXT NOT NULL,
    author_id TEXT NOT NULL,
    op_type TEXT NOT NULL,
    payload_json TEXT NOT NULL,
    base_version INTEGER NOT NULL DEFAULT 1,
    created_at INTEGER NOT NULL,
    FOREIGN KEY (session_id) REFERENCES tanboard_share_sessions(id) ON DELETE CASCADE,
    FOREIGN KEY (board_id) REFERENCES tanboard_boards(id) ON DELETE CASCADE,
    FOREIGN KEY (author_id) REFERENCES users(id) ON DELETE CASCADE
);

CREATE UNIQUE INDEX IF NOT EXISTS idx_tanboard_ops_session_seq
    ON tanboard_ops(session_id, seq);
CREATE UNIQUE INDEX IF NOT EXISTS idx_tanboard_ops_session_client_op
    ON tanboard_ops(session_id, client_op_id);
CREATE INDEX IF NOT EXISTS idx_tanboard_ops_board_created
    ON tanboard_ops(board_id, created_at DESC);

INSERT INTO tanboard_session_participants (
    session_id, user_id, role, permission, joined_at, last_seen_at, left_at
)
SELECT session_id, user_id, role, permission, joined_at, last_seen_at, left_at
FROM _backup_0057_tanboard_session_participants;

INSERT INTO tanboard_ops (
    id, session_id, board_id, seq, client_op_id, author_id, op_type, payload_json, base_version, created_at
)
SELECT id, session_id, board_id, seq, client_op_id, author_id, op_type, payload_json, base_version, created_at
FROM _backup_0057_tanboard_ops;

DROP TABLE _backup_0057_tanboard_session_participants;
DROP TABLE _backup_0057_tanboard_ops;
