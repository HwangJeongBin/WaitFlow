package com.waitflow.incident;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.waitflow.incident.analysis.IncidentAnalysis;
import com.waitflow.incident.analysis.IncidentAnalyzer;
import com.waitflow.incident.domain.IncidentTaskType;
import com.waitflow.incident.task.IncidentTaskException;
import com.waitflow.incident.task.IncidentTaskWorker;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
        "waitflow.incident.enabled=true",
        "waitflow.incident.webhook-token=" + IncidentResponseIntegrationTest.TOKEN,
        "waitflow.incident.worker.enabled=false",
        "waitflow.incident.worker.max-attempts=3",
        "waitflow.incident.worker.retry-base-delay=0s",
        "waitflow.incident.github.enabled=true",
        "waitflow.incident.github.repository=owner/repo",
        "waitflow.incident.github.token=test-github-token",
        "waitflow.incident.ai.max-calls-per-day=5"
    }
)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class IncidentResponseIntegrationTest {

    static final String TOKEN = "test-incident-webhook-token";
    private static final OffsetDateTime START = OffsetDateTime.now(ZoneOffset.UTC).minusHours(3);
    private static final ExternalServices EXTERNAL = new ExternalServices();
    private static final FakeAnalyzer ANALYZER = new FakeAnalyzer();

    @Container
    @ServiceConnection
    static final PostgreSQLContainer<?> POSTGRES =
        new PostgreSQLContainer<>("postgres:17-alpine");

    @Autowired
    private TestRestTemplate rest;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private IncidentTaskWorker worker;

    @DynamicPropertySource
    static void externalServices(DynamicPropertyRegistry registry) {
        registry.add("waitflow.incident.notification.webhook-url", () -> EXTERNAL.url() + "/slack");
        registry.add("waitflow.incident.github.api-url", EXTERNAL::url);
    }

    @AfterAll
    static void stopServer() {
        EXTERNAL.server.stop(0);
    }

    @BeforeEach
    void reset() {
        jdbc.execute("TRUNCATE incidents, incident_tasks, incident_ai_calls, incident_analyses");
        EXTERNAL.reset();
        ANALYZER.reset();
    }

    @Test
    void rejectsAlertsWithoutTheSharedToken() {
        assertThat(send("wrong-token", alert("firing", "fp", START, null)))
            .isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(count("incidents")).isZero();
    }

    @Test
    void turnsOneAlertIntoOneNotificationIssueAndAnalysisComment() {
        assertThat(fire("fp", START)).isEqualTo(HttpStatus.ACCEPTED);
        fire("fp", START);

        runAllTasks();

        assertThat(count("incidents")).isEqualTo(1);
        assertThat(EXTERNAL.notifications).singleElement().asString().contains("장애 발생");
        assertThat(EXTERNAL.issues).hasSize(1);
        assertThat(EXTERNAL.comments).singleElement().asString()
            .contains("AI 원인 분석").contains("재시작").contains("권고");
        assertThat(ANALYZER.calls).hasValue(1);
        assertThat(ANALYZER.lastEvidence).doesNotContain(TOKEN, "test-github-token");
        assertThat(taskCount("DONE")).isEqualTo(4);
    }

    @Test
    void concurrentDeliveriesOfTheSameAlertCreateOneIncident() throws Exception {
        try (ExecutorService executor = Executors.newFixedThreadPool(8)) {
            var results = executor.invokeAll(java.util.Collections.nCopies(
                16, () -> fire("fp", START)
            ));
            for (var result : results) {
                assertThat(result.get()).isEqualTo(HttpStatus.ACCEPTED);
            }
        }

        assertThat(count("incidents")).isEqualTo(1);
        assertThat(count("incident_tasks")).isEqualTo(3);
    }

    @Test
    void recordsRecoveryAndReusesTheIssueForAnEarlyRecurrence() {
        fire("fp", START);
        runAllTasks();
        resolve("fp", START, START.plusMinutes(5));
        fire("fp", START); // 복구 뒤 늦게 도착한 같은 발생 건
        assertThat(status()).isEqualTo("RESOLVED");

        fire("fp", START.plusMinutes(10));
        runAllTasks();

        assertThat(status()).isEqualTo("OPEN");
        assertThat(count("incidents")).isEqualTo(1);
        assertThat(EXTERNAL.issues).hasSize(1);
        assertThat(EXTERNAL.notifications).hasSize(3);
        assertThat(ANALYZER.calls).hasValue(1);
    }

    @Test
    void opensANewIncidentWhenTheAlertReturnsAfterTheReopenWindow() {
        fire("fp", START);
        resolve("fp", START, START.plusMinutes(5));
        fire("fp", START.plusMinutes(60));

        assertThat(count("incidents")).isEqualTo(2);
    }

    @Test
    void doesNotDuplicateTheIssueWhenGitHubLosesTheResponse() {
        EXTERNAL.loseNextIssueResponse = true;
        fire("fp", START);

        runAllTasks();

        assertThat(EXTERNAL.issues).hasSize(1);
        assertThat(jdbc.queryForObject("SELECT issue_number FROM incidents", Long.class))
            .isEqualTo(1L);
        assertThat(EXTERNAL.comments).hasSize(1);
    }

    @Test
    void notificationOutageStopsAtTheLimitAndDoesNotBlockTheIssue() {
        EXTERNAL.notificationStatus = 503;
        fire("fp", START);

        runAllTasks();

        assertThat(EXTERNAL.notificationAttempts).hasValue(3);
        assertThat(taskStatus("NOTIFY_OPENED")).isEqualTo("FAILED");
        assertThat(EXTERNAL.issues).hasSize(1);
        assertThat(jdbc.queryForObject(
            "SELECT detail FROM incident_tasks WHERE type = 'NOTIFY_OPENED'", String.class
        )).doesNotContain("http://");
    }

    @Test
    void analysisFailureIsReportedOnTheIssue() {
        ANALYZER.failure = new IncidentTaskException("AI returned HTTP 400", false);
        fire("fp", START);

        runAllTasks();

        assertThat(taskStatus("ANALYZE")).isEqualTo("FAILED");
        assertThat(EXTERNAL.comments).singleElement().asString().contains("완료하지 못했습니다");
    }

    @Test
    void stopsCallingTheAiAtTheDailyLimit() {
        for (int index = 0; index < 7; index++) {
            fire("fp-" + index, START);
        }

        runAllTasks();

        assertThat(ANALYZER.calls).hasValue(5);
        assertThat(jdbc.queryForObject(
            "SELECT count(*) FROM incident_tasks WHERE type = 'ANALYZE' AND status = 'SKIPPED'",
            Integer.class
        )).isEqualTo(2);
        assertThat(EXTERNAL.issues).hasSize(7);
        // 한도를 넘겨 분석하지 못한 장애에도 안내 댓글이 남는다.
        assertThat(EXTERNAL.comments).hasSize(7);
        assertThat(EXTERNAL.comments)
            .filteredOn(comment -> comment.toString().contains("완료하지 못했습니다"))
            .hasSize(2);
    }

    private HttpStatusCode fire(String fingerprint, OffsetDateTime startsAt) {
        return send(TOKEN, alert("firing", fingerprint, startsAt, null));
    }

    private void resolve(String fingerprint, OffsetDateTime startsAt, OffsetDateTime endsAt) {
        assertThat(send(TOKEN, alert("resolved", fingerprint, startsAt, endsAt)))
            .isEqualTo(HttpStatus.ACCEPTED);
    }

    private HttpStatusCode send(String token, Map<String, Object> alert) {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(token);
        headers.setContentType(MediaType.APPLICATION_JSON);
        return rest.postForEntity(
            "/api/v1/internal/incidents/alertmanager",
            new HttpEntity<>(Map.of("version", "4", "alerts", List.of(alert)), headers),
            String.class
        ).getStatusCode();
    }

    private static Map<String, Object> alert(
        String status, String fingerprint, OffsetDateTime startsAt, OffsetDateTime endsAt
    ) {
        return Map.of(
            "status", status,
            "fingerprint", fingerprint,
            "labels", Map.of("alertname", "TestAlert", "severity", "critical", "component", "test"),
            "annotations", Map.of("summary", "summary @someone", "description", "description"),
            "startsAt", startsAt.toString(),
            "endsAt", endsAt == null ? "0001-01-01T00:00:00Z" : endsAt.toString()
        );
    }

    private void runAllTasks() {
        for (int processed = 0; processed < 200; processed++) {
            if (!worker.runOne(EnumSet.allOf(IncidentTaskType.class))) {
                // Issue를 기다리는 댓글의 대기 시간을 건너뛴다.
                int waiting = jdbc.update("""
                    UPDATE incident_tasks SET next_attempt_at = CURRENT_TIMESTAMP
                    WHERE status = 'PENDING'
                    """);
                if (waiting == 0) {
                    return;
                }
            }
        }
        throw new AssertionError("incident tasks did not finish");
    }

    private int count(String table) {
        return jdbc.queryForObject("SELECT count(*) FROM " + table, Integer.class);
    }

    private int taskCount(String status) {
        return jdbc.queryForObject(
            "SELECT count(*) FROM incident_tasks WHERE status = ?", Integer.class, status
        );
    }

    private String taskStatus(String type) {
        return jdbc.queryForObject(
            "SELECT status FROM incident_tasks WHERE type = ?", String.class, type
        );
    }

    private String status() {
        return jdbc.queryForObject("SELECT status FROM incidents", String.class);
    }

    @TestConfiguration
    static class AnalyzerConfiguration {

        @Bean
        IncidentAnalyzer fakeIncidentAnalyzer() {
            return ANALYZER;
        }
    }

    static class FakeAnalyzer implements IncidentAnalyzer {

        private final AtomicInteger calls = new AtomicInteger();
        private volatile String lastEvidence;
        private volatile IncidentTaskException failure;

        void reset() {
            calls.set(0);
            lastEvidence = null;
            failure = null;
        }

        @Override
        public IncidentAnalysis analyze(String evidence) {
            calls.incrementAndGet();
            lastEvidence = evidence;
            if (failure != null) {
                throw failure;
            }
            return new IncidentAnalysis(
                "요약",
                List.of(new IncidentAnalysis.Cause(
                    "원인", IncidentAnalysis.Confidence.LOW, "근거"
                )),
                List.of("추가 정보"),
                List.of(new IncidentAnalysis.Recommendation(
                    IncidentAnalysis.ActionKind.RESTART, "확인 후 재시작", "이유"
                )),
                List.of()
            );
        }
    }

    /** 알림 채널과 GitHub를 대신하는 로컬 서버. 실제 외부 서비스는 호출하지 않는다. */
    static class ExternalServices {

        private final ObjectMapper mapper = new ObjectMapper();
        final List<String> notifications = new CopyOnWriteArrayList<>();
        final List<JsonNode> issues = new CopyOnWriteArrayList<>();
        final List<JsonNode> comments = new CopyOnWriteArrayList<>();
        final AtomicInteger notificationAttempts = new AtomicInteger();
        volatile int notificationStatus = 200;
        private volatile boolean loseNextIssueResponse;
        final HttpServer server;

        ExternalServices() {
            try {
                server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            } catch (IOException exception) {
                throw new UncheckedIOException(exception);
            }
            server.createContext("/slack", this::slack);
            server.createContext("/repos/owner/repo/issues", this::gitHub);
            server.start();
        }

        String url() {
            return "http://127.0.0.1:" + server.getAddress().getPort();
        }

        void reset() {
            notifications.clear();
            issues.clear();
            comments.clear();
            notificationAttempts.set(0);
            notificationStatus = 200;
            loseNextIssueResponse = false;
        }

        private void slack(HttpExchange exchange) throws IOException {
            notificationAttempts.incrementAndGet();
            String text = mapper.readTree(exchange.getRequestBody()).path("text").asText();
            if (notificationStatus == 200) {
                notifications.add(text);
            }
            respond(exchange, notificationStatus, "ok");
        }

        private void gitHub(HttpExchange exchange) throws IOException {
            boolean comment = exchange.getRequestURI().getPath().endsWith("/comments");
            List<JsonNode> store = comment ? comments : issues;
            if ("GET".equals(exchange.getRequestMethod())) {
                ArrayNode found = mapper.createArrayNode().addAll(store);
                respond(exchange, 200, found.toString());
                return;
            }
            var created = mapper.createObjectNode();
            created.put("number", store.size() + 1);
            created.put("html_url", "https://github.test/issues/" + (store.size() + 1));
            created.set("body", mapper.readTree(exchange.getRequestBody()).path("body"));
            store.add(created);
            if (!comment && loseNextIssueResponse) {
                loseNextIssueResponse = false;
                respond(exchange, 502, "{}");
                return;
            }
            respond(exchange, 201, created.toString());
        }

        private static void respond(HttpExchange exchange, int status, String body)
            throws IOException {
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        }
    }
}
