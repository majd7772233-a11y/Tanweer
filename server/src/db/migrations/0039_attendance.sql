-- 0039: Optional class-scoped attendance. Missing settings are disabled.
CREATE TABLE IF NOT EXISTS attendance_settings (
  group_id TEXT PRIMARY KEY,
  is_enabled INTEGER NOT NULL DEFAULT 0 CHECK (is_enabled IN (0, 1)),
  timezone TEXT NOT NULL DEFAULT 'Asia/Aden',
  updated_by TEXT,
  created_at INTEGER NOT NULL,
  updated_at INTEGER NOT NULL,
  FOREIGN KEY(group_id) REFERENCES groups(id) ON DELETE CASCADE,
  FOREIGN KEY(updated_by) REFERENCES users(id) ON DELETE SET NULL
);

-- Old class groups begin disabled. Newly created groups without a setting row
-- are also disabled by the read/check-in policies.
INSERT OR IGNORE INTO attendance_settings
  (group_id, is_enabled, timezone, updated_by, created_at, updated_at)
SELECT id, 0, 'Asia/Aden', NULL, created_at, created_at
FROM groups
WHERE UPPER(type) = 'CLASS';

CREATE TABLE IF NOT EXISTS attendance_setting_events (
  id TEXT PRIMARY KEY,
  group_id TEXT NOT NULL,
  is_enabled INTEGER NOT NULL CHECK (is_enabled IN (0, 1)),
  changed_by TEXT NOT NULL,
  changed_at INTEGER NOT NULL,
  FOREIGN KEY(group_id) REFERENCES groups(id) ON DELETE CASCADE,
  FOREIGN KEY(changed_by) REFERENCES users(id) ON DELETE RESTRICT
);

CREATE INDEX IF NOT EXISTS idx_attendance_setting_events_group_time
  ON attendance_setting_events(group_id, changed_at DESC);

CREATE TABLE IF NOT EXISTS attendance_records (
  id TEXT PRIMARY KEY,
  group_id TEXT NOT NULL,
  student_id TEXT NOT NULL,
  attendance_date TEXT NOT NULL,
  status TEXT NOT NULL CHECK (status IN ('PRESENT', 'ABSENT', 'EXCUSED')),
  checked_in_at INTEGER,
  source TEXT NOT NULL CHECK (source IN ('STUDENT_CHECK_IN', 'TEACHER_CORRECTION')),
  updated_by TEXT,
  created_at INTEGER NOT NULL,
  updated_at INTEGER NOT NULL,
  FOREIGN KEY(group_id) REFERENCES groups(id) ON DELETE CASCADE,
  FOREIGN KEY(student_id) REFERENCES users(id) ON DELETE CASCADE,
  FOREIGN KEY(updated_by) REFERENCES users(id) ON DELETE SET NULL,
  UNIQUE(group_id, student_id, attendance_date),
  CHECK (length(attendance_date) = 10)
);

CREATE INDEX IF NOT EXISTS idx_attendance_records_group_date
  ON attendance_records(group_id, attendance_date, student_id);

CREATE INDEX IF NOT EXISTS idx_attendance_records_student_date
  ON attendance_records(student_id, attendance_date DESC);
