-- 0053_homework_v2_hardening.sql
-- Non-destructive hardening migration for Homework System v2:
--   1. Complete immutable version snapshots & staged Draft-New-Version workflow
--   2. Atomic publish idempotency ledger
--   3. Teacher assignment audit history
--   4. Smart grading explanation traces & teacher-lock safeguard
--   5. Per-page retake feedback for handwritten notebook submissions
--   6. Server-verified content page view tracking
--   7. Real FCM HTTP v1 delivery & retry audit log

-- 1. Staged draft version pointer on homeworks (separate from active published_version_id)
ALTER TABLE homeworks ADD COLUMN draft_version_id TEXT;

-- 2. Complete immutable snapshot metadata on homework_versions
ALTER TABLE homework_versions ADD COLUMN group_id TEXT;
ALTER TABLE homework_versions ADD COLUMN subject_id TEXT;
ALTER TABLE homework_versions ADD COLUMN available_from INTEGER;
ALTER TABLE homework_versions ADD COLUMN published_at INTEGER;
ALTER TABLE homework_versions ADD COLUMN media_urls_json TEXT;
ALTER TABLE homework_versions ADD COLUMN grading_policy_id TEXT;
ALTER TABLE homework_versions ADD COLUMN grading_policy_snapshot_json TEXT;
ALTER TABLE homework_versions ADD COLUMN version_status TEXT NOT NULL DEFAULT 'PUBLISHED';
ALTER TABLE homework_versions ADD COLUMN publish_reason TEXT;
ALTER TABLE homework_versions ADD COLUMN published_by TEXT;
ALTER TABLE homework_versions ADD COLUMN updated_at INTEGER;

UPDATE homework_versions
SET published_at = COALESCE(published_at, created_at),
    published_by = COALESCE(published_by, created_by),
    updated_at = COALESCE(updated_at, created_at)
WHERE published_at IS NULL OR published_by IS NULL OR updated_at IS NULL;

CREATE INDEX IF NOT EXISTS idx_hw_versions_hw_status
  ON homework_versions(homework_id, version_status, version_number DESC);

-- 3. Publish idempotency ledger
CREATE TABLE IF NOT EXISTS homework_publish_idempotency (
    homework_id TEXT NOT NULL,
    version_id TEXT NOT NULL,
    idempotency_key TEXT NOT NULL,
    response_json TEXT NOT NULL,
    created_at INTEGER NOT NULL,
    PRIMARY KEY(homework_id, version_id, idempotency_key),
    FOREIGN KEY(homework_id) REFERENCES homeworks(id) ON DELETE CASCADE
);

-- 4. Teacher assignment governance metadata & audit log
ALTER TABLE teacher_assignments ADD COLUMN assigned_by TEXT;
ALTER TABLE teacher_assignments ADD COLUMN updated_at INTEGER;

CREATE INDEX IF NOT EXISTS idx_teacher_assignments_scope
  ON teacher_assignments(teacher_id, group_id, subject_id);

CREATE TABLE IF NOT EXISTS teacher_assignment_audit_log (
    id TEXT PRIMARY KEY,
    assignment_id TEXT,
    action TEXT NOT NULL,
    teacher_id TEXT NOT NULL,
    group_id TEXT NOT NULL,
    subject_id TEXT NOT NULL,
    actor_id TEXT NOT NULL,
    actor_role TEXT NOT NULL,
    reason TEXT,
    details_json TEXT,
    created_at INTEGER NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_teacher_assignment_audit_teacher
  ON teacher_assignment_audit_log(teacher_id, created_at DESC);

-- 5. Smart grading breakdown traces & teacher lock protection
ALTER TABLE homework_answers ADD COLUMN matched_alternate_text TEXT;
ALTER TABLE homework_answers ADD COLUMN matched_keywords_json TEXT;
ALTER TABLE homework_answers ADD COLUMN achieved_points_json TEXT;
ALTER TABLE homework_answers ADD COLUMN missing_points_json TEXT;
ALTER TABLE homework_answers ADD COLUMN has_semantic_conflict INTEGER NOT NULL DEFAULT 0;
ALTER TABLE homework_answers ADD COLUMN is_teacher_locked INTEGER NOT NULL DEFAULT 0;

-- 6. Handwritten notebook page-level retake instructions
ALTER TABLE homework_handwritten_submissions ADD COLUMN pages_to_retake_json TEXT;

-- 7. Server-verified individual lesson page view tracking (anti-spoofing)
CREATE TABLE IF NOT EXISTS student_content_page_views (
    content_id TEXT NOT NULL,
    student_id TEXT NOT NULL,
    page_id TEXT NOT NULL,
    group_id TEXT NOT NULL,
    first_viewed_at INTEGER NOT NULL,
    last_viewed_at INTEGER NOT NULL,
    view_count INTEGER NOT NULL DEFAULT 1,
    PRIMARY KEY(content_id, student_id, page_id),
    FOREIGN KEY(content_id) REFERENCES contents(id) ON DELETE CASCADE,
    FOREIGN KEY(student_id) REFERENCES users(id) ON DELETE CASCADE
);

CREATE INDEX IF NOT EXISTS idx_student_content_page_views_student
  ON student_content_page_views(student_id, group_id, content_id);

ALTER TABLE student_content_progress ADD COLUMN progress_stage TEXT NOT NULL DEFAULT 'OPENED';
ALTER TABLE student_content_progress ADD COLUMN completion_policy TEXT NOT NULL DEFAULT 'SERVER_VERIFIED_PAGES';
ALTER TABLE student_content_progress ADD COLUMN last_verified_page_id TEXT;

UPDATE student_content_progress
SET progress_stage = CASE
      WHEN is_completed = 1 THEN 'COMPLETED'
      WHEN progress_percent > 0 THEN 'IN_PROGRESS'
      ELSE 'OPENED'
    END
WHERE progress_stage = 'OPENED' AND (is_completed = 1 OR progress_percent > 0);

-- 8. Push notification delivery & retry audit log (FCM HTTP v1)
CREATE TABLE IF NOT EXISTS push_delivery_log (
    id TEXT PRIMARY KEY,
    notification_id TEXT,
    user_id TEXT NOT NULL,
    device_id TEXT,
    event_type TEXT NOT NULL,
    status TEXT NOT NULL,
    provider_message_id TEXT,
    error_code TEXT,
    error_message TEXT,
    attempts INTEGER NOT NULL DEFAULT 1,
    next_retry_at INTEGER,
    created_at INTEGER NOT NULL,
    updated_at INTEGER NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_push_delivery_log_status
  ON push_delivery_log(status, next_retry_at);
CREATE INDEX IF NOT EXISTS idx_push_delivery_log_user
  ON push_delivery_log(user_id, created_at DESC);
