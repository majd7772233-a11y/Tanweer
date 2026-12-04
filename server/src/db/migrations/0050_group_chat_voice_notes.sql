-- Phase 6.8: verified voice-note duration metadata.
ALTER TABLE group_chat_attachments
ADD COLUMN duration_ms INTEGER CHECK(duration_ms IS NULL OR duration_ms BETWEEN 1000 AND 120000);