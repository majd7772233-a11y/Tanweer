-- 0054_homework_v2_production_readiness.sql
-- Production-readiness hardening & Scheduled Homework Sending:
--   1. User and device language preferences for locale-aware push notifications
--   2. Scheduled Homework Sending metadata (`scheduled_publish_at`, `scheduled_by`)
--   3. Publish idempotency in-flight lock status (`status`, `updated_at`)
--   4. Mandatory version preview audit/receipt gate (`homework_version_previews`)
--   5. Unforgeable lesson page view proof receipts (`lesson_page_view_receipts`)
--   6. Bilingual push/notification body columns (`title_en`, `body_en`) on `user_notifications`
--   7. Mark legacy partial/unverified lesson completions cleanly

-- 1. User & device language preferences
ALTER TABLE users ADD COLUMN preferred_language TEXT NOT NULL DEFAULT 'ar';
ALTER TABLE devices ADD COLUMN language TEXT NOT NULL DEFAULT 'ar';

-- 2. Scheduled Homework Sending support
ALTER TABLE homeworks ADD COLUMN scheduled_publish_at INTEGER;
ALTER TABLE homeworks ADD COLUMN scheduled_by TEXT;
CREATE INDEX IF NOT EXISTS idx_homeworks_scheduled
  ON homeworks(status, scheduled_publish_at);

-- 3. Atomic publish idempotency ledger state
ALTER TABLE homework_publish_idempotency ADD COLUMN status TEXT NOT NULL DEFAULT 'COMPLETED';
ALTER TABLE homework_publish_idempotency ADD COLUMN updated_at INTEGER;

-- 4. Mandatory draft version preview receipts before publishing modified drafts
CREATE TABLE IF NOT EXISTS homework_version_previews (
    homework_id TEXT NOT NULL,
    version_id TEXT NOT NULL,
    draft_hash TEXT NOT NULL,
    preview_token TEXT NOT NULL,
    previewed_by TEXT NOT NULL,
    previewed_at INTEGER NOT NULL,
    expires_at INTEGER NOT NULL,
    PRIMARY KEY(homework_id, version_id, draft_hash),
    FOREIGN KEY(homework_id) REFERENCES homeworks(id) ON DELETE CASCADE
);

CREATE INDEX IF NOT EXISTS idx_hw_version_previews_token
  ON homework_version_previews(preview_token);

-- 5. Unforgeable server-issued lesson page view receipts
CREATE TABLE IF NOT EXISTS lesson_page_view_receipts (
    receipt_id TEXT PRIMARY KEY,
    content_id TEXT NOT NULL,
    page_id TEXT NOT NULL,
    student_id TEXT NOT NULL,
    token_hash TEXT NOT NULL,
    issued_at INTEGER NOT NULL,
    expires_at INTEGER NOT NULL,
    FOREIGN KEY(content_id) REFERENCES contents(id) ON DELETE CASCADE,
    FOREIGN KEY(student_id) REFERENCES users(id) ON DELETE CASCADE
);

CREATE INDEX IF NOT EXISTS idx_lesson_page_view_receipts_lookup
  ON lesson_page_view_receipts(content_id, student_id, page_id, expires_at);

-- 6. English notification payloads for bilingual push/retry localization
ALTER TABLE user_notifications ADD COLUMN title_en TEXT;
ALTER TABLE user_notifications ADD COLUMN body_en TEXT;

-- 7. Demote legacy completed rows whose verified page count is strictly below total pages
UPDATE student_content_progress
SET is_completed = 0,
    completed_at = NULL,
    progress_stage = CASE
      WHEN viewed_pages_count > 0 THEN 'IN_PROGRESS'
      ELSE 'OPENED'
    END,
    completion_policy = 'LEGACY_UNVERIFIED_PAGES'
WHERE is_completed = 1
  AND total_pages_count > 0
  AND viewed_pages_count < total_pages_count;
