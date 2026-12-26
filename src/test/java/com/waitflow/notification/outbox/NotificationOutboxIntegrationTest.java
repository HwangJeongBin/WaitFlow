package com.waitflow.notification.outbox;

import static org.assertj.core.api.Assertions.assertThat;
import static com.waitflow.support.UserApiTestRequest.userEntity;

import com.waitflow.notification.service.NotificationService;
import com.waitflow.notification.service.VacancyNotificationDispatcher;
import com.waitflow.notification.messaging.VacancyNotificationMessage;
import com.waitflow.reservation.domain.ReservationStatus;
import com.waitflow.reservation.dto.ReservationCreateRequest;
import com.waitflow.reservation.dto.ReservationResponse;
import com.waitflow.reservation.event.ReservationCanceledEvent;
import com.waitflow.reservation.repository.ReservationRepository;
import com.waitflow.slot.repository.SlotRepository;
import com.waitflow.waitlist.domain.Waitlist;
import com.waitflow.waitlist.domain.WaitlistStatus;
import com.waitflow.waitlist.repository.WaitlistRepository;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
        "waitflow.notification.mq-enabled=true",
        "waitflow.notification.outbox.scheduling-enabled=false",
        "waitflow.notification.outbox.retry-base-delay=10ms",
        "waitflow.notification.outbox.retry-max-delay=20ms",
        "waitflow.notification.outbox.retention=1d",
        "waitflow.notification.outbox.cleanup-batch-size=1",
        "waitflow.cache.slot.enabled=false",
        "spring.rabbitmq.listener.simple.auto-startup=false"
    }
)
@Import(NotificationOutboxIntegrationTest.DispatcherConfiguration.class)
@Sql(statements = {
    "DELETE FROM notification_inbox",
    "DELETE FROM notification_outbox",
    "DELETE FROM reservation_idempotency_keys",
    "DELETE FROM waitlists",
    "DELETE FROM reservations",
    "UPDATE slots SET reserved_count = 0, version = 0 WHERE id = 1"
})
class NotificationOutboxIntegrationTest {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer<?> POSTGRES =
        new PostgreSQLContainer<>("postgres:17-alpine");

    @Autowired
    private TestRestTemplate restTemplate;

    @Autowired
    private NotificationOutboxPublisher outboxPublisher;

    @Autowired
    private NotificationOutboxRepository outboxRepository;

    @Autowired
    private NotificationOutboxCleanupService cleanupService;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private ReservationRepository reservationRepository;

    @Autowired
    private SlotRepository slotRepository;

    @Autowired
    private WaitlistRepository waitlistRepository;

    @Autowired
    private FailingThenSucceedingDispatcher dispatcher;

    @Autowired
    private ApplicationEventPublisher eventPublisher;

    @Autowired
    private TransactionTemplate transactionTemplate;

    @BeforeEach
    void resetDispatcher() {
        dispatcher.reset();
    }

