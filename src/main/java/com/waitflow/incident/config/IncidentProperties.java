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

    /** {@code model}을 비우면 {@code provider}의 기본 모델을 쓴다. */
    public record Ai(
        @DefaultValue("false") boolean enabled,
        @DefaultValue("claude") Provider provider,
        @DefaultValue("") String model,
        @DefaultValue("2m") Duration timeout,
        @DefaultValue("3") int maxAttempts,
        @DefaultValue("5") int maxCallsPerDay,
        @DefaultValue Gemini gemini
    ) {

        public Ai {
            model = model.isBlank() ? provider.defaultModel : model.trim();
            if (enabled && !model.startsWith(provider.modelPrefix)) {
                throw new IllegalArgumentException(
                    "waitflow.incident.ai.model must be a " + provider.modelPrefix + "* model "
                        + "when waitflow.incident.ai.provider is " + provider
                );
            }
            if (enabled && provider == Provider.GEMINI && gemini.apiKey().isEmpty()) {
                throw new IllegalArgumentException(
                    "GEMINI_API_KEY is required when waitflow.incident.ai.provider is GEMINI"
                );
            }
        }
    }

    public enum Provider {
        CLAUDE("claude-", "claude-opus-5-6"),
        GEMINI("gemini-", "gemini-3.8-flash");

        private final String modelPrefix;
        private final String defaultModel;

        Provider(String modelPrefix, String defaultModel) {
            this.modelPrefix = modelPrefix;
            this.defaultModel = defaultModel;
        }
    }

    public record Gemini(
        @DefaultValue("") String apiKey,
        @DefaultValue("https://generativelanguage.googleapis.com") String apiUrl
    ) {

        public Gemini {
            apiKey = apiKey.trim();
            // HTTP 클라이언트는 잘못된 Header 값을 오류 문구에 그대로 넣으므로 먼저 거른다.
            if (!apiKey.chars().allMatch(character -> character > ' ' && character < 127)) {
                throw new IllegalArgumentException("GEMINI_API_KEY has invalid characters");
            }
            requireHttp(apiUrl, "waitflow.incident.ai.gemini.api-url");
        }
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
