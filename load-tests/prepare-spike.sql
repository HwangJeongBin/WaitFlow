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

-- 부하 시험 계정은 데모 계정 user1과 같은 비밀번호로 로그인한다.
-- user1에 비밀번호가 없으면 로그인할 수 없는 계정으로 남고 k6 setup이 실패한다.
INSERT INTO users (id, name, login_id, password_hash)
SELECT user_id,
       'Load Test User ' || user_id,
       CASE WHEN demo.password_hash IS NOT NULL THEN 'user' || user_id END,
       demo.password_hash
FROM generate_series(1000, 1499) AS generated(user_id)
LEFT JOIN users AS demo ON demo.login_id = 'user1'
ON CONFLICT (id) DO UPDATE
SET login_id = EXCLUDED.login_id,
    password_hash = EXCLUDED.password_hash;

SELECT setval(
    pg_get_serial_sequence('users', 'id'),
    (SELECT MAX(id) FROM users),
    true
);

COMMIT;
