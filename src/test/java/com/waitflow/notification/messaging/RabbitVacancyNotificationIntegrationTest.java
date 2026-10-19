package com.waitflow.notification.messaging;

import static org.assertj.core.api.Assertions.assertThat;

import com.waitflow.reservation.dto.ReservationCreateRequest;
import com.waitflow.reservation.dto.ReservationResponse;
import com.waitflow.waitlist.domain.Waitlist;
import com.waitflow.waitlist.domain.WaitlistStatus;
import com.waitflow.waitlist.repository.WaitlistRepository;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.annotation.DirtiesContext;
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
        "waitflow.notification.dlq-replay.enabled=true",
        "management.endpoints.web.exposure.include="
            + "health,info,prometheus,notificationdlq"
    }
)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@Sql(statements = {
    "DELETE FROM notification_inbox",
    "DELETE FROM reservation_idempotency_keys",
    "DELETE FROM waitlists",
    "DELETE FROM reservations",
    "UPDATE slots SET reserved_count = 0"
})
class RabbitVacancyNotificationIntegrationTest {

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
    private WaitlistRepository waitlistRepository;

    @Autowired
    private RabbitTemplate rabbitTemplate;

    @Test
    void notifiesWaitingUserThroughRabbitMqAfterCancellationCommit() {
        ReservationResponse reservation = restTemplate.postForEntity(
            "/api/v1/slots/1/reservations",
            new ReservationCreateRequest(1L),
            ReservationResponse.class
        ).getBody();
        assertThat(reservation).isNotNull();
        Waitlist waitlist = waitlistRepository.saveAndFlush(Waitlist.create(2L, 1L));

        ResponseEntity<Void> cancellation = restTemplate.exchange(
            "/api/v1/reservations/{reservationId}",
            HttpMethod.DELETE,
            HttpEntity.EMPTY,
            Void.class,
            reservation.reservationId()
        );

        assertThat(cancellation.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        awaitStatus(waitlist.getId(), WaitlistStatus.NOTIFIED);
        assertThat(waitlistRepository.findById(waitlist.getId()).orElseThrow().getNotifiedAt())
            .isNotNull();
    }

    @Test
    void replaysConfirmedDeadLetterAndNotifiesWaitingUser() {
        Waitlist waitlist = waitlistRepository.saveAndFlush(Waitlist.create(2L, 1L));
        rabbitTemplate.invoke(operations -> {
            operations.convertAndSend(
                RabbitNotificationConfiguration.DEAD_LETTER_EXCHANGE,
                RabbitNotificationConfiguration.DEAD_LETTER_ROUTING_KEY,
                new VacancyNotificationMessage(
                    VacancyNotificationMessage.CURRENT_VERSION,
                    UUID.randomUUID(),
                    1L,
                    OffsetDateTime.now(ZoneOffset.UTC)
                )
            );
            operations.waitForConfirmsOrDie(5_000);
            return null;
        });

        ResponseEntity<DeadLetterReplayResult> replay = restTemplate.postForEntity(
            "/actuator/notificationdlq",
            Map.of("limit", 1),
            DeadLetterReplayResult.class
        );

        assertThat(replay.getStatusCode()).isEqualTo(HttpStatus.OK);
        DeadLetterReplayResult result = replay.getBody();
        assertThat(result).isNotNull();
        assertThat(result.requested()).isEqualTo(1);
        assertThat(result.replayed()).isEqualTo(1);
        assertThat(result.dlqEmpty()).isTrue();
        awaitStatus(waitlist.getId(), WaitlistStatus.NOTIFIED);
    }

    private void awaitStatus(long waitlistId, WaitlistStatus expected) {
        Instant deadline = Instant.now().plus(Duration.ofSeconds(10));
        while (Instant.now().isBefore(deadline)) {
            WaitlistStatus actual = waitlistRepository.findById(waitlistId)
                .orElseThrow()
                .getStatus();
            if (actual == expected) {
                return;
            }
            try {
                Thread.sleep(100);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("Interrupted while awaiting notification", exception);
            }
        }

        assertThat(waitlistRepository.findById(waitlistId).orElseThrow().getStatus())
            .isEqualTo(expected);
    }
}
