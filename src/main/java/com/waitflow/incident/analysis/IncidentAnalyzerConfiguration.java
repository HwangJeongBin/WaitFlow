package com.waitflow.incident.analysis;

import com.waitflow.incident.config.IncidentProperties;
import com.waitflow.incident.external.IncidentHttpClient;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** 설정에서 고른 AI 하나만 만든다. 고르지 않은 쪽의 인증 정보는 필요 없다. */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(
    name = {"waitflow.incident.enabled", "waitflow.incident.ai.enabled"},
    havingValue = "true"
)
class IncidentAnalyzerConfiguration {

    @Bean
    IncidentAnalyzer incidentAnalyzer(
        IncidentProperties properties, IncidentHttpClient httpClient
    ) {
        return switch (properties.ai().provider()) {
            case CLAUDE -> new ClaudeIncidentAnalyzer(properties);
            case GEMINI -> new GeminiIncidentAnalyzer(httpClient, properties.ai());
        };
    }
}
