-- 0037: Auditable, staged profile changes.
CREATE TABLE IF NOT EXISTS profile_change_requests (
  id TEXT PRIMARY KEY,
  requester_id TEXT NOT NULL,
  group_id TEXT,
  request_type TEXT NOT NULL CHECK (request_type IN ('PERSONAL_PROFILE', 'ACADEMIC_TRANSFER')),
  current_values_json TEXT NOT NULL,
  proposed_values_json TEXT NOT NULL,
  reason TEXT NOT NULL,
  assigned_teacher_id TEXT,
  escalation_reason TEXT,
  status TEXT NOT NULL DEFAULT 'PENDING_ADMIN'
    CHECK (status IN ('PENDING_TEACHER', 'PENDING_ADMIN', 'APPLYING', 'APPLIED', 'REJECTED', 'NEEDS_INFO', 'CANCELLED')),
  final_note TEXT,
  created_at INTEGER NOT NULL,
  updated_at INTEGER NOT NULL,
  resolved_at INTEGER,
  FOREIGN KEY(requester_id) REFERENCES users(id) ON DELETE CASCADE,
  FOREIGN KEY(assigned_teacher_id) REFERENCES users(id) ON DELETE SET NULL
);

CREATE INDEX IF NOT EXISTS idx_profile_change_requests_requester_created
  ON profile_change_requests(requester_id, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_profile_change_requests_teacher_status
  ON profile_change_requests(assigned_teacher_id, status, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_profile_change_requests_status_created
  ON profile_change_requests(status, created_at DESC);

CREATE TABLE IF NOT EXISTS profile_change_approvals (
  id TEXT PRIMARY KEY,
  request_id TEXT NOT NULL,
  stage TEXT NOT NULL CHECK (stage IN ('TEACHER', 'ADMIN')),
  approver_id TEXT NOT NULL,
  decision TEXT NOT NULL CHECK (decision IN ('APPROVED', 'REJECTED', 'NEEDS_INFO')),
  reason TEXT,
  created_at INTEGER NOT NULL,
  FOREIGN KEY(request_id) REFERENCES profile_change_requests(id) ON DELETE CASCADE,
  FOREIGN KEY(approver_id) REFERENCES users(id) ON DELETE RESTRICT,
  UNIQUE(request_id, stage)
);

CREATE INDEX IF NOT EXISTS idx_profile_change_approvals_request
  ON profile_change_approvals(request_id, created_at);
