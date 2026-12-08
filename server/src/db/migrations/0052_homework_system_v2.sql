-- 0052_homework_system_v2.sql
-- Non-destructive migration adding full-stack teacher-led Homework & Assessment v2,
-- server-only grading keys, immutable versions, isolated student media submissions,
-- review audit logs, configurable grading policies, and student lesson progress.

-- 1. Extend existing homeworks table non-destructively (preserving legacy rows)
ALTER TABLE homeworks ADD COLUMN homework_mode TEXT NOT NULL DEFAULT 'LEGACY';
ALTER TABLE homeworks ADD COLUMN kind TEXT NOT NULL DEFAULT 'NOTEBOOK';
ALTER TABLE homeworks ADD COLUMN status TEXT NOT NULL DEFAULT 'PUBLISHED';
ALTER TABLE homeworks ADD COLUMN available_from INTEGER;
ALTER TABLE homeworks ADD COLUMN due_at INTEGER;
ALTER TABLE homeworks ADD COLUMN duration_minutes INTEGER;
ALTER TABLE homeworks ADD COLUMN max_attempts INTEGER NOT NULL DEFAULT 1;
ALTER TABLE homeworks ADD COLUMN allow_retry INTEGER NOT NULL DEFAULT 0;
ALTER TABLE homeworks ADD COLUMN allow_late_submission INTEGER NOT NULL DEFAULT 1;
ALTER TABLE homeworks ADD COLUMN shuffle_questions INTEGER NOT NULL DEFAULT 1;
ALTER TABLE homeworks ADD COLUMN shuffle_options INTEGER NOT NULL DEFAULT 1;
ALTER TABLE homeworks ADD COLUMN result_visibility TEXT NOT NULL DEFAULT 'AFTER_REVIEW';
ALTER TABLE homeworks ADD COLUMN show_correct_answers_after_close INTEGER NOT NULL DEFAULT 0;
ALTER TABLE homeworks ADD COLUMN allow_resubmission INTEGER NOT NULL DEFAULT 1;
ALTER TABLE homeworks ADD COLUMN allow_multiple_files INTEGER NOT NULL DEFAULT 1;
ALTER TABLE homeworks ADD COLUMN total_points REAL NOT NULL DEFAULT 0;
ALTER TABLE homeworks ADD COLUMN published_at INTEGER;
ALTER TABLE homeworks ADD COLUMN published_version_id TEXT;
ALTER TABLE homeworks ADD COLUMN updated_at INTEGER;
ALTER TABLE homeworks ADD COLUMN grading_policy_id TEXT;

UPDATE homeworks
SET updated_at = COALESCE(updated_at, created_at),
    published_at = CASE WHEN is_official = 1 AND published_at IS NULL THEN created_at ELSE published_at END;

