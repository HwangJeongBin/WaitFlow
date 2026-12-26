package com.waitflow.incident.external;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.waitflow.incident.config.ConditionalOnIncidentEnabled;
import com.waitflow.incident.config.IncidentProperties;
import com.waitflow.incident.task.IncidentTaskException;
import java.net.URI;
import java.net.http.HttpRequest;
import java.time.Duration;
import java.util.Optional;
import org.springframework.stereotype.Component;

/** 본문 끝의 숨은 표식으로, 응답을 잃은 생성 요청이 중복 Issue나 댓글을 만들지 않게 한다. */
@Component
@ConditionalOnIncidentEnabled
public class GitHubIssueClient {

    private static final String LABEL = "waitflow-incident";
    private static final Duration TIMEOUT = Duration.ofSeconds(10);
    private static final int PAGE_SIZE = 100;
    private static final int MAX_COMMENT_PAGES = 10;

    private final IncidentHttpClient httpClient;
    private final ObjectMapper objectMapper;
    private final IncidentProperties.GitHub properties;

    public GitHubIssueClient(
        IncidentHttpClient httpClient,
        ObjectMapper objectMapper,
        IncidentProperties properties
    ) {
        this.httpClient = httpClient;
        this.objectMapper = objectMapper;
        this.properties = properties.github();
    }

    public CreatedIssue createIssue(String title, String body, String marker) {
        ObjectNode request = objectMapper.createObjectNode()
            .put("title", title)
            .put("body", withMarker(body, marker));
        request.putArray("labels").add(LABEL);
        return toIssue(post("/issues", request));
    }

    public Optional<CreatedIssue> findIssue(String marker) {
        JsonNode issues = get(
            "/issues?labels=" + LABEL + "&state=all&sort=created&direction=desc&per_page="
                + PAGE_SIZE
        );
        for (JsonNode issue : issues) {
            if (issue.path("body").asText("").contains(comment(marker))) {
                return Optional.of(toIssue(issue));
            }
        }
        return Optional.empty();
    }

    public void addComment(long issueNumber, String body, String marker) {
        post(
            "/issues/" + issueNumber + "/comments",
            objectMapper.createObjectNode().put("body", withMarker(body, marker))
        );
    }

    public boolean hasComment(long issueNumber, String marker) {
        for (int page = 1; page <= MAX_COMMENT_PAGES; page++) {
            JsonNode comments = get("/issues/" + issueNumber + "/comments?per_page="
                + PAGE_SIZE + "&page=" + page);
            for (JsonNode comment : comments) {
                if (comment.path("body").asText("").contains(comment(marker))) {
                    return true;
                }
            }
            if (comments.size() < PAGE_SIZE) {
                return false;
            }
        }
        return false;
    }

    private JsonNode get(String path) {
        return parse(httpClient.send("GitHub", request(path).GET().build()));
    }

    private JsonNode post(String path, ObjectNode body) {
        return parse(httpClient.send("GitHub", request(path)
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(body.toString()))
            .build()));
    }

    private HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(URI.create(
                properties.apiUrl() + "/repos/" + properties.repository() + path))
            .timeout(TIMEOUT)
            .header("Accept", "application/vnd.github+json")
            .header("X-GitHub-Api-Version", "2022-11-28")
            .header("User-Agent", "waitflow-incident-response")
            .header("Authorization", "Bearer " + properties.token());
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

    private static CreatedIssue toIssue(JsonNode issue) {
        long number = issue.path("number").asLong();
        if (number <= 0) {
            throw new IncidentTaskException("GitHub response has no issue number", true);
        }
        return new CreatedIssue(number, issue.path("html_url").asText());
    }

    private static String withMarker(String body, String marker) {
        return body + "\n\n" + comment(marker);
    }

    private static String comment(String marker) {
        return "<!-- " + marker + " -->";
    }

    public record CreatedIssue(long number, String url) {
    }
}
