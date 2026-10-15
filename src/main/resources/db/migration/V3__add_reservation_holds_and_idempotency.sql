ALTER TABLE reservations
    ADD COLUMN hold_id VARCHAR(36);

CREATE UNIQUE INDEX uq_reservations_hold_id
    ON reservations (hold_id)
    WHERE hold_id IS NOT NULL;

CREATE TABLE reservation_idempotency_keys (
    idempotency_key VARCHAR(100) PRIMARY KEY,
    slot_id BIGINT NOT NULL,
    user_id BIGINT NOT NULL,
    waitlist_id BIGINT REFERENCES waitlists (id),
    reservation_id BIGINT REFERENCES reservations (id),
    status VARCHAR(20) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    completed_at TIMESTAMPTZ,
    CONSTRAINT uq_reservation_idempotency_reservation UNIQUE (reservation_id),
    CONSTRAINT ck_reservation_idempotency_status CHECK (
        status IN ('PROCESSING', 'COMPLETED')
    ),
    CONSTRAINT ck_reservation_idempotency_completion CHECK (
        (status = 'PROCESSING' AND reservation_id IS NULL AND completed_at IS NULL)
        OR (status = 'COMPLETED' AND reservation_id IS NOT NULL AND completed_at IS NOT NULL)
    )
);
