package com.waitflow.slot.repository;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class DemoSlotScheduleRepository {

    private static final String INSERT_UPCOMING_SCHEDULE = """
        WITH schedule AS (
            SELECT day_offset, service_name, start_hour, capacity
            FROM generate_series(1, ?) AS day_offset
            CROSS JOIN (
                VALUES
                    ('Standard Wash', 10, 3),
                    ('Standard Wash', 12, 3),
                    ('Standard Wash', 16, 2),
                    ('Interior Care', 11, 2),
                    ('Interior Care', 14, 2),
                    ('Interior Care', 17, 2),
                    ('Premium Wash', 13, 2),
                    ('Premium Wash', 15, 2),
                    ('Premium Wash', 18, 2)
            ) AS service_schedule(service_name, start_hour, capacity)
        ), seoul_clock AS (
            SELECT (CURRENT_TIMESTAMP AT TIME ZONE 'Asia/Seoul')::date AS today
        )
        INSERT INTO slots (
            service_name,
            start_at,
            end_at,
            capacity,
            reserved_count,
            version,
            status
        )
        SELECT
            service_name,
            ((today + day_offset) + make_time(start_hour, 0, 0))
                AT TIME ZONE 'Asia/Seoul',
            ((today + day_offset) + make_time(start_hour + 1, 0, 0))
                AT TIME ZONE 'Asia/Seoul',
            capacity,
            0,
            0,
            'OPEN'
        FROM schedule
        CROSS JOIN seoul_clock
        ON CONFLICT DO NOTHING
        """;

    private final JdbcTemplate jdbcTemplate;

    public DemoSlotScheduleRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public int insertUpcomingSchedule(int daysAhead) {
        return jdbcTemplate.update(INSERT_UPCOMING_SCHEDULE, daysAhead);
    }
}