CREATE INDEX IF NOT EXISTS idx_homeworks_group_status_due
  ON homeworks(group_id, status, due_date, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_homeworks_creator_status
  ON homeworks(created_by, status, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_homeworks_group_subject_status
  ON homeworks(group_id, subject_id, status);

-- 2. Configurable grading thresholds policy
CREATE TABLE IF NOT EXISTS grading_policies (
    id TEXT PRIMARY KEY,
    group_id TEXT,
    name TEXT NOT NULL,
    excellent_min REAL NOT NULL DEFAULT 90,
    very_good_min REAL NOT NULL DEFAULT 80,
    good_min REAL NOT NULL DEFAULT 65,
    pass_min REAL NOT NULL DEFAULT 50,
    created_by TEXT,
    is_active INTEGER NOT NULL DEFAULT 1,
    created_at INTEGER NOT NULL,
    updated_at INTEGER NOT NULL,
    FOREIGN KEY(group_id) REFERENCES groups(id) ON DELETE CASCADE
);

INSERT OR IGNORE INTO grading_policies (
    id, group_id, name, excellent_min, very_good_min, good_min, pass_min,
    created_by, is_active, created_at, updated_at
) VALUES (
    'policy_default', NULL, 'معيار التقييم المعتمد', 90, 80, 65, 50,
    NULL, 1, 1700000000000, 1700000000000
);

-- 3. Immutable published versions (edits after student attempts never corrupt historical data)
CREATE TABLE IF NOT EXISTS homework_versions (
    id TEXT PRIMARY KEY,
    homework_id TEXT NOT NULL,
    version_number INTEGER NOT NULL,
    title TEXT NOT NULL,
    details TEXT,
    kind TEXT NOT NULL,
    due_date TEXT NOT NULL,
    due_at INTEGER,
    duration_minutes INTEGER,
    max_attempts INTEGER NOT NULL DEFAULT 1,
    allow_retry INTEGER NOT NULL DEFAULT 0,
    allow_late_submission INTEGER NOT NULL DEFAULT 1,
    shuffle_questions INTEGER NOT NULL DEFAULT 1,
    shuffle_options INTEGER NOT NULL DEFAULT 1,
    result_visibility TEXT NOT NULL DEFAULT 'AFTER_REVIEW',
    show_correct_answers_after_close INTEGER NOT NULL DEFAULT 0,
    allow_resubmission INTEGER NOT NULL DEFAULT 1,
    allow_multiple_files INTEGER NOT NULL DEFAULT 1,
    total_points REAL NOT NULL DEFAULT 0,
    snapshot_json TEXT NOT NULL,
    created_by TEXT NOT NULL,
    created_at INTEGER NOT NULL,
    FOREIGN KEY(homework_id) REFERENCES homeworks(id) ON DELETE CASCADE,
    UNIQUE(homework_id, version_number)
);

CREATE INDEX IF NOT EXISTS idx_hw_versions_hw_ver
  ON homework_versions(homework_id, version_number DESC);

-- 4. Structured homework questions (student-safe display columns only)
CREATE TABLE IF NOT EXISTS homework_questions (
    id TEXT PRIMARY KEY,
    homework_id TEXT NOT NULL,
    version_id TEXT,
    sort_order INTEGER NOT NULL,
    question_type TEXT NOT NULL,
    prompt_text TEXT NOT NULL,
    prompt_media_url TEXT,
    hint_text TEXT,
    points REAL NOT NULL DEFAULT 1,
    is_required INTEGER NOT NULL DEFAULT 1,
    config_json TEXT,
    created_at INTEGER NOT NULL,
    updated_at INTEGER NOT NULL,
    FOREIGN KEY(homework_id) REFERENCES homeworks(id) ON DELETE CASCADE
);

CREATE INDEX IF NOT EXISTS idx_hw_questions_hw_sort
  ON homework_questions(homework_id, sort_order ASC);

-- 5. Display options for MCQ / TRUE_FALSE / MATCHING / ORDERING (never indicates correctness)
CREATE TABLE IF NOT EXISTS homework_question_options (
    id TEXT PRIMARY KEY,
    question_id TEXT NOT NULL,
    option_key TEXT NOT NULL,
    option_text TEXT NOT NULL,
    right_id TEXT,
    right_text TEXT,
    sort_order INTEGER NOT NULL,
    media_url TEXT,
    FOREIGN KEY(question_id) REFERENCES homework_questions(id) ON DELETE CASCADE
);

CREATE INDEX IF NOT EXISTS idx_hw_q_options_question_sort
  ON homework_question_options(question_id, sort_order ASC);

-- 6. Server-only grading answer keys, alternates, and semantic rubrics (NEVER sent to students)
CREATE TABLE IF NOT EXISTS homework_question_keys (
    id TEXT PRIMARY KEY,
    question_id TEXT NOT NULL UNIQUE,
    answer_mode TEXT NOT NULL,
    key_json TEXT NOT NULL,
    rubric_points_json TEXT,
    accepted_alternates_json TEXT,
    explanation_text TEXT,
    updated_at INTEGER NOT NULL,
    FOREIGN KEY(question_id) REFERENCES homework_questions(id) ON DELETE CASCADE
);

-- 7. Student interactive attempts with persisted per-student deterministic shuffle order
CREATE TABLE IF NOT EXISTS homework_attempts (
    id TEXT PRIMARY KEY,
    homework_id TEXT NOT NULL,
    version_id TEXT,
    student_id TEXT NOT NULL,
    group_id TEXT NOT NULL,
    attempt_number INTEGER NOT NULL DEFAULT 1,
    status TEXT NOT NULL DEFAULT 'IN_PROGRESS', -- IN_PROGRESS, SUBMITTED, PENDING_GRADING, NEEDS_REVIEW, GRADED, RETURNED
    question_order_json TEXT NOT NULL,
    option_orders_json TEXT NOT NULL,
    started_at INTEGER NOT NULL,
    expires_at INTEGER,
    submitted_at INTEGER,
    is_late INTEGER NOT NULL DEFAULT 0,
    auto_score REAL,
    manual_score REAL,
    final_score REAL,
    max_score REAL NOT NULL DEFAULT 0,
    percentage REAL,
    review_status TEXT NOT NULL DEFAULT 'NOT_REQUIRED', -- NOT_REQUIRED, PENDING_REVIEW, APPROVED, RETURNED
    grading_status TEXT NOT NULL DEFAULT 'PENDING', -- PENDING, AUTO_GRADED, NEEDS_REVIEW, TEACHER_GRADED
    teacher_feedback TEXT,
    graded_by TEXT,
    graded_at INTEGER,
    idempotency_key TEXT,
    last_saved_at INTEGER,
    created_at INTEGER NOT NULL,
    updated_at INTEGER NOT NULL,
    FOREIGN KEY(homework_id) REFERENCES homeworks(id) ON DELETE CASCADE,
    FOREIGN KEY(student_id) REFERENCES users(id) ON DELETE CASCADE,
    UNIQUE(homework_id, student_id, attempt_number)
);

CREATE INDEX IF NOT EXISTS idx_hw_attempts_hw_student
  ON homework_attempts(homework_id, student_id, attempt_number DESC);
CREATE INDEX IF NOT EXISTS idx_hw_attempts_group_status
  ON homework_attempts(group_id, homework_id, status);
CREATE UNIQUE INDEX IF NOT EXISTS idx_hw_attempts_idempotency
  ON homework_attempts(homework_id, student_id, idempotency_key)
  WHERE idempotency_key IS NOT NULL;

-- 8. Per-question student answers and grading audit trace
CREATE TABLE IF NOT EXISTS homework_answers (
    id TEXT PRIMARY KEY,
    attempt_id TEXT NOT NULL,
    question_id TEXT NOT NULL,
    question_type TEXT NOT NULL,
    original_answer_text TEXT,
    normalized_answer_text TEXT,
    selected_ids_json TEXT,
    answer_payload_json TEXT,
    similarity_score REAL,
    auto_decision TEXT, -- AUTO_CORRECT, SPELL_TOLERANT, NEEDS_TEACHER_REVIEW, INCORRECT, MANUAL_REQUIRED
    decision_reason TEXT,
    auto_score REAL,
    awarded_score REAL,
    max_score REAL NOT NULL DEFAULT 0,
    needs_review INTEGER NOT NULL DEFAULT 0,
    reviewed_by TEXT,
    reviewed_at INTEGER,
    review_note TEXT,
    updated_at INTEGER NOT NULL,
    FOREIGN KEY(attempt_id) REFERENCES homework_attempts(id) ON DELETE CASCADE,
    FOREIGN KEY(question_id) REFERENCES homework_questions(id) ON DELETE CASCADE,
    UNIQUE(attempt_id, question_id)
);

CREATE INDEX IF NOT EXISTS idx_hw_answers_attempt
  ON homework_answers(attempt_id);

-- 9. Unified per-student per-homework status & approved grade cache
CREATE TABLE IF NOT EXISTS homework_student_progress (
    homework_id TEXT NOT NULL,
    student_id TEXT NOT NULL,
    group_id TEXT NOT NULL,
    status TEXT NOT NULL DEFAULT 'NOT_STARTED',
    opened_at INTEGER,
    first_started_at INTEGER,
    last_activity_at INTEGER,
    submitted_at INTEGER,
    approved_at INTEGER,
    approved_score REAL,
    max_score REAL,
    approved_percentage REAL,
    is_late INTEGER NOT NULL DEFAULT 0,
    attempts_used INTEGER NOT NULL DEFAULT 0,
    review_status TEXT NOT NULL DEFAULT 'NONE',
    current_attempt_id TEXT,
    latest_submission_id TEXT,
    updated_at INTEGER NOT NULL,
    PRIMARY KEY(homework_id, student_id),
    FOREIGN KEY(homework_id) REFERENCES homeworks(id) ON DELETE CASCADE,
    FOREIGN KEY(student_id) REFERENCES users(id) ON DELETE CASCADE
);

CREATE INDEX IF NOT EXISTS idx_hw_progress_student_group
  ON homework_student_progress(student_id, group_id, status);
CREATE INDEX IF NOT EXISTS idx_hw_progress_hw_status
  ON homework_student_progress(homework_id, status);

-- 10. Student handwritten notebook submissions (strictly separate from interactive auto-grade)
CREATE TABLE IF NOT EXISTS homework_handwritten_submissions (
    id TEXT PRIMARY KEY,
    homework_id TEXT NOT NULL,
    version_id TEXT,
    student_id TEXT NOT NULL,
    group_id TEXT NOT NULL,
    attempt_id TEXT,
    submission_number INTEGER NOT NULL DEFAULT 1,
    status TEXT NOT NULL DEFAULT 'SUBMITTED', -- SUBMITTED, PENDING_REVIEW, GRADED, RETURNED
    student_note TEXT,
    is_late INTEGER NOT NULL DEFAULT 0,
    submitted_at INTEGER NOT NULL,
    max_score REAL,
    awarded_score REAL,
    teacher_feedback TEXT,
    reviewed_by TEXT,
    reviewed_at INTEGER,
    returned_reason TEXT,
    idempotency_key TEXT,
    created_at INTEGER NOT NULL,
    updated_at INTEGER NOT NULL,
    FOREIGN KEY(homework_id) REFERENCES homeworks(id) ON DELETE CASCADE,
    FOREIGN KEY(student_id) REFERENCES users(id) ON DELETE CASCADE
);

CREATE INDEX IF NOT EXISTS idx_hw_handwritten_hw_student
  ON homework_handwritten_submissions(homework_id, student_id, submission_number DESC);
CREATE UNIQUE INDEX IF NOT EXISTS idx_hw_handwritten_idempotency
  ON homework_handwritten_submissions(homework_id, student_id, idempotency_key)
  WHERE idempotency_key IS NOT NULL;

-- 11. Isolated student submission media (NOT shared in public homework_media)
CREATE TABLE IF NOT EXISTS homework_submission_media (
    id TEXT PRIMARY KEY,
    submission_id TEXT NOT NULL,
    homework_id TEXT NOT NULL,
    student_id TEXT NOT NULL,
    group_id TEXT NOT NULL,
    media_id TEXT NOT NULL,
    url TEXT NOT NULL,
    page_order INTEGER NOT NULL DEFAULT 1,
    mime_type TEXT NOT NULL DEFAULT 'image/jpeg',
    file_size INTEGER NOT NULL DEFAULT 0,
    checksum TEXT,
    created_at INTEGER NOT NULL,
    FOREIGN KEY(submission_id) REFERENCES homework_handwritten_submissions(id) ON DELETE CASCADE,
    FOREIGN KEY(homework_id) REFERENCES homeworks(id) ON DELETE CASCADE,
    FOREIGN KEY(student_id) REFERENCES users(id) ON DELETE CASCADE,
    UNIQUE(submission_id, page_order)
);

CREATE INDEX IF NOT EXISTS idx_hw_sub_media_media
  ON homework_submission_media(media_id);

-- 12. Review & score override audit history
CREATE TABLE IF NOT EXISTS homework_reviews (
    id TEXT PRIMARY KEY,
    homework_id TEXT NOT NULL,
    student_id TEXT NOT NULL,
    attempt_id TEXT,
    submission_id TEXT,
    reviewer_id TEXT NOT NULL,
    reviewer_role TEXT NOT NULL,
    action TEXT NOT NULL, -- APPROVE, RETURN_FOR_REVISION, OVERRIDE_GRADE, ADD_NOTE
    previous_score REAL,
    new_score REAL,
    feedback TEXT,
    reason TEXT,
    created_at INTEGER NOT NULL,
    FOREIGN KEY(homework_id) REFERENCES homeworks(id) ON DELETE CASCADE,
    FOREIGN KEY(student_id) REFERENCES users(id) ON DELETE CASCADE
);

CREATE INDEX IF NOT EXISTS idx_hw_reviews_hw_student
  ON homework_reviews(homework_id, student_id, created_at DESC);

CREATE TABLE IF NOT EXISTS homework_answer_reviews (
    id TEXT PRIMARY KEY,
    answer_id TEXT NOT NULL,
    attempt_id TEXT NOT NULL,
    reviewer_id TEXT NOT NULL,
    previous_score REAL,
    new_score REAL NOT NULL,
    decision TEXT NOT NULL,
    note TEXT,
    created_at INTEGER NOT NULL,
    FOREIGN KEY(answer_id) REFERENCES homework_answers(id) ON DELETE CASCADE,
    FOREIGN KEY(attempt_id) REFERENCES homework_attempts(id) ON DELETE CASCADE
);

-- 13. Individual student lesson progress tracking (separate from global views_count)
CREATE TABLE IF NOT EXISTS student_content_progress (
    content_id TEXT NOT NULL,
    student_id TEXT NOT NULL,
    group_id TEXT NOT NULL,
    first_viewed_at INTEGER NOT NULL,
    last_viewed_at INTEGER NOT NULL,
    progress_percent REAL NOT NULL DEFAULT 0,
    viewed_pages_count INTEGER NOT NULL DEFAULT 0,
    total_pages_count INTEGER NOT NULL DEFAULT 0,
    is_completed INTEGER NOT NULL DEFAULT 0,
    completed_at INTEGER,
    completion_method TEXT, -- AUTO_PAGES, EXPLICIT_COMPLETE
    updated_at INTEGER NOT NULL,
    PRIMARY KEY(content_id, student_id),
    FOREIGN KEY(content_id) REFERENCES contents(id) ON DELETE CASCADE,
    FOREIGN KEY(student_id) REFERENCES users(id) ON DELETE CASCADE
);

CREATE INDEX IF NOT EXISTS idx_student_content_prog_group_student
  ON student_content_progress(group_id, student_id);

-- 14. Idempotent homework notifications deduplication column
ALTER TABLE user_notifications ADD COLUMN dedupe_key TEXT;
CREATE UNIQUE INDEX IF NOT EXISTS idx_user_notifications_hw_dedupe
  ON user_notifications(user_id, type, related_id, dedupe_key)
  WHERE dedupe_key IS NOT NULL;
