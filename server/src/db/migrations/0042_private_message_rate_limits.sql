-- Enforce a race-safe rolling 60-second per-account private-message limit.
CREATE TABLE private_message_rate_events (
  user_id TEXT NOT NULL,
  message_id TEXT NOT NULL,
  created_at INTEGER NOT NULL,
  PRIMARY KEY (user_id, message_id),
  FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE
);

CREATE INDEX idx_private_message_rate_events_window
  ON private_message_rate_events(user_id, created_at);

CREATE TRIGGER private_message_rate_limit_guard
BEFORE INSERT ON private_message_rate_events
WHEN (
  SELECT COUNT(*)
  FROM private_message_rate_events
  WHERE user_id = NEW.user_id
    AND created_at > NEW.created_at - 60000
) >= 30
BEGIN
  SELECT RAISE(ABORT, 'PRIVATE_MESSAGE_RATE_LIMITED');
END;
