package com.waitflow.incident.analysis;

import com.fasterxml.jackson.annotation.JsonSetter;
import com.fasterxml.jackson.annotation.Nulls;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.waitflow.incident.config.IncidentProperties;
import com.waitflow.incident.external.IncidentHttpClient;
import com.waitflow.incident.task.IncidentTaskException;
import java.net.URI;
import java.net.http.HttpRequest;
import java.util.Set;

/**
 * Gemini API의 {@code generateContent}를 호출한다. Tool을 제공하지 않으므로 AI가 조치를 실행할 수
 * 없다. API Key는 Header로만 보내 URL과 오류 문구에 남지 않게 한다.
 */
public class GeminiIncidentAnalyzer implements IncidentAnalyzer {

    private static final int MAX_TOKENS = 16_000;
    /** 같은 자료를 다시 보내도 결과가 같을 종료 사유. */
    private static final Set<String> REFUSALS = Set.of(
        "SAFETY", "RECITATION", "LANGUAGE", "BLOCKLIST", "PROHIBITED_CONTENT", "SPII"
    );

    // 필드가 빠지거나 다른 값이 오면 형식 오류로 본다.
    private final ObjectMapper mapper = JsonMapper.builder()
        .enable(
            DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES,
            DeserializationFeature.FAIL_ON_NULL_CREATOR_PROPERTIES,
            DeserializationFeature.FAIL_ON_NUMBERS_FOR_ENUMS,
            DeserializationFeature.FAIL_ON_TRAILING_TOKENS
        )
        .defaultSetterInfo(JsonSetter.Value.forContentNulls(Nulls.FAIL))
        .build();
    private final IncidentHttpClient httpClient;
    private final IncidentProperties.Ai properties;

    GeminiIncidentAnalyzer(IncidentHttpClient httpClient, IncidentProperties.Ai properties) {
        this.httpClient = httpClient;
        this.properties = properties;
    }

    @Override
    public IncidentAnalysis analyze(String evidence) {
        URI uri = URI.create(
            properties.gemini().apiUrl() + "/v1beta/models/" + properties.model()
                + ":generateContent"
        );
        HttpRequest request = HttpRequest.newBuilder(uri)
            .timeout(properties.timeout())
            .header("x-goog-api-key", properties.gemini().apiKey())
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(body(evidence).toString()))
            .build();
        return read(text(httpClient.send("AI", request)));
    }

    private ObjectNode body(String evidence) {
        ObjectNode body = mapper.createObjectNode();
        body.putObject("systemInstruction").putArray("parts").addObject()
            .put("text", IncidentAnalysisPrompt.SYSTEM);
        body.putArray("contents").addObject().put("role", "user").putArray("parts").addObject()
            .put("text", evidence);
        body.putObject("generationConfig")
            .put("maxOutputTokens", MAX_TOKENS)
            .put("responseMimeType", "application/json")
            .set("responseJsonSchema", IncidentAnalysisSchema.create());
        return body;
    }

    private String text(String response) {
        JsonNode root;
        try {
            root = mapper.readTree(response);
        } catch (JsonProcessingException exception) {
            throw malformed(exception);
        }
        String blockReason = root.path("promptFeedback").path("blockReason").asText("");
        if (!blockReason.isEmpty()) {
            throw new IncidentTaskException("AI blocked the request: " + blockReason, false);
        }
        JsonNode candidate = root.path("candidates").path(0);
        String finishReason = candidate.path("finishReason").asText("");
        if (!"STOP".equals(finishReason)) {
            throw new IncidentTaskException(
                "AI returned no usable output: " + finishReason, !REFUSALS.contains(finishReason)
            );
        }
        StringBuilder text = new StringBuilder();
        for (JsonNode part : candidate.path("content").path("parts")) {
            if (!part.path("thought").asBoolean()) {
                text.append(part.path("text").asText(""));
            }
        }
        if (text.isEmpty()) {
            throw new IncidentTaskException("AI returned no text", true);
        }
        return text.toString();
    }

    private IncidentAnalysis read(String text) {
        IncidentAnalysis analysis;
        try {
            analysis = mapper.readValue(text, IncidentAnalysis.class);
        } catch (JsonProcessingException exception) {
            throw malformed(exception);
        }
        if (analysis == null) {
            throw malformed(null);
        }
        return analysis;
    }

    private static IncidentTaskException malformed(JsonProcessingException exception) {
        return new IncidentTaskException("AI returned malformed output", true, null, exception);
    }
}
