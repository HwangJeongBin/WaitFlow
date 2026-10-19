ALTER TABLE notification_outbox
    ADD COLUMN event_id UUID,
    ADD COLUMN occurred_at TIMESTAMPTZ;

UPDATE notification_outbox
SET event_id = gen_random_uuid(),
    occurred_at = created_at;

ALTER TABLE notification_outbox
    ALTER COLUMN event_id SET NOT NULL,
    ALTER COLUMN occurred_at SET NOT NULL;

CREATE UNIQUE INDEX uq_notification_outbox_event_id
    ON notification_outbox (event_id);

CREATE TABLE notification_inbox (
    event_id UUID PRIMARY KEY,
    slot_id BIGINT NOT NULL REFERENCES slots (id),
    processed_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);
