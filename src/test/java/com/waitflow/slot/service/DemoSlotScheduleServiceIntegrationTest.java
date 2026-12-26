package com.waitflow.slot.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.time.ZoneId;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
@SpringBootTest(properties = {
    "waitflow.demo.schedule.enabled=false",
    "waitflow.demo.schedule.days-ahead=14"
})
class DemoSlotScheduleServiceIntegrationTest {

    private static final int SCHEDULES_PER_DAY = 9;

    @Container
    @ServiceConnection
    static final PostgreSQLContainer<?> POSTGRES =
        new PostgreSQLContainer<>("postgres:17-alpine");

    @Autowired
    private DemoSlotScheduleService demoSlotScheduleService;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Test
    void replenishesFourteenDaysWithoutCreatingDuplicates() {
        int firstInserted = demoSlotScheduleService.replenish();
        int secondInserted = demoSlotScheduleService.replenish();

        Integer upcomingScheduleCount = jdbcTemplate.queryForObject("""
            SELECT COUNT(*)
            FROM slots
            WHERE start_at >= (
                ((CURRENT_TIMESTAMP AT TIME ZONE 'Asia/Seoul')::date + 1)::timestamp
                    AT TIME ZONE 'Asia/Seoul'
            )
              AND start_at < (
                ((CURRENT_TIMESTAMP AT TIME ZONE 'Asia/Seoul')::date + 15)::timestamp
                    AT TIME ZONE 'Asia/Seoul'
            )
            """, Integer.class);
        LocalDate latestScheduleDate = jdbcTemplate.queryForObject("""
            SELECT MAX((start_at AT TIME ZONE 'Asia/Seoul')::date)
            FROM slots
            """, LocalDate.class);

        assertThat(firstInserted)
            .isPositive()
            .isLessThanOrEqualTo(14 * SCHEDULES_PER_DAY);
        assertThat(secondInserted).isZero();
        assertThat(upcomingScheduleCount).isEqualTo(14 * SCHEDULES_PER_DAY);
        assertThat(latestScheduleDate).isEqualTo(
            LocalDate.now(ZoneId.of("Asia/Seoul")).plusDays(14)
        );
    }
}
