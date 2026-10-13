INSERT INTO users (id, name)
VALUES (1, 'User 1'),
       (2, 'User 2'),
       (3, 'User 3'),
       (4, 'User 4'),
       (5, 'User 5'),
       (6, 'User 6'),
       (7, 'User 7'),
       (8, 'User 8'),
       (9, 'User 9'),
       (10, 'User 10')
ON CONFLICT (id) DO NOTHING;

SELECT setval(
    pg_get_serial_sequence('users', 'id'),
    (SELECT MAX(id) FROM users),
    true
);

INSERT INTO slots (
    id,
    service_name,
    start_at,
    end_at,
    capacity,
    reserved_count,
    version
)
VALUES (1, 'Premium Wash', '2026-10-25T19:00:00+09:00', '2026-10-25T20:00:00+09:00', 1, 0, 0),
       (2, 'Standard Wash', '2026-10-25T20:00:00+09:00', '2026-10-25T21:00:00+09:00', 2, 0, 0),
       (3, 'Interior Care', '2026-10-25T21:00:00+09:00', '2026-10-25T22:00:00+09:00', 3, 0, 0)
ON CONFLICT (id) DO NOTHING;

SELECT setval(
    pg_get_serial_sequence('slots', 'id'),
    (SELECT MAX(id) FROM slots),
    true
);

