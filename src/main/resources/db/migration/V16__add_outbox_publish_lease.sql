ALTER TABLE notification_outbox
    ADD COLUMN claim_token UUID,
    ADD COLUMN lease_until TIMESTAMPTZ;

ALTER TABLE notification_outbox
    DROP CONSTRAINT ck_notification_outbox_status,
    DROP CONSTRAINT ck_notification_outbox_published_at,
    ADD CONSTRAINT ck_notification_outbox_status
        CHECK (status IN ('PENDING', 'PUBLISHING', 'PUBLISHED')),
    ADD CONSTRAINT ck_notification_outbox_published_at
        CHECK ((status = 'PUBLISHED') = (published_at IS NOT NULL)),
    ADD CONSTRAINT ck_notification_outbox_claim
        CHECK (
            (status = 'PUBLISHING' AND claim_token IS NOT NULL AND lease_until IS NOT NULL)
            OR
            (status <> 'PUBLISHING' AND claim_token IS NULL AND lease_until IS NULL)
        );

CREATE INDEX idx_notification_outbox_publishing_lease
    ON notification_outbox (lease_until, id)
    WHERE status = 'PUBLISHING';
