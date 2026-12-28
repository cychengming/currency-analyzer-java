CREATE INDEX IF NOT EXISTS idx_alerts_user_unread
    ON alerts (user_id, timestamp DESC)
    WHERE read_at IS NULL;
