package com.waitflow.incident.external;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.waitflow.incident.config.ConditionalOnIncidentEnabled;
import com.waitflow.incident.config.IncidentProperties;
import com.waitflow.incident.task.IncidentTaskException;
import java.net.URI;
import java.net.http.HttpRequest;
import java.time.Duration;
import org.springframework.stereotype.Component;

/** 설정된 저장소 한 곳만 호출한다. 쓰기와 읽기에 서로 다른 token을 쓰도록 호출자가 token을 고른다. */
@Component
@ConditionalOnIncidentEnabled
public class GitHubApi {

    private static final Duration TIMEOUT = Duration.ofSeconds(10);

    private final IncidentHttpClient httpClient;
    private final ObjectMapper objectMapper;
    private final IncidentProperties.GitHub properties;

    public GitHubApi(
        IncidentHttpClient httpClient,
        ObjectMapper objectMapper,
        IncidentProperties properties
    ) {
        this.httpClient = httpClient;
        this.objectMapper = objectMapper;
        this.properties = properties.github();
    }

    public JsonNode get(String token, String path) {
        return parse(httpClient.send("GitHub", request(token, path).GET().build()));
    }

    public JsonNode post(String token, String path, JsonNode body) {
        return parse(httpClient.send("GitHub", request(token, path)
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(body.toString()))
            .build()));
    }

    private HttpRequest.Builder request(String token, String path) {
        return HttpRequest.newBuilder(URI.create(
                properties.apiUrl() + "/repos/" + properties.repository() + path))
            .timeout(TIMEOUT)
            .header("Accept", "application/vnd.github+json")
            .header("X-GitHub-Api-Version", "2022-11-28")
            .header("User-Agent", "waitflow-incident-response")
            .header("Authorization", "Bearer " + token);
    }

    private JsonNode parse(String body) {
        try {
            return objectMapper.readTree(body);
        } catch (JsonProcessingException exception) {
            throw new IncidentTaskException(
                "GitHub returned an unreadable response", true, null, exception
            );
        }
    }
}
