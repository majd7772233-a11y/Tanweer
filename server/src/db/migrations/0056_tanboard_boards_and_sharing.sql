-- 0056_tanboard_boards_and_sharing.sql
-- TanBoard integrated whiteboard persistence, live classroom share sessions,
-- participant permissions, and ordered collaborative operations log.

CREATE TABLE IF NOT EXISTS tanboard_boards (
    id TEXT PRIMARY KEY,
    owner_id TEXT NOT NULL,
    group_id TEXT,
    subject_id TEXT,
    title TEXT NOT NULL,
    snapshot_json TEXT NOT NULL DEFAULT '{}',
    page_count INTEGER NOT NULL DEFAULT 1,
    version INTEGER NOT NULL DEFAULT 1,
    is_archived INTEGER NOT NULL DEFAULT 0,
    created_at INTEGER NOT NULL,
    updated_at INTEGER NOT NULL,
    FOREIGN KEY (owner_id) REFERENCES users(id) ON DELETE CASCADE
);

CREATE INDEX IF NOT EXISTS idx_tanboard_boards_owner
    ON tanboard_boards(owner_id, is_archived, updated_at DESC);
CREATE INDEX IF NOT EXISTS idx_tanboard_boards_group_subject
    ON tanboard_boards(group_id, subject_id, updated_at DESC);

CREATE TABLE IF NOT EXISTS tanboard_share_sessions (
    id TEXT PRIMARY KEY,
    board_id TEXT NOT NULL,
    group_id TEXT NOT NULL,
    subject_id TEXT NOT NULL,
    host_user_id TEXT NOT NULL,
    mode TEXT NOT NULL CHECK (mode IN ('VIEW_ONLY', 'INTERACTIVE', 'COLLABORATIVE')),
    status TEXT NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE', 'CLOSED')),
    join_code TEXT NOT NULL,
    last_seq INTEGER NOT NULL DEFAULT 0,
    created_at INTEGER NOT NULL,
    closed_at INTEGER,
    updated_at INTEGER NOT NULL,
    FOREIGN KEY (board_id) REFERENCES tanboard_boards(id) ON DELETE CASCADE,
    FOREIGN KEY (host_user_id) REFERENCES users(id) ON DELETE CASCADE
);

CREATE INDEX IF NOT EXISTS idx_tanboard_sessions_group_status
    ON tanboard_share_sessions(group_id, status, updated_at DESC);
CREATE INDEX IF NOT EXISTS idx_tanboard_sessions_board
    ON tanboard_share_sessions(board_id, status);
CREATE UNIQUE INDEX IF NOT EXISTS idx_tanboard_sessions_active_code
    ON tanboard_share_sessions(join_code) WHERE status = 'ACTIVE';

CREATE TABLE IF NOT EXISTS tanboard_session_participants (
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

CREATE TABLE IF NOT EXISTS tanboard_ops (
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
