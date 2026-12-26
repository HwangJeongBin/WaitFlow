package com.waitflow.incident.external;

import com.waitflow.incident.config.ConditionalOnIncidentEnabled;
import com.waitflow.incident.task.IncidentTaskException;
import java.io.IOException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import org.springframework.stereotype.Component;

/** 오류 문구에 URL을 넣지 않는다. Webhook URL 자체가 비밀 값이기 때문이다. */
@Component
@ConditionalOnIncidentEnabled
public class IncidentHttpClient {

    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(3);
    private static final Duration MAX_RETRY_AFTER = Duration.ofHours(1);

    private final HttpClient httpClient = HttpClient.newBuilder()
        .connectTimeout(CONNECT_TIMEOUT)
        .build();

    public String send(String target, HttpRequest request) {
        HttpResponse<String> response;
        try {
            response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
        } catch (IOException exception) {
            throw new IncidentTaskException(target + " connection failed", true, null, exception);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IncidentTaskException(target + " call interrupted", true, null, exception);
        }
        int status = response.statusCode();
        if (status >= 200 && status < 300) {
            return response.body();
        }
        Duration retryAfter = retryAfter(response);
        // GitHub는 호출 한도 초과를 403으로도 알린다.
        boolean rateLimited = status == 429 || (status == 403 && (retryAfter != null
            || "0".equals(response.headers().firstValue("x-ratelimit-remaining").orElse(""))));
        throw new IncidentTaskException(
            target + " returned HTTP " + status,
            rateLimited || status == 408 || status >= 500,
            retryAfter,
            null
        );
    }

    private Duration retryAfter(HttpResponse<?> response) {
        String value = response.headers().firstValue("retry-after").orElse("");
        if (!value.matches("\\d{1,9}")) {
            return null;
        }
        Duration delay = Duration.ofSeconds(Long.parseLong(value));
        return delay.compareTo(MAX_RETRY_AFTER) > 0 ? MAX_RETRY_AFTER : delay;
    }
}
