package com.waitflow.notification.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.waitflow.notification.delivery.NotificationDelivery;
import com.waitflow.notification.delivery.NotificationDeliveryRepository;
import com.waitflow.notification.delivery.NotificationDeliveryStatus;
import com.waitflow.notification.inbox.NotificationInboxRepository;
import com.waitflow.waitlist.domain.Waitlist;
import com.waitflow.waitlist.domain.WaitlistStatus;
import com.waitflow.waitlist.repository.WaitlistRepository;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.jdbc.Sql;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
@SpringBootTest(properties = {
    "waitflow.notification.delivery.enabled=true",
    "waitflow.notification.delivery.scheduling-enabled=false"
})
@Sql(statements = {
    "DELETE FROM notification_deliveries",
    "DELETE FROM notification_inbox",
    "DELETE FROM reservation_idempotency_keys",
    "DELETE FROM waitlists",
    "DELETE FROM reservations"
})
class NotificationServiceIntegrationTest {

    private static final long FIRST_USER_ID = 20_001L;
    private static final OffsetDateTime OCCURRED_AT = OffsetDateTime.parse(
        "2026-10-19T04:30:00Z"
    );

    @Container
    @ServiceConnection
    static final PostgreSQLContainer<?> POSTGRES =
        new PostgreSQLContainer<>("postgres:17-alpine");

    @Autowired
    private NotificationService notificationService;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private WaitlistRepository waitlistRepository;

    @Autowired
    private MeterRegistry meterRegistry;

    @Autowired
    private NotificationInboxRepository inboxRepository;

    @Autowired
    private NotificationDeliveryRepository deliveryRepository;

    @Test
    void notifiesAtMostOneHundredOldestCandidatesAcrossBothWaitlistTypes() {
        insertUsers(120);
        insertConditionWaitlists(60);
        insertSlotWaitlists(60);

        notificationService.notifyWaitingUsers(UUID.randomUUID(), 1L, OCCURRED_AT);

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
        assertThat(deliveryRepository.countByStatus(NotificationDeliveryStatus.PENDING))
            .isEqualTo(100);
    }

    @Test
    void ignoresDuplicateNotificationProcessingForAlreadyNotifiedWaitlist() {
        Waitlist waitlist = waitlistRepository.saveAndFlush(Waitlist.create(1L, 1L));
        UUID eventId = UUID.randomUUID();
        double notificationsBefore = meterRegistry
            .counter("waitflow.notification.users")
            .count();

        notificationService.notifyWaitingUsers(eventId, 1L, OCCURRED_AT);
        OffsetDateTime firstNotifiedAt = waitlistRepository.findById(waitlist.getId())
            .orElseThrow()
            .getNotifiedAt();
        notificationService.notifyWaitingUsers(eventId, 1L, OCCURRED_AT);

        Waitlist processedTwice = waitlistRepository.findById(waitlist.getId()).orElseThrow();
        assertThat(processedTwice.getStatus()).isEqualTo(WaitlistStatus.NOTIFIED);
        assertThat(processedTwice.getNotifiedAt()).isEqualTo(firstNotifiedAt);
        assertThat(meterRegistry.counter("waitflow.notification.users").count())
            .isEqualTo(notificationsBefore + 1);
        assertThat(inboxRepository.count()).isEqualTo(1);
        assertThat(deliveryRepository.count()).isEqualTo(1);
    }

    @Test
    void processesConcurrentDuplicateEventOnlyOnce() throws Exception {
        Waitlist waitlist = waitlistRepository.saveAndFlush(Waitlist.create(1L, 1L));
        UUID eventId = UUID.randomUUID();
        double notificationsBefore = meterRegistry
            .counter("waitflow.notification.users")
            .count();

        notifyConcurrently(eventId, eventId);

        assertThat(waitlistRepository.findById(waitlist.getId()).orElseThrow().getStatus())
            .isEqualTo(WaitlistStatus.NOTIFIED);
        assertThat(inboxRepository.count()).isEqualTo(1);
        assertThat(deliveryRepository.count()).isEqualTo(1);
        assertThat(meterRegistry.counter("waitflow.notification.users").count())
            .isEqualTo(notificationsBefore + 1);
    }

    @Test
    void serializesDifferentEventsForTheSameSlot() throws Exception {
        insertUsers(180);
        insertSlotWaitlists(120);
        double notificationsBefore = meterRegistry
            .counter("waitflow.notification.users")
            .count();

        notifyConcurrently(UUID.randomUUID(), UUID.randomUUID());

        assertThat(countByStatus(WaitlistStatus.NOTIFIED)).isEqualTo(120);
        assertThat(countByStatus(WaitlistStatus.WAITING)).isZero();
        assertThat(inboxRepository.count()).isEqualTo(2);
        assertThat(deliveryRepository.count()).isEqualTo(120);
        assertThat(meterRegistry.counter("waitflow.notification.users").count())
            .isEqualTo(notificationsBefore + 120);
    }

    @Test
    void rollsBackWaitlistAndInboxWhenDeliveryCreationFails() {
        Waitlist waitlist = waitlistRepository.saveAndFlush(Waitlist.create(1L, 1L));
        UUID eventId = UUID.randomUUID();
        deliveryRepository.saveAndFlush(NotificationDelivery.pending(
            eventId,
            waitlist.getId(),
            waitlist.getUserId(),
            1L,
            OCCURRED_AT
        ));

        assertThatThrownBy(() -> notificationService.notifyWaitingUsers(
            eventId,
            1L,
            OCCURRED_AT
        )).isInstanceOf(DataIntegrityViolationException.class);

        assertThat(waitlistRepository.findById(waitlist.getId()).orElseThrow().getStatus())
            .isEqualTo(WaitlistStatus.WAITING);
        assertThat(inboxRepository.findById(eventId)).isEmpty();
        assertThat(deliveryRepository.count()).isEqualTo(1);
    }

    private void notifyConcurrently(UUID firstEventId, UUID secondEventId) throws Exception {
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            List<Future<?>> futures = List.of(
                executor.submit(() -> notifyWhenReleased(firstEventId, ready, start)),
                executor.submit(() -> notifyWhenReleased(secondEventId, ready, start))
            );
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            for (Future<?> future : futures) {
                future.get(10, TimeUnit.SECONDS);
            }
        } finally {
            executor.shutdownNow();
        }
    }

    private void notifyWhenReleased(
        UUID eventId,
        CountDownLatch ready,
        CountDownLatch start
    ) {
        ready.countDown();
        try {
            if (!start.await(5, TimeUnit.SECONDS)) {
                throw new IllegalStateException("Timed out awaiting concurrent notification");
            }
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(
                "Interrupted while awaiting concurrent notification",
                exception
            );
        }
        notificationService.notifyWaitingUsers(eventId, 1L, OCCURRED_AT);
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
