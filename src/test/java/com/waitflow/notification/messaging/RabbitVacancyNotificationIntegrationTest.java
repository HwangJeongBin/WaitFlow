package com.waitflow.notification.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static com.waitflow.support.UserApiTestRequest.userEntity;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.waitflow.notification.delivery.NotificationDelivery;
import com.waitflow.notification.delivery.NotificationDeliveryRepository;
import com.waitflow.notification.delivery.NotificationDeliveryStatus;
import com.waitflow.reservation.dto.ReservationCreateRequest;
import com.waitflow.reservation.dto.ReservationResponse;
import com.waitflow.waitlist.domain.Waitlist;
import com.waitflow.waitlist.domain.WaitlistStatus;
import com.waitflow.waitlist.repository.WaitlistRepository;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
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
        "waitflow.notification.delivery.enabled=true",
        "waitflow.notification.delivery.scheduling-enabled=true",
        "waitflow.notification.delivery.poll-interval=100ms",
        "waitflow.notification.dlq-replay.enabled=true",
        "management.endpoints.web.exposure.include="
            + "health,info,prometheus,notificationdlq"
    }
)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@Sql(statements = {
    "DELETE FROM notification_deliveries",
    "DELETE FROM notification_inbox",
    "DELETE FROM reservation_idempotency_keys",
    "DELETE FROM waitlists",
    "DELETE FROM reservations",
    "UPDATE slots SET reserved_count = 0"
})
class RabbitVacancyNotificationIntegrationTest {

    private static final int AMQP_PORT = 5672;
    private static final AtomicReference<String> WEBHOOK_BODY = new AtomicReference<>();
    private static final AtomicReference<String> WEBHOOK_IDEMPOTENCY_KEY =
        new AtomicReference<>();
    private static final AtomicReference<String> WEBHOOK_EVENT_ID =
        new AtomicReference<>();
    private static final HttpServer WEBHOOK_SERVER = startWebhookServer();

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
        registry.add(
            "waitflow.notification.delivery.webhook-url",
            RabbitVacancyNotificationIntegrationTest::webhookUrl
        );
    }

    @AfterAll
    static void stopWebhookServer() {
        WEBHOOK_SERVER.stop(0);
    }

    @BeforeEach
    void resetWebhookCapture() {
        WEBHOOK_BODY.set(null);
        WEBHOOK_IDEMPOTENCY_KEY.set(null);
        WEBHOOK_EVENT_ID.set(null);
    }

    @Autowired
    private TestRestTemplate restTemplate;

    @Autowired
    private WaitlistRepository waitlistRepository;

    @Autowired
    private RabbitTemplate rabbitTemplate;

    @Autowired
    private NotificationDeliveryRepository deliveryRepository;

    @Autowired
    private ObjectMapper objectMapper;

    @Test
    void notifiesWaitingUserThroughRabbitMqAfterCancellationCommit() {
        ReservationResponse reservation = restTemplate.exchange(
            "/api/v1/slots/1/reservations",
            HttpMethod.POST,
            userEntity(1L, new ReservationCreateRequest(1L)),
            ReservationResponse.class
        ).getBody();
        assertThat(reservation).isNotNull();
        Waitlist waitlist = waitlistRepository.saveAndFlush(Waitlist.create(2L, 1L));

        ResponseEntity<Void> cancellation = restTemplate.exchange(
            "/api/v1/reservations/{reservationId}",
            HttpMethod.DELETE,
            userEntity(1L),
            Void.class,
            reservation.reservationId()
        );

        assertThat(cancellation.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        awaitStatus(waitlist.getId(), WaitlistStatus.NOTIFIED);
        assertThat(waitlistRepository.findById(waitlist.getId()).orElseThrow().getNotifiedAt())
            .isNotNull();
        NotificationDelivery delivery = awaitDeliveryStatus(
            waitlist.getId(),
            NotificationDeliveryStatus.SENT
        );
        JsonNode webhookBody = readWebhookBody();
        assertThat(webhookBody.get("deliveryId").asLong()).isEqualTo(delivery.getId());
        assertThat(webhookBody.get("eventId").asText())
            .isEqualTo(delivery.getEventId().toString());
        assertThat(webhookBody.get("waitlistId").asLong()).isEqualTo(waitlist.getId());
        assertThat(webhookBody.get("userId").asLong()).isEqualTo(2L);
        assertThat(webhookBody.get("slotId").asLong()).isEqualTo(1L);
        assertThat(WEBHOOK_IDEMPOTENCY_KEY.get())
            .isEqualTo("waitflow-notification-" + delivery.getId());
        assertThat(WEBHOOK_EVENT_ID.get()).isEqualTo(delivery.getEventId().toString());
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
        awaitDeliveryStatus(waitlist.getId(), NotificationDeliveryStatus.SENT);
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

    private NotificationDelivery awaitDeliveryStatus(
        long waitlistId,
        NotificationDeliveryStatus expected
    ) {
        Instant deadline = Instant.now().plus(Duration.ofSeconds(10));
        while (Instant.now().isBefore(deadline)) {
            NotificationDelivery delivery = deliveryRepository
                .findByWaitlistIdOrderByCreatedAtDesc(waitlistId)
                .stream()
                .findFirst()
                .orElse(null);
            if (delivery != null && delivery.getStatus() == expected) {
                return delivery;
            }
            sleepForPolling();
        }
        NotificationDelivery delivery = deliveryRepository
            .findByWaitlistIdOrderByCreatedAtDesc(waitlistId)
            .stream()
            .findFirst()
            .orElseThrow();
        assertThat(delivery.getStatus()).isEqualTo(expected);
        return delivery;
    }

    private JsonNode readWebhookBody() {
        try {
            return objectMapper.readTree(WEBHOOK_BODY.get());
        } catch (IOException exception) {
            throw new IllegalStateException("Failed to read captured webhook body", exception);
        }
    }

    private void sleepForPolling() {
        try {
            Thread.sleep(100);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while awaiting delivery", exception);
        }
    }

    private static HttpServer startWebhookServer() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
            server.createContext("/waitflow", exchange -> {
                captureWebhook(exchange);
                exchange.sendResponseHeaders(204, -1);
                exchange.close();
            });
            server.start();
            return server;
        } catch (IOException exception) {
            throw new ExceptionInInitializerError(exception);
        }
    }

    private static void captureWebhook(HttpExchange exchange) throws IOException {
        WEBHOOK_BODY.set(new String(
            exchange.getRequestBody().readAllBytes(),
            StandardCharsets.UTF_8
        ));
        WEBHOOK_IDEMPOTENCY_KEY.set(
            exchange.getRequestHeaders().getFirst("Idempotency-Key")
        );
        WEBHOOK_EVENT_ID.set(
            exchange.getRequestHeaders().getFirst("X-WaitFlow-Event-Id")
        );
    }

    private static String webhookUrl() {
        return "http://localhost:" + WEBHOOK_SERVER.getAddress().getPort() + "/waitflow";
    }
}
