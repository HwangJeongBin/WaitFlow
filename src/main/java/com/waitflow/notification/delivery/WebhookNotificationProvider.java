package com.waitflow.notification.delivery;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(
    name = {
        "waitflow.notification.delivery.enabled",
        "waitflow.notification.delivery.scheduling-enabled"
    },
    havingValue = "true",
    matchIfMissing = false
)
public class WebhookNotificationProvider implements NotificationProvider {

    private static final String IDEMPOTENCY_KEY_PREFIX = "waitflow-notification-";

    private final ObjectMapper objectMapper;
    private final URI webhookUri;
    private final String authToken;
    private final Duration readTimeout;
    private final HttpClient httpClient;

    public WebhookNotificationProvider(
        ObjectMapper objectMapper,
        @Value("${waitflow.notification.delivery.webhook-url:}") String webhookUrl,
        @Value("${waitflow.notification.delivery.webhook-token:}") String authToken,
        @Value("${waitflow.notification.delivery.connect-timeout:1s}")
        Duration connectTimeout,
        @Value("${waitflow.notification.delivery.read-timeout:3s}")
        Duration readTimeout
    ) {
        this.objectMapper = objectMapper;
        this.webhookUri = validateWebhookUri(webhookUrl);
        this.authToken = authToken == null ? "" : authToken.trim();
        this.readTimeout = readTimeout;
        this.httpClient = HttpClient.newBuilder()
            .connectTimeout(connectTimeout)
            .build();
    }

    @Override
    public void send(ClaimedNotificationDelivery delivery) {
        HttpRequest.Builder request = HttpRequest.newBuilder(webhookUri)
            .timeout(readTimeout)
            .header("Content-Type", "application/json")
            .header("Idempotency-Key", IDEMPOTENCY_KEY_PREFIX + delivery.id())
            .header("X-WaitFlow-Event-Id", delivery.eventId().toString())
            .POST(HttpRequest.BodyPublishers.ofString(serialize(delivery)));
        if (!authToken.isBlank()) {
            request.header("Authorization", "Bearer " + authToken);
        }

        try {
            HttpResponse<Void> response = httpClient.send(
                request.build(),
                HttpResponse.BodyHandlers.discarding()
            );
            requireSuccessful(response.statusCode());
        } catch (HttpTimeoutException exception) {
            throw new NotificationProviderException(
                "Webhook request timed out",
                exception,
                true,
                "timeout"
            );
        } catch (IOException exception) {
            throw new NotificationProviderException(
                "Webhook connection failed",
                exception,
                true,
                "connection"
            );
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new NotificationProviderException(
                "Webhook request was interrupted",
                exception,
                true,
                "internal"
            );
        }
    }

    private String serialize(ClaimedNotificationDelivery delivery) {
        try {
            return objectMapper.writeValueAsString(WebhookNotificationRequest.from(delivery));
        } catch (JsonProcessingException exception) {
            throw new NotificationProviderException(
                "Webhook request serialization failed",
                exception,
                true,
                "internal"
            );
        }
    }

    private void requireSuccessful(int statusCode) {
        if (statusCode >= 200 && statusCode < 300) {
            return;
        }
        boolean retryable = statusCode == 408
            || statusCode == 429
            || statusCode >= 500;
        String reason;
        if (statusCode >= 500) {
            reason = "http_5xx";
        } else if (statusCode >= 400) {
            reason = "http_4xx";
        } else {
            reason = "http_other";
        }
        throw new NotificationProviderException(
            "Webhook returned HTTP " + statusCode,
            retryable,
            reason
        );
    }

    private URI validateWebhookUri(String webhookUrl) {
        if (webhookUrl == null || webhookUrl.isBlank()) {
            throw new IllegalStateException(
                "Webhook URL is required when notification delivery is enabled"
            );
        }
        URI uri = URI.create(webhookUrl.trim());
        if (
            !uri.isAbsolute()
                || !("http".equalsIgnoreCase(uri.getScheme())
                    || "https".equalsIgnoreCase(uri.getScheme()))
        ) {
            throw new IllegalArgumentException("Webhook URL must use HTTP or HTTPS");
        }
        return uri;
    }
}
