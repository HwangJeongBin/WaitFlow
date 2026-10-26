-- Add multiple start times per service so the calendar demonstrates a realistic choice.
WITH schedule AS (
    SELECT
        day_offset,
        service_name,
        start_hour,
        capacity,
        CASE
            WHEN day_offset IN (3, 6) AND start_hour IN (15, 17) THEN capacity
            WHEN (day_offset + start_hour) % 4 = 0 THEN 1
            ELSE 0
        END AS reserved_count
    FROM generate_series(1, 7) AS day_offset
    CROSS JOIN (
        VALUES
            ('Standard Wash', 12, 3),
            ('Standard Wash', 16, 2),
            ('Interior Care', 11, 2),
            ('Interior Care', 17, 2),
            ('Premium Wash', 13, 2),
            ('Premium Wash', 15, 2)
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
