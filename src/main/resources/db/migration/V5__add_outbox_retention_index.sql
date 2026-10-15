CREATE INDEX idx_notification_outbox_published_cleanup
    ON notification_outbox (published_at, id)
    WHERE status = 'PUBLISHED';
