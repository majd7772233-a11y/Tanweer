-- Persist account-scoped quiet hours for private-message inbox notifications.
ALTER TABLE chat_user_settings
  ADD COLUMN quiet_hours_enabled INTEGER NOT NULL DEFAULT 0
  CHECK (quiet_hours_enabled IN (0, 1));
ALTER TABLE chat_user_settings
  ADD COLUMN quiet_hours_start_minute INTEGER NOT NULL DEFAULT 1320
  CHECK (quiet_hours_start_minute BETWEEN 0 AND 1439);
ALTER TABLE chat_user_settings
  ADD COLUMN quiet_hours_end_minute INTEGER NOT NULL DEFAULT 420
  CHECK (quiet_hours_end_minute BETWEEN 0 AND 1439);
ALTER TABLE chat_user_settings
  ADD COLUMN time_zone TEXT NOT NULL DEFAULT 'UTC'
  CHECK (length(time_zone) BETWEEN 1 AND 64);
