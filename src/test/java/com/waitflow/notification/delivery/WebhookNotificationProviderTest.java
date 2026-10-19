package com.waitflow.notification.delivery;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class WebhookNotificationProviderTest {

    private final ObjectMapper objectMapper = new ObjectMapper().findAndRegisterModules();
    private HttpServer server;

    @AfterEach
    void stopServer() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    void sendsWebhookContractAndStableIdempotencyKey() throws Exception {
        AtomicReference<String> body = new AtomicReference<>();
        AtomicReference<String> idempotencyKey = new AtomicReference<>();
        AtomicReference<String> eventHeader = new AtomicReference<>();
        startServer(exchange -> {
            body.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            idempotencyKey.set(exchange.getRequestHeaders().getFirst("Idempotency-Key"));
            eventHeader.set(exchange.getRequestHeaders().getFirst("X-WaitFlow-Event-Id"));
            respond(exchange, 204);
        });
        ClaimedNotificationDelivery delivery = claimed();

        provider(Duration.ofSeconds(1)).send(delivery);

        JsonNode json = objectMapper.readTree(body.get());
        assertThat(idempotencyKey.get()).isEqualTo("waitflow-notification-100");
        assertThat(eventHeader.get()).isEqualTo(delivery.eventId().toString());
        assertThat(json.get("type").asText()).isEqualTo("VACANCY_AVAILABLE");
        assertThat(json.get("deliveryId").asLong()).isEqualTo(100L);
        assertThat(json.get("waitlistId").asLong()).isEqualTo(10L);
        assertThat(json.get("userId").asLong()).isEqualTo(20L);
        assertThat(json.get("slotId").asLong()).isEqualTo(30L);
    }

    @Test
    void classifiesServerErrorAsRetryable() throws Exception {
        startServer(exchange -> respond(exchange, 503));

        assertThatThrownBy(() -> provider(Duration.ofSeconds(1)).send(claimed()))
            .isInstanceOfSatisfying(NotificationProviderException.class, exception -> {
                assertThat(exception.isRetryable()).isTrue();
                assertThat(exception.getReason()).isEqualTo("http_5xx");
            });
    }

    @Test
    void classifiesBadRequestAsPermanent() throws Exception {
        startServer(exchange -> respond(exchange, 400));

        assertThatThrownBy(() -> provider(Duration.ofSeconds(1)).send(claimed()))
            .isInstanceOfSatisfying(NotificationProviderException.class, exception -> {
                assertThat(exception.isRetryable()).isFalse();
                assertThat(exception.getReason()).isEqualTo("http_4xx");
            });
    }

    @Test
    void classifiesReadTimeoutAsRetryable() throws Exception {
        startServer(exchange -> {
            try {
                Thread.sleep(300);
                respond(exchange, 204);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
            }
        });

        assertThatThrownBy(() -> provider(Duration.ofMillis(50)).send(claimed()))
            .isInstanceOfSatisfying(NotificationProviderException.class, exception -> {
                assertThat(exception.isRetryable()).isTrue();
                assertThat(exception.getReason()).isEqualTo("timeout");
            });
    }

    private WebhookNotificationProvider provider(Duration readTimeout) {
        return new WebhookNotificationProvider(
            objectMapper,
            "http://localhost:" + server.getAddress().getPort() + "/webhook",
            "",
            Duration.ofSeconds(1),
            readTimeout
        );
    }

    private ClaimedNotificationDelivery claimed() {
        return new ClaimedNotificationDelivery(
            100L,
            UUID.randomUUID(),
            UUID.randomUUID(),
            10L,
            20L,
            30L,
            1,
            OffsetDateTime.parse("2026-10-19T04:30:00Z")
        );
    }

    private void startServer(com.sun.net.httpserver.HttpHandler handler) throws IOException {
        server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        server.createContext("/webhook", handler);
        server.start();
    }

    private void respond(HttpExchange exchange, int status) throws IOException {
        exchange.sendResponseHeaders(status, -1);
        exchange.close();
    }
}
