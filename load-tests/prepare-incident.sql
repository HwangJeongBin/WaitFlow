-- 장애 대응 부하(incident-traffic.js)용 슬롯 60개와 사용자 100명을 초기 상태로 만든다.
BEGIN;

CREATE TEMP TABLE load_slots ON COMMIT DROP AS
SELECT id FROM slots WHERE service_name = 'Incident Load';

DELETE FROM reservation_idempotency_keys WHERE slot_id IN (SELECT id FROM load_slots);
DELETE FROM reservations WHERE slot_id IN (SELECT id FROM load_slots);
UPDATE slots SET reserved_count = 0, version = 0 WHERE id IN (SELECT id FROM load_slots);

INSERT INTO slots (service_name, start_at, end_at, capacity)
SELECT 'Incident Load',
       TIMESTAMPTZ '2030-01-01 00:00:00+09' + number * INTERVAL '1 hour',
       TIMESTAMPTZ '2030-01-01 01:00:00+09' + number * INTERVAL '1 hour',
       1000
FROM generate_series(1, 60) AS generated(number)
ON CONFLICT DO NOTHING;

-- 데모 계정 user1과 같은 비밀번호로 로그인한다.
INSERT INTO users (id, name, login_id, password_hash)
SELECT user_id, 'Load Test User ' || user_id, 'user' || user_id, demo.password_hash
FROM generate_series(1000, 1099) AS generated(user_id)
JOIN users AS demo ON demo.login_id = 'user1' AND demo.password_hash IS NOT NULL
ON CONFLICT (id) DO UPDATE
SET login_id = EXCLUDED.login_id, password_hash = EXCLUDED.password_hash;

SELECT setval(pg_get_serial_sequence('users', 'id'), (SELECT MAX(id) FROM users), true);

COMMIT;
