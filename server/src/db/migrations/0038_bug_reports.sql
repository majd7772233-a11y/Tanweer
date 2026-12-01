-- 0038: Private application bug reports, isolated from academic issues/Q&A.
CREATE TABLE IF NOT EXISTS bug_reports (
  id TEXT PRIMARY KEY,
  reporter_id TEXT NOT NULL,
  client_request_id TEXT NOT NULL,
  category TEXT NOT NULL CHECK (category IN ('CRASH', 'UI', 'PERFORMANCE', 'DATA_SYNC', 'LOGIN', 'OTHER')),
  title TEXT NOT NULL,
  description TEXT NOT NULL,
  reproduction_steps TEXT,
  safe_metadata_json TEXT NOT NULL DEFAULT '{}',
  status TEXT NOT NULL DEFAULT 'NEW'
    CHECK (status IN ('NEW', 'TRIAGED', 'INVESTIGATING', 'NEEDS_INFO', 'FIXED', 'VERIFIED', 'CLOSED', 'DUPLICATE')),
  severity TEXT NOT NULL DEFAULT 'NORMAL'
    CHECK (severity IN ('LOW', 'NORMAL', 'HIGH', 'CRITICAL')),
  assigned_to TEXT,
  owner_notes TEXT,
  created_at INTEGER NOT NULL,
  updated_at INTEGER NOT NULL,
  resolved_at INTEGER,
  FOREIGN KEY(reporter_id) REFERENCES users(id) ON DELETE CASCADE,
  FOREIGN KEY(assigned_to) REFERENCES users(id) ON DELETE SET NULL,
  UNIQUE(reporter_id, client_request_id)
);

CREATE INDEX IF NOT EXISTS idx_bug_reports_status_created
  ON bug_reports(status, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_bug_reports_reporter_created
  ON bug_reports(reporter_id, created_at DESC);

CREATE TABLE IF NOT EXISTS bug_report_attachments (
  id TEXT PRIMARY KEY,
  report_id TEXT NOT NULL,
  media_id TEXT NOT NULL,
  uploaded_by TEXT NOT NULL,
  created_at INTEGER NOT NULL,
  FOREIGN KEY(report_id) REFERENCES bug_reports(id) ON DELETE CASCADE,
  FOREIGN KEY(media_id) REFERENCES media_blobs(id) ON DELETE RESTRICT,
  FOREIGN KEY(uploaded_by) REFERENCES users(id) ON DELETE CASCADE,
  UNIQUE(report_id, media_id)
);

CREATE INDEX IF NOT EXISTS idx_bug_report_attachments_media
  ON bug_report_attachments(media_id);
