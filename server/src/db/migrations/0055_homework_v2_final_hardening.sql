-- 0055_homework_v2_final_hardening.sql
-- Final security & production readiness hardening for Homework System v2:
--   1. Server-synced user notification preferences (`notify_homework`, `notify_exams`, `notify_schedule`)
--   2. Atomic homework publish claim lock & failure audit columns on `homeworks`
--   3. Snapshot completeness tracking on `homework_versions` (no silent mutable fallback)
--   4. Single-use `consumed_at` on `lesson_page_view_receipts` and proof version tracking on `student_content_page_views`
--   5. Honest demotion of all legacy pre-receipt `student_content_progress` records (including viewed_pages_count == total_pages_count)
--   6. Persistent cron execution audit log (`cron_execution_log`)

-- 1. Notification preferences stored server-side per user
ALTER TABLE users ADD COLUMN notify_homework INTEGER NOT NULL DEFAULT 1;
ALTER TABLE users ADD COLUMN notify_exams INTEGER NOT NULL DEFAULT 1;
ALTER TABLE users ADD COLUMN notify_schedule INTEGER NOT NULL DEFAULT 1;

-- 2. Atomic publish lock & failure tracking on homeworks
ALTER TABLE homeworks ADD COLUMN publish_lock_token TEXT;
ALTER TABLE homeworks ADD COLUMN publish_lock_expires_at INTEGER;
ALTER TABLE homeworks ADD COLUMN publish_failure_reason TEXT;
ALTER TABLE homeworks ADD COLUMN publish_failed_at INTEGER;
CREATE INDEX IF NOT EXISTS idx_homeworks_publish_lock
  ON homeworks(publish_lock_token, publish_lock_expires_at);

-- 3. Historical version immutability completeness flag
ALTER TABLE homework_versions ADD COLUMN snapshot_completeness TEXT NOT NULL DEFAULT 'COMPLETE';
UPDATE homework_versions
SET snapshot_completeness = 'LEGACY_INCOMPLETE'
WHERE group_id IS NULL
   OR subject_id IS NULL
   OR grading_policy_snapshot_json IS NULL
   OR snapshot_json IS NULL;

-- 4. Single-use lesson page view receipt consumption & proof provenance
ALTER TABLE lesson_page_view_receipts ADD COLUMN consumed_at INTEGER;
CREATE INDEX IF NOT EXISTS idx_lesson_page_view_receipts_consumed
  ON lesson_page_view_receipts(receipt_id, consumed_at);

ALTER TABLE student_content_page_views ADD COLUMN receipt_id TEXT;
ALTER TABLE student_content_page_views ADD COLUMN proof_version INTEGER NOT NULL DEFAULT 0;
CREATE INDEX IF NOT EXISTS idx_student_content_page_views_verified
  ON student_content_page_views(content_id, student_id, proof_version);

-- 5. Demote ALL legacy unverified lesson progress records (even where viewed_pages_count == total_pages_count)
UPDATE student_content_progress
SET is_completed = 0,
    completed_at = NULL,
    viewed_pages_count = 0,
    progress_percent = 0,
    completion_method = NULL,
    progress_stage = 'LEGACY_UNVERIFIED',
    completion_policy = 'LEGACY_UNVERIFIED_PAGES'
WHERE NOT EXISTS (
  SELECT 1 FROM student_content_page_views spv
  WHERE spv.content_id = student_content_progress.content_id
    AND spv.student_id = student_content_progress.student_id
    AND COALESCE(spv.proof_version, 0) >= 2
    AND spv.receipt_id IS NOT NULL
)
  AND (
    is_completed = 1
    OR viewed_pages_count > 0
    OR progress_percent > 0
    OR COALESCE(completion_policy, '') != 'LEGACY_UNVERIFIED_PAGES'
  );

-- 6. Cron execution observability log
CREATE TABLE IF NOT EXISTS cron_execution_log (
    id TEXT PRIMARY KEY,
    job_name TEXT NOT NULL,
    status TEXT NOT NULL,
    details_json TEXT,
    error_message TEXT,
    executed_at INTEGER NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_cron_execution_log_time
  ON cron_execution_log(executed_at DESC);
