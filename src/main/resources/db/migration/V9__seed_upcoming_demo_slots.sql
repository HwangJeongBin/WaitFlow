-- Keep the portfolio experience useful whenever a fresh environment is created.
-- Each installation receives one week of upcoming Seoul-time appointments.
WITH schedule AS (
    SELECT
        day_offset,
        service_name,
        start_hour,
        capacity,
        CASE
            WHEN day_offset IN (2, 5) AND start_hour = 18 THEN capacity
            WHEN (day_offset + start_hour) % 3 = 0 THEN 1
            ELSE 0
        END AS reserved_count
    FROM generate_series(1, 7) AS day_offset
    CROSS JOIN (
        VALUES
            ('Standard Wash', 10, 3),
            ('Interior Care', 14, 2),
            ('Premium Wash', 18, 2)
    ) AS service_schedule(service_name, start_hour, capacity)
)
INSERT INTO slots (
    service_name,
    start_at,
    end_at,
    capacity,
    reserved_count,
    version
)
SELECT
    service_name,
    ((CURRENT_DATE + day_offset) + make_time(start_hour, 0, 0)) AT TIME ZONE 'Asia/Seoul',
    ((CURRENT_DATE + day_offset) + make_time(start_hour + 1, 0, 0)) AT TIME ZONE 'Asia/Seoul',
    capacity,
    reserved_count,
    0
FROM schedule;
