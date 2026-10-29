ALTER TABLE slots
    ADD COLUMN status VARCHAR(20) NOT NULL DEFAULT 'OPEN';

ALTER TABLE slots
    ADD CONSTRAINT ck_slots_status CHECK (status IN ('OPEN', 'CLOSED'));

CREATE UNIQUE INDEX uq_slots_service_start_at
    ON slots (LOWER(service_name), start_at);

