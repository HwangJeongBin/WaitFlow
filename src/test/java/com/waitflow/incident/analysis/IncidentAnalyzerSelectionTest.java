package com.waitflow.incident.analysis;

import static org.assertj.core.api.Assertions.assertThat;

import com.waitflow.incident.config.IncidentProperties;
import com.waitflow.incident.external.IncidentHttpClient;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;

class IncidentAnalyzerSelectionTest {

    private static final String AI = "waitflow.incident.ai.";

    private final ApplicationContextRunner context = new ApplicationContextRunner()
        .withUserConfiguration(TestConfiguration.class)
        .withPropertyValues(
            "waitflow.incident.enabled=true",
            "waitflow.incident.webhook-token=test-incident-webhook-token",
            AI + "enabled=true"
        );

    @Test
    void usesGeminiWithoutClaudeCredentials() {
        context.withPropertyValues(AI + "provider=gemini", AI + "gemini.api-key=test-gemini-key")
            .run(started -> {
                assertThat(started).getBean(IncidentAnalyzer.class)
                    .isInstanceOf(GeminiIncidentAnalyzer.class);
                var ai = started.getBean(IncidentProperties.class).ai();
                assertThat(ai.model()).isEqualTo("gemini-3.8-flash");
                assertThat(ai.maxCallsPerDay()).isEqualTo(5);
            });
    }

    @Test
    void keepsClaudeAsTheDefault() {
        context.run(started -> {
            assertThat(started).getBean(IncidentAnalyzer.class)
                .isInstanceOf(ClaudeIncidentAnalyzer.class);
            assertThat(started.getBean(IncidentProperties.class).ai().model())
                .isEqualTo("claude-opus-5-6");
        });
    }

    @Test
    void createsNoAnalyzerWhenDisabled() {
        context.withPropertyValues(AI + "enabled=false", AI + "provider=gemini")
            .run(started -> assertThat(started).doesNotHaveBean(IncidentAnalyzer.class));
    }

    @ParameterizedTest
    @CsvSource({
        "gemini, '', '', GEMINI_API_KEY is required",
        "gemini, claude-opus-5-6, test-gemini-key, must be a gemini-* model",
        "claude, gemini-3.8-flash, '', must be a claude-* model",
        "other, '', test-gemini-key, Provider",
        "gemini, '', 비밀-gemini-key, GEMINI_API_KEY has invalid characters"
    })
    void refusesToStartWithAWrongSelection(
        String provider, String model, String key, String message
    ) {
        context.withPropertyValues(
            AI + "provider=" + provider, AI + "model=" + model, AI + "gemini.api-key=" + key
        ).run(started -> {
            assertThat(started).hasFailed();
            assertThat(started.getStartupFailure()).hasStackTraceContaining(message);
            if (!key.isEmpty()) {
                assertThat(started.getStartupFailure().toString()).doesNotContain(key);
            }
        });
    }

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(IncidentProperties.class)
    @Import({IncidentAnalyzerConfiguration.class, IncidentHttpClient.class})
    static class TestConfiguration {
    }
}
