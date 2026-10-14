BEGIN;

DELETE FROM waitlists
WHERE slot_id = 1;

DELETE FROM reservation_idempotency_keys
WHERE slot_id = 1;

DELETE FROM reservations
WHERE slot_id = 1;

UPDATE slots
SET reserved_count = 0,
    version = 0
WHERE id = 1;

INSERT INTO users (id, name)
SELECT user_id, 'Load Test User ' || user_id
FROM generate_series(1000, 1499) AS generated(user_id)
ON CONFLICT (id) DO NOTHING;

SELECT setval(
    pg_get_serial_sequence('users', 'id'),
    (SELECT MAX(id) FROM users),
    true
);

COMMIT;
