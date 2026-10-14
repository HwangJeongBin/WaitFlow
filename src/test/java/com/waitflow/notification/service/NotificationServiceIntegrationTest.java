package com.waitflow.notification.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.waitflow.waitlist.domain.WaitlistStatus;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.jdbc.Sql;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
@SpringBootTest
@Sql(statements = {
    "DELETE FROM reservation_idempotency_keys",
    "DELETE FROM waitlists",
    "DELETE FROM reservations"
})
class NotificationServiceIntegrationTest {

    private static final long FIRST_USER_ID = 20_001L;

    @Container
    @ServiceConnection
    static final PostgreSQLContainer<?> POSTGRES =
        new PostgreSQLContainer<>("postgres:17-alpine");

    @Autowired
    private NotificationService notificationService;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Test
    void notifiesAtMostOneHundredOldestCandidatesAcrossBothWaitlistTypes() {
        insertUsers(120);
        insertConditionWaitlists(60);
        insertSlotWaitlists(60);

        notificationService.notifyWaitingUsers(1L);

        assertThat(countByStatus(WaitlistStatus.NOTIFIED)).isEqualTo(100);
        assertThat(countByStatus(WaitlistStatus.WAITING)).isEqualTo(20);
        assertThat(jdbcTemplate.queryForObject("""
            SELECT count(*)
            FROM waitlists
            WHERE waitlist_type = 'CONDITION'
              AND status = 'NOTIFIED'
            """, Integer.class)).isEqualTo(60);
        assertThat(jdbcTemplate.queryForObject("""
            SELECT count(*)
            FROM waitlists
            WHERE waitlist_type = 'SLOT'
              AND status = 'NOTIFIED'
            """, Integer.class)).isEqualTo(40);
    }

    private void insertUsers(int count) {
        jdbcTemplate.update("""
            INSERT INTO users (id, name)
            SELECT ? + sequence_number, 'Notification User ' || sequence_number
            FROM generate_series(0, ? - 1) AS generated(sequence_number)
            ON CONFLICT (id) DO NOTHING
            """, FIRST_USER_ID, count);
    }

    private void insertConditionWaitlists(int count) {
        jdbcTemplate.update("""
            INSERT INTO waitlists (
                user_id,
                waitlist_type,
                service_name,
                available_from,
                available_until,
                status,
                created_at
            )
            SELECT ? + sequence_number,
                   'CONDITION',
                   'Premium Wash',
                   TIMESTAMPTZ '2026-10-25 08:00:00+00',
                   TIMESTAMPTZ '2026-10-25 12:00:00+00',
                   'WAITING',
                   TIMESTAMPTZ '2026-10-01 00:00:00+00'
                       + sequence_number * INTERVAL '1 second'
            FROM generate_series(0, ? - 1) AS generated(sequence_number)
            """, FIRST_USER_ID, count);
    }

    private void insertSlotWaitlists(int count) {
        jdbcTemplate.update("""
            INSERT INTO waitlists (
                user_id,
                waitlist_type,
                slot_id,
                status,
                created_at
            )
            SELECT ? + sequence_number,
                   'SLOT',
                   1,
                   'WAITING',
                   TIMESTAMPTZ '2026-10-02 00:00:00+00'
                       + sequence_number * INTERVAL '1 second'
            FROM generate_series(0, ? - 1) AS generated(sequence_number)
            """, FIRST_USER_ID + 60, count);
    }

    private int countByStatus(WaitlistStatus status) {
        return jdbcTemplate.queryForObject(
            "SELECT count(*) FROM waitlists WHERE status = ?",
            Integer.class,
            status.name()
        );
    }
}
