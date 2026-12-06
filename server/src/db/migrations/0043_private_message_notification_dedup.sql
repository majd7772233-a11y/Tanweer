-- Keep one active unread in-app notification per recipient and private conversation.
CREATE UNIQUE INDEX IF NOT EXISTS idx_user_notifications_private_unread
ON user_notifications(user_id, related_id)
WHERE type = 'PRIVATE_MESSAGE'
  AND read_at IS NULL
  AND archived_at IS NULL
  AND related_id IS NOT NULL;
