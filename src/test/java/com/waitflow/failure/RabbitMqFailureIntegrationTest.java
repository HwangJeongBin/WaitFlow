package com.waitflow.failure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static com.waitflow.support.UserApiTestRequest.userEntity;

import com.waitflow.notification.outbox.NotificationOutboxRepository;
import com.waitflow.notification.outbox.NotificationOutboxStatus;
import com.waitflow.reservation.domain.ReservationStatus;
import com.waitflow.reservation.dto.ReservationCreateRequest;
import com.waitflow.reservation.dto.ReservationResponse;
import com.waitflow.reservation.repository.ReservationRepository;
import com.waitflow.slot.repository.SlotRepository;
import com.waitflow.waitlist.domain.Waitlist;
import com.waitflow.waitlist.domain.WaitlistStatus;
import com.waitflow.waitlist.repository.WaitlistRepository;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.jdbc.Sql;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
        "waitflow.notification.mq-enabled=true",
        "waitflow.cache.slot.enabled=false",
        "spring.rabbitmq.connection-timeout=1s"
    }
)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@Sql(statements = {
    "DELETE FROM notification_inbox",
    "DELETE FROM reservation_idempotency_keys",
    "DELETE FROM waitlists",
    "DELETE FROM reservations",
    "UPDATE slots SET reserved_count = 0, version = 0 WHERE id = 1"
})
class RabbitMqFailureIntegrationTest {

    private static final int AMQP_PORT = 5672;

    @Container
    @ServiceConnection
    static final PostgreSQLContainer<?> POSTGRES =
        new PostgreSQLContainer<>("postgres:17-alpine");

    @Container
    static final GenericContainer<?> RABBITMQ =
        new GenericContainer<>("rabbitmq:4-alpine")
            .withEnv("RABBITMQ_DEFAULT_USER", "waitflow")
            .withEnv("RABBITMQ_DEFAULT_PASS", "waitflow")
            .withExposedPorts(AMQP_PORT);

    @DynamicPropertySource
    static void rabbitProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.rabbitmq.host", RABBITMQ::getHost);
        registry.add("spring.rabbitmq.port", () -> RABBITMQ.getMappedPort(AMQP_PORT));
        registry.add("spring.rabbitmq.username", () -> "waitflow");
        registry.add("spring.rabbitmq.password", () -> "waitflow");
    }

    @Autowired
    private TestRestTemplate restTemplate;

    @Autowired
    private ReservationRepository reservationRepository;

    @Autowired
    private SlotRepository slotRepository;

    @Autowired
    private WaitlistRepository waitlistRepository;

    @Autowired
    private NotificationOutboxRepository outboxRepository;

    @Test
    void commitsCancellationAndRetainsPendingOutboxWhenBrokerIsDown() {
        ReservationResponse reservation = restTemplate.exchange(
            "/api/v1/slots/1/reservations",
            HttpMethod.POST,
            userEntity(1L, new ReservationCreateRequest(1L)),
            ReservationResponse.class
        ).getBody();
        assertThat(reservation).isNotNull();
        Waitlist waitlist = waitlistRepository.saveAndFlush(Waitlist.create(2L, 1L));

        RABBITMQ.stop();

        ResponseEntity<Void> canceled = restTemplate.exchange(
            "/api/v1/reservations/{reservationId}",
            HttpMethod.DELETE,
            userEntity(1L),
            Void.class,
            reservation.reservationId()
        );

        assertThat(canceled.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(reservationRepository.findById(reservation.reservationId()).orElseThrow()
            .getStatus()).isEqualTo(ReservationStatus.CANCELED);
        assertThat(slotRepository.findById(1L).orElseThrow().getReservedCount()).isZero();
        assertThat(waitlistRepository.findById(waitlist.getId()).orElseThrow().getStatus())
            .isEqualTo(WaitlistStatus.WAITING);
        // 발행에 실패한 이벤트가 임대를 반납하고 재시도 대기 상태로 돌아왔는지 확인한다.
        await().atMost(Duration.ofSeconds(30)).untilAsserted(() ->
            assertThat(outboxRepository.findAll()).singleElement().satisfies(event -> {
                assertThat(event.getAttempts()).isPositive();
                assertThat(event.getLastError()).isNotBlank();
                assertThat(event.getStatus()).isEqualTo(NotificationOutboxStatus.PENDING);
            })
        );
        assertThat(outboxRepository.findAll()).singleElement().satisfies(event -> {
            assertThat(event.getStatus()).isEqualTo(NotificationOutboxStatus.PENDING);
            assertThat(event.getSlotId()).isEqualTo(1L);
            assertThat(event.getEventId()).isNotNull();
            assertThat(event.getOccurredAt()).isNotNull();
        });
    }
}
