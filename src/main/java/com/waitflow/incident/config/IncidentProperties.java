package com.waitflow.incident.config;

import java.net.URI;
import java.time.Duration;
import java.util.regex.Pattern;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties("waitflow.incident")
public record IncidentProperties(
    String webhookToken,
    @DefaultValue("30m") Duration reopenWindow,
    @DefaultValue Database database,
    @DefaultValue Worker worker,
    @DefaultValue Notify notification,
    @DefaultValue Exceptions exceptions,
    @DefaultValue GitHub github,
    @DefaultValue Ai ai
) {

    private static final int MIN_TOKEN_LENGTH = 16;

    public IncidentProperties {
        if (webhookToken == null || webhookToken.trim().length() < MIN_TOKEN_LENGTH) {
            throw new IllegalArgumentException(
                "waitflow.incident.webhook-token must have at least "
                    + MIN_TOKEN_LENGTH + " characters when incident response is enabled"
            );
        }
        webhookToken = webhookToken.trim();
    }

    /** 장애 처리 전용 Connection Pool. 기본 Pool과 별도로 Connection을 더 쓴다. */
    public record Database(
        @DefaultValue("3") int maximumPoolSize,
        @DefaultValue("5s") Duration connectionTimeout
    ) {
    }

    public record Worker(
        @DefaultValue("true") boolean enabled,
        @DefaultValue("2s") Duration pollInterval,
        @DefaultValue("5m") Duration leaseDuration,
        @DefaultValue("8") int maxAttempts,
        @DefaultValue("30s") Duration retryBaseDelay,
        @DefaultValue("30m") Duration retryMaxDelay
    ) {
    }

    /** {@code quietPeriod} 동안 같은 예외가 없으면 복구로 본다. */
    public record Exceptions(@DefaultValue("10m") Duration quietPeriod) {
    }

    /**
     * Slack Incoming Webhook과 호환되는 {@code {"text": ...}} 본문을 보낸다. {@code directAfter} 안에
     * 장애를 Database에 기록하지 못하면 기록을 기다리지 않고 직접 알린다.
     */
    public record Notify(
        @DefaultValue("") String webhookUrl,
        @DefaultValue("3s") Duration directAfter
    ) {

        public Notify {
            webhookUrl = webhookUrl.trim();
            requireHttp(webhookUrl, "waitflow.incident.notification.webhook-url");
        }

        public boolean enabled() {
            return !webhookUrl.isEmpty();
        }
    }

    public record GitHub(
        @DefaultValue("false") boolean enabled,
        @DefaultValue("https://api.github.com") String apiUrl,
        @DefaultValue("") String repository,
        @DefaultValue("") String token,
        @DefaultValue("") String readToken
    ) {

        private static final Pattern REPOSITORY = Pattern.compile("[\\w.-]+/[\\w.-]+");

        public GitHub {
            token = token.trim();
            readToken = readToken.trim();
            requireHttp(apiUrl, "waitflow.incident.github.api-url");
            if (enabled && (token.isEmpty() || !REPOSITORY.matcher(repository).matches())) {
                throw new IllegalArgumentException(
                    "GitHub token and owner/name repository are required "
                        + "when incident issue creation is enabled"
                );
            }
        }

        /** 읽기 token이 없으면 원인 후보 변경을 모으지 않는다. */
        public boolean changesEnabled() {
            return enabled && !readToken.isEmpty();
        }
    }

    public record Ai(
        @DefaultValue("false") boolean enabled,
        @DefaultValue("claude-opus-5-6") String model,
        @DefaultValue("2m") Duration timeout,
        @DefaultValue("3") int maxAttempts,
        @DefaultValue("20") int maxCallsPerDay
    ) {
    }

    private static void requireHttp(String url, String property) {
        if (url.isEmpty()) {
            return;
        }
        String scheme = URI.create(url).getScheme();
        if (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme)) {
            throw new IllegalArgumentException(property + " must use HTTP or HTTPS");
        }
    }
}
