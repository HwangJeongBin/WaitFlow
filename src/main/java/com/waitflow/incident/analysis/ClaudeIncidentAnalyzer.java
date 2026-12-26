package com.waitflow.incident.analysis;

import com.anthropic.client.AnthropicClient;
import com.anthropic.client.okhttp.AnthropicOkHttpClient;
import com.anthropic.errors.AnthropicException;
import com.anthropic.errors.AnthropicServiceException;
import com.anthropic.models.messages.MessageCreateParams;
import com.anthropic.models.messages.StopReason;
import com.anthropic.models.messages.StructuredMessageCreateParams;
import com.waitflow.incident.config.IncidentProperties;
import com.waitflow.incident.task.IncidentTaskException;

/** 분석 결과를 글로만 받는다. Tool을 제공하지 않으므로 AI가 조치를 실행할 수 없다. */
public class ClaudeIncidentAnalyzer implements IncidentAnalyzer {

    private static final long MAX_TOKENS = 16_000L;

    private final AnthropicClient client;
    private final String model;

    public ClaudeIncidentAnalyzer(IncidentProperties properties) {
        // 재시도는 작업 테이블이 맡으므로 SDK 재시도는 끈다. 호출 한도를 정확히 세기 위해서이기도 하다.
        this(
            AnthropicOkHttpClient.builder()
                .fromEnv()
                .timeout(properties.ai().timeout())
                .maxRetries(0)
                .build(),
            properties.ai().model()
        );
    }

    ClaudeIncidentAnalyzer(AnthropicClient client, String model) {
        this.client = client;
        this.model = model;
    }

    @Override
    public IncidentAnalysis analyze(String evidence) {
        StructuredMessageCreateParams<IncidentAnalysis> params = MessageCreateParams.builder()
            .model(model)
            .maxTokens(MAX_TOKENS)
            .system(IncidentAnalysisPrompt.SYSTEM)
            .outputConfig(IncidentAnalysis.class)
            .addUserMessage(evidence)
            .build();
        try {
            var response = client.messages().create(params);
            StopReason stopReason = response.stopReason().orElse(null);
            if (!StopReason.END_TURN.equals(stopReason)) {
                boolean refused = StopReason.REFUSAL.equals(stopReason);
                throw new IncidentTaskException("AI returned no usable output: " + stopReason, !refused);
            }
            return response.content().stream()
                .flatMap(block -> block.text().stream())
                .reduce((earlier, last) -> last)
                .orElseThrow(() -> new IncidentTaskException("AI returned no text", true))
                .text();
        } catch (AnthropicServiceException exception) {
            int status = exception.statusCode();
            throw new IncidentTaskException(
                "AI returned HTTP " + status,
                status == 408 || status == 409 || status == 429 || status >= 500,
                null,
                exception
            );
        } catch (AnthropicException exception) {
            throw new IncidentTaskException(
                "AI call failed: " + exception.getClass().getSimpleName(), true, null, exception
            );
        }
    }
}
