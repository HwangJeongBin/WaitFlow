package com.waitflow.incident.external;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.waitflow.incident.config.ConditionalOnIncidentEnabled;
import com.waitflow.incident.config.IncidentProperties;
import java.net.URI;
import java.net.http.HttpRequest;
import java.time.Duration;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnIncidentEnabled
public class IncidentNotifier {

    private static final Duration TIMEOUT = Duration.ofSeconds(5);

    private final IncidentHttpClient httpClient;
    private final ObjectMapper objectMapper;
    private final IncidentProperties.Notify properties;

    public IncidentNotifier(
        IncidentHttpClient httpClient,
        ObjectMapper objectMapper,
        IncidentProperties properties
    ) {
        this.httpClient = httpClient;
        this.objectMapper = objectMapper;
        this.properties = properties.notification();
    }

    public void send(String idempotencyKey, String text) {
        // Slack에서 <!channel> 같은 제어 문구로 해석되지 않게 한다.
        String safeText = text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
        String body = objectMapper.createObjectNode().put("text", safeText).toString();
        httpClient.send("notification channel", HttpRequest.newBuilder(
                URI.create(properties.webhookUrl()))
            .timeout(TIMEOUT)
            .header("Content-Type", "application/json; charset=utf-8")
            .header("Idempotency-Key", idempotencyKey)
            .POST(HttpRequest.BodyPublishers.ofString(body))
            .build());
    }
}