    @Test
    void storesCancellationAtomicallyAndRetriesUntilPublishingSucceeds() throws Exception {
        ReservationResponse reservation = reserve(1L);
        Waitlist waitlist = waitlistRepository.saveAndFlush(Waitlist.create(2L, 1L));
        dispatcher.fail();

        ResponseEntity<Void> canceled = cancel(reservation.reservationId());

        assertThat(canceled.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(reservationRepository.findById(reservation.reservationId()).orElseThrow()
            .getStatus()).isEqualTo(ReservationStatus.CANCELED);
        assertThat(slotRepository.findById(1L).orElseThrow().getReservedCount()).isZero();
        NotificationOutboxEvent pending = onlyOutboxEvent();
        assertThat(pending.getStatus()).isEqualTo(NotificationOutboxStatus.PENDING);

        assertThat(outboxPublisher.publishPending()).isEqualTo(1);

        NotificationOutboxEvent failed = onlyOutboxEvent();
        assertThat(failed.getStatus()).isEqualTo(NotificationOutboxStatus.PENDING);
        assertThat(failed.getAttempts()).isEqualTo(1);
        assertThat(failed.getLastError()).contains("simulated broker failure");
        assertThat(waitlistRepository.findById(waitlist.getId()).orElseThrow().getStatus())
            .isEqualTo(WaitlistStatus.WAITING);

        dispatcher.succeed();
        Thread.sleep(30);
        assertThat(outboxPublisher.publishPending()).isEqualTo(1);

        NotificationOutboxEvent published = onlyOutboxEvent();
        assertThat(published.getStatus()).isEqualTo(NotificationOutboxStatus.PUBLISHED);
        assertThat(published.getPublishedAt()).isNotNull();
        assertThat(dispatcher.attempts()).isEqualTo(2);
        assertThat(waitlistRepository.findById(waitlist.getId()).orElseThrow().getStatus())
            .isEqualTo(WaitlistStatus.NOTIFIED);
    }

    @Test
    void doesNotStoreOutboxEventWhenPublishingTransactionRollsBack() {
        transactionTemplate.executeWithoutResult(status -> {
            eventPublisher.publishEvent(ReservationCanceledEvent.create(1L));
            status.setRollbackOnly();
        });

        assertThat(outboxRepository.count()).isZero();
    }

    @Test
    void deletesOnlyExpiredPublishedEventsInBoundedBatches() {
        long firstExpiredId = savePublishedEvent();
        long secondExpiredId = savePublishedEvent();
        long recentPublishedId = savePublishedEvent();
        long pendingId = outboxRepository.saveAndFlush(newOutboxEvent())
            .getId();
        jdbcTemplate.update(
            """
            UPDATE notification_outbox
            SET published_at = CURRENT_TIMESTAMP - INTERVAL '2 days'
            WHERE id IN (?, ?)
            """,
            firstExpiredId,
            secondExpiredId
        );

        assertThat(cleanupService.deleteExpiredPublished()).isEqualTo(1);
        assertThat(outboxRepository.count()).isEqualTo(3);
        assertThat(countExpiredPublished()).isEqualTo(1);
        assertThat(outboxRepository.existsById(recentPublishedId)).isTrue();
        assertThat(outboxRepository.existsById(pendingId)).isTrue();

        assertThat(cleanupService.deleteExpiredPublished()).isEqualTo(1);
        assertThat(cleanupService.deleteExpiredPublished()).isZero();
        assertThat(outboxRepository.count()).isEqualTo(2);
        assertThat(countExpiredPublished()).isZero();
        assertThat(outboxRepository.existsById(recentPublishedId)).isTrue();
        assertThat(outboxRepository.existsById(pendingId)).isTrue();
    }

    @Test
    void exposesPendingBacklogMetrics() {
        outboxRepository.saveAndFlush(newOutboxEvent());

        ResponseEntity<String> metrics = restTemplate.getForEntity(
            "/actuator/prometheus",
            String.class
        );

        assertThat(metrics.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(metrics.getBody())
            .contains(
                "waitflow_notification_outbox_pending{application=\"waitflow\"} 1.0"
            )
            .contains(
                "waitflow_notification_outbox_oldest_age_seconds"
                    + "{application=\"waitflow\"}"
            );
    }

    @Test
    void countsClaimedEventsAsBacklogAndNeverCleansThemUp() {
        long claimedId = outboxRepository.saveAndFlush(newOutboxEvent()).getId();
        jdbcTemplate.update(
            """
            UPDATE notification_outbox
            SET status = 'PUBLISHING',
                claim_token = gen_random_uuid(),
                lease_until = CURRENT_TIMESTAMP + INTERVAL '3 minutes',
                created_at = CURRENT_TIMESTAMP - INTERVAL '30 days'
            """
        );

        assertThat(cleanupService.deleteExpiredPublished()).isZero();
        assertThat(outboxRepository.existsById(claimedId)).isTrue();
        String metrics = restTemplate.getForObject("/actuator/prometheus", String.class);
        assertThat(metrics)
            .contains("waitflow_notification_outbox_pending{application=\"waitflow\"} 1.0")
            .contains("waitflow_notification_outbox_publishing{application=\"waitflow\"} 1.0")
            .containsPattern(
                "waitflow_notification_outbox_oldest_age_seconds"
                    + "\\{application=\"waitflow\"} 25920\\d\\d\\.0"
            );
    }

    private ReservationResponse reserve(long userId) {
        ResponseEntity<ReservationResponse> response = restTemplate.exchange(
            "/api/v1/slots/1/reservations",
            HttpMethod.POST,
            userEntity(userId, new ReservationCreateRequest(userId)),
            ReservationResponse.class
        );
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(response.getBody()).isNotNull();
        return response.getBody();
    }

    private ResponseEntity<Void> cancel(long reservationId) {
        return restTemplate.exchange(
            "/api/v1/reservations/{reservationId}",
            HttpMethod.DELETE,
            userEntity(1L),
            Void.class,
            reservationId
        );
    }

    private NotificationOutboxEvent onlyOutboxEvent() {
        assertThat(outboxRepository.findAll()).hasSize(1);
        return outboxRepository.findAll().getFirst();
    }

    private long savePublishedEvent() {
        long id = outboxRepository.saveAndFlush(newOutboxEvent()).getId();
        jdbcTemplate.update(
            """
            UPDATE notification_outbox
            SET status = 'PUBLISHED', published_at = CURRENT_TIMESTAMP
            WHERE id = ?
            """,
            id
        );
        return id;
    }

    private NotificationOutboxEvent newOutboxEvent() {
        return NotificationOutboxEvent.vacancy(
            UUID.randomUUID(),
            1L,
            OffsetDateTime.now(ZoneOffset.UTC)
        );
    }

    private long countExpiredPublished() {
        Long count = jdbcTemplate.queryForObject(
            """
            SELECT COUNT(*)
            FROM notification_outbox
            WHERE status = 'PUBLISHED'
              AND published_at < CURRENT_TIMESTAMP - INTERVAL '1 day'
            """,
            Long.class
        );
        return count == null ? 0 : count;
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class DispatcherConfiguration {

        @Bean
        @Primary
        FailingThenSucceedingDispatcher testVacancyNotificationDispatcher(
            NotificationService notificationService
        ) {
            return new FailingThenSucceedingDispatcher(notificationService);
        }
    }

    static class FailingThenSucceedingDispatcher implements VacancyNotificationDispatcher {

        private final NotificationService notificationService;
        private final AtomicBoolean failing = new AtomicBoolean();
        private final AtomicInteger attempts = new AtomicInteger();

        FailingThenSucceedingDispatcher(NotificationService notificationService) {
            this.notificationService = notificationService;
        }

        @Override
        public void dispatch(VacancyNotificationMessage message) {
            attempts.incrementAndGet();
            if (failing.get()) {
                throw new IllegalStateException("simulated broker failure");
            }
            notificationService.notifyWaitingUsers(
                message.eventId(),
                message.slotId(),
                message.occurredAt()
            );
        }

        void fail() {
            failing.set(true);
        }

        void succeed() {
            failing.set(false);
        }

        int attempts() {
            return attempts.get();
        }

        void reset() {
            failing.set(false);
            attempts.set(0);
        }
    }
}
