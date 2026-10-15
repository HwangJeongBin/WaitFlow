ALTER TABLE waitlists
    ADD COLUMN waitlist_type VARCHAR(20),
    ADD COLUMN service_name VARCHAR(100),
    ADD COLUMN available_from TIMESTAMPTZ,
    ADD COLUMN available_until TIMESTAMPTZ,
    ADD COLUMN matched_slot_id BIGINT;

UPDATE waitlists
SET waitlist_type = 'SLOT';

UPDATE waitlists
SET matched_slot_id = slot_id
WHERE status IN ('NOTIFIED', 'RESERVED');

ALTER TABLE waitlists
    ALTER COLUMN waitlist_type SET NOT NULL,
    ALTER COLUMN slot_id DROP NOT NULL,
    ADD CONSTRAINT fk_waitlists_matched_slot
        FOREIGN KEY (matched_slot_id) REFERENCES slots (id),
    ADD CONSTRAINT ck_waitlists_type
        CHECK (waitlist_type IN ('SLOT', 'CONDITION')),
    ADD CONSTRAINT ck_waitlists_target CHECK (
        (waitlist_type = 'SLOT' AND slot_id IS NOT NULL
            AND service_name IS NULL AND available_from IS NULL
            AND available_until IS NULL)
        OR
        (waitlist_type = 'CONDITION' AND slot_id IS NULL
            AND service_name IS NOT NULL AND available_from IS NOT NULL
            AND available_until IS NOT NULL AND available_from < available_until)
    );

DROP INDEX uq_waitlists_active_user_slot;

CREATE UNIQUE INDEX uq_waitlists_active_user_slot
    ON waitlists (user_id, slot_id)
    WHERE waitlist_type = 'SLOT' AND status IN ('WAITING', 'NOTIFIED');

CREATE UNIQUE INDEX uq_waitlists_active_user_condition
    ON waitlists (user_id, lower(service_name), available_from, available_until)
    WHERE waitlist_type = 'CONDITION' AND status IN ('WAITING', 'NOTIFIED');

CREATE INDEX idx_waitlists_condition_notification
    ON waitlists (
        lower(service_name),
        status,
        created_at,
        available_from,
        available_until
    )
    WHERE waitlist_type = 'CONDITION';
