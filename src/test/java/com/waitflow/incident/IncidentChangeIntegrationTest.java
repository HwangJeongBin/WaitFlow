package com.waitflow.incident;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.waitflow.common.build.BuildVersion;
import com.waitflow.incident.IncidentResponseIntegrationTest.ExternalServices;
import com.waitflow.incident.analysis.IncidentAnalysis;
import com.waitflow.incident.analysis.IncidentAnalysis.ChangeLocation;
import com.waitflow.incident.analysis.IncidentAnalysis.Confidence;
import com.waitflow.incident.analysis.IncidentAnalysis.SuspectedChange;
import com.waitflow.incident.analysis.IncidentAnalyzer;
import com.waitflow.incident.change.DeploymentRecorder;
import com.waitflow.incident.change.DeploymentRepository;
import com.waitflow.incident.domain.IncidentTaskType;
import com.waitflow.incident.task.IncidentTaskWorker;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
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
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
    "waitflow.build.git-sha=" + IncidentChangeIntegrationTest.HEAD,
    "waitflow.incident.enabled=true",
    "waitflow.incident.webhook-token=" + IncidentResponseIntegrationTest.TOKEN,
    "waitflow.incident.worker.enabled=false",
    "waitflow.incident.worker.max-attempts=3",
    "waitflow.incident.worker.retry-base-delay=0s",
    "waitflow.incident.github.enabled=true",
    "waitflow.incident.github.repository=owner/repo",
    "waitflow.incident.github.token=test-github-token",
    "waitflow.incident.github.read-token=test-read-token",
    "waitflow.incident.ai.max-calls-per-day=5"
})
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class IncidentChangeIntegrationTest {

    static final String HEAD = "cccccccccccccccccccccccccccccccccccccccc";
    private static final String BASE = "a".repeat(40);
    private static final String MIDDLE = "b".repeat(40);
    private static final String PATH = "src/main/java/com/waitflow/Slow.java";
    private static final String SECRET = "ghp_" + "s".repeat(36);

    private static final ExternalServices EXTERNAL = new ExternalServices();
    private static final GitHubHistory HISTORY = new GitHubHistory(EXTERNAL);
    private static final RecordingAnalyzer ANALYZER = new RecordingAnalyzer();

    @Container
    @ServiceConnection
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine");

    @Autowired
    private TestRestTemplate rest;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private IncidentTaskWorker worker;
    @Autowired
    private DeploymentRepository deployments;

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
        jdbc.execute("""
            TRUNCATE incidents, incident_tasks, incident_ai_calls, incident_analyses, app_deployments
            """);
        EXTERNAL.reset();
        HISTORY.reset();
        ANALYZER.evidence = null;
        ANALYZER.suspected = List.of();
    }

    @Test
    void findsMergedPullRequestsBetweenDeploymentsAndChecksTheAnswer() {
        deployed(BASE, 60);
        deployed(HEAD, 30);
        HISTORY.compare(BASE, HEAD, "ahead", "merge1", "squash2", "rebase3", "direct4");
        // 9번은 다른 브랜치에 병합됐고 10번은 병합되지 않았다.
        HISTORY.pulls("merge1", pull(1, "merge1"), pull(9, "elsewhere"), pull(10, null));
        HISTORY.pulls("squash2", pull(2, "squash2"));
        HISTORY.pulls("rebase3", pull(3, "rebase3"));
        HISTORY.files(1, file(PATH, "@@ -1 +1,2 @@\n-old\n+slowCall();\n+more"));
        HISTORY.files(2, file("src/main/java/Token.java", "@@ -1 +1 @@\n+" + SECRET));
        HISTORY.files(3, file("README.md", "@@ -1 +1 @@\n+text"));
        ANALYZER.suspected = List.of(
            suspect(1, PATH, 1), suspect(9, PATH, 1), suspect(2, "src/main/java/None.java", 1)
        );

        fire("changes", OffsetDateTime.now());
        runAllTasks();

        assertThat(ANALYZER.evidence)
            .contains("변경 1", "변경 2", "변경 3", "+1: slowCall();")
            .doesNotContain("변경 9", "변경 10", SECRET);
        String comment = analysisComment();
        assertThat(comment)
            .contains("**가능성 높음** [PR 1](https://github.test/pull/1)", "`" + PATH + ":1`")
            .contains("후보 PR 3개", "PR 없이 들어간 변경 1건", "AI에 보내지 않은 파일")
            .doesNotContain("PR 9", SECRET);
        assertThat(jdbc.queryForObject(
            "SELECT discarded_changes FROM incident_analyses", Integer.class)).isEqualTo(3);
        assertThat(storedText()).contains(PATH).doesNotContain("slowCall", SECRET);
        assertThat(HISTORY.tokens).containsExactly("Bearer test-read-token");
    }

    @Test
    void reportsPullRequestsRemovedByARollback() {
        deployed(BASE, 60);
        deployed(HEAD, 30);
        HISTORY.compare(BASE, HEAD, "behind");
        HISTORY.compare(HEAD, BASE, "ahead", "merge6");
        HISTORY.pulls("merge6", pull(6, "merge6"));

        fire("rollback", OffsetDateTime.now());
        runAllTasks();

        assertThat(analysisComment())
            .contains("이전 버전으로 되돌린 배포", "원인 불명", "6번 변경 6");
        assertThat(changes("status")).isEqualTo("ROLLED_BACK");
    }

    @Test
    void looksAtBothSidesWhenTheHistoryDiverged() {
        deployed(BASE, 60);
        deployed(HEAD, 30);
        HISTORY.compare(BASE, HEAD, "diverged", "merge1");
        HISTORY.compare(HEAD, BASE, "diverged", "merge6");
        HISTORY.pulls("merge1", pull(1, "merge1"));
        HISTORY.pulls("merge6", pull(6, "merge6"));
        HISTORY.files(1, file(PATH, "@@ -1 +1 @@\n+new"));

        fire("diverged", OffsetDateTime.now());
        runAllTasks();

        assertThat(analysisComment()).contains("후보 PR 1개", "6번 변경 6");
    }

    @Test
    void lowersConfidenceWhenADeploymentHappenedAfterTheIncidentStarted() {
        deployed(BASE, 60);
        deployed(MIDDLE, 30);
        deployed(HEAD, 1);
        HISTORY.compare(BASE, HEAD, "ahead", "merge1");
        HISTORY.pulls("merge1", pull(1, "merge1"));
        HISTORY.files(1, file(PATH, "@@ -1 +1 @@\n+new"));
        ANALYZER.suspected = List.of(suspect(1, PATH, 1));

        fire("boundary", OffsetDateTime.now().minusMinutes(10));
        runAllTasks();

        assertThat(analysisComment()).contains("**가능성 중간** [PR 1]", "배포 경계");
    }

    @Test
    void saysWhenThereIsNothingToCompare() {
        deployed(HEAD, 30);
        fire("first", OffsetDateTime.now());
        runAllTasks();

        assertThat(changes("status")).isEqualTo("FIRST_DEPLOYMENT");
        assertThat(analysisComment()).contains("비교할 이전 배포 기록이 없습니다.");
        assertThat(HISTORY.tokens).isEmpty();
    }

    @Test
    void analyzesWithoutCandidatesWhenTheVersionIsUnknown() {
        deployed(BASE, 60);
        deployed(null, 30);
        fire("unknown", OffsetDateTime.now());
        jdbc.update("UPDATE incidents SET git_sha = NULL");
        runAllTasks();

        assertThat(changes("status")).isEqualTo("VERSION_UNKNOWN");
        assertThat(EXTERNAL.comments).hasSize(1);
        assertThat(HISTORY.tokens).isEmpty();
    }

    @Test
    void keepsTheNotificationIssueAndAnalysisWhenGitHubLookupFails() {
        deployed(BASE, 60);
        deployed(HEAD, 30);
        HISTORY.failing = true;

        fire("github-down", OffsetDateTime.now());
        runAllTasks();

        assertThat(EXTERNAL.notifications).hasSize(1);
        assertThat(EXTERNAL.issues).hasSize(1);
        assertThat(analysisComment()).contains("요약", "원인 불명");
        assertThat(jdbc.queryForObject(
            "SELECT status FROM incident_tasks WHERE type = 'COLLECT_CHANGES'", String.class
        )).isEqualTo("FAILED");
        assertThat(ANALYZER.evidence).isNotNull();
    }

    @Test
    void recordsOneDeploymentWhenServersBecomeReadyTogether() throws Exception {
        try (ExecutorService executor = Executors.newFixedThreadPool(8)) {
            for (int round = 0; round < 20; round++) {
                String sha = "%040d".formatted(round);
                for (Future<Object> ready : executor.invokeAll(
                    Collections.nCopies(8, Executors.callable(() -> deployments.record(
                        sha, OffsetDateTime.now()
                    )))
                )) {
                    ready.get();
                }
            }
        }

        assertThat(jdbc.queryForObject("SELECT count(*) FROM app_deployments", Integer.class))
            .isEqualTo(20);
    }

    @Test
    void recordsARollbackAsADeploymentButNotARestart() {
        ready(BASE);
        ready(BASE);
        ready(HEAD);
        ready(BASE);

        assertThat(jdbc.queryForList(
            "SELECT git_sha FROM app_deployments ORDER BY id", String.class
        )).containsExactly(BASE, HEAD, BASE);
    }

    @Test
    void mentionsADifferentVersionWhenTheIncidentComesBack() {
        deployed(HEAD, 60);
        OffsetDateTime first = OffsetDateTime.now().minusMinutes(20);
        fire("again", first);
        send("resolved", "again", first, first.plusMinutes(5));
        runAllTasks();
        jdbc.update("UPDATE incidents SET git_sha = ?, last_git_sha = ?", BASE, BASE);

        fire("again", first.plusMinutes(10));
        runAllTasks();

        assertThat(EXTERNAL.comments).anySatisfy(comment -> assertThat(comment.path("body").asText())
            .contains("처음 발생했을 때와 실행 버전이 다릅니다."));
        assertThat(jdbc.queryForObject("SELECT git_sha FROM incidents", String.class)).isEqualTo(BASE);
        assertThat(jdbc.queryForObject("SELECT last_git_sha FROM incidents", String.class))
            .isEqualTo(HEAD);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM incident_ai_calls", Integer.class))
            .isEqualTo(1);
    }

    private void ready(String sha) {
        new DeploymentRecorder(deployments, new BuildVersion(sha)).onReady();
    }

    private void deployed(String sha, int minutesAgo) {
        jdbc.update("INSERT INTO app_deployments (git_sha, started_at) VALUES (?, ?)",
            sha, OffsetDateTime.now().minusMinutes(minutesAgo));
    }

    private void fire(String fingerprint, OffsetDateTime startsAt) {
        send("firing", fingerprint, startsAt, null);
    }

    private void send(
        String status, String fingerprint, OffsetDateTime startsAt, OffsetDateTime endsAt
    ) {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(IncidentResponseIntegrationTest.TOKEN);
        headers.setContentType(MediaType.APPLICATION_JSON);
        Map<String, Object> alert = Map.of(
            "status", status,
            "fingerprint", fingerprint,
            "labels", Map.of("alertname", "TestAlert", "severity", "critical", "component", "test"),
            "annotations", Map.of("summary", "summary", "description", "description"),
            "startsAt", startsAt.toString(),
            "endsAt", endsAt == null ? "0001-01-01T00:00:00Z" : endsAt.toString()
        );
        assertThat(rest.postForEntity(
            "/api/v1/internal/incidents/alertmanager",
            new HttpEntity<>(Map.of("version", "4", "alerts", List.of(alert)), headers),
            String.class
        ).getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
    }

    private void runAllTasks() {
        for (int processed = 0; processed < 200; processed++) {
            if (!worker.runOne(EnumSet.allOf(IncidentTaskType.class))) {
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

    private String analysisComment() {
        assertThat(EXTERNAL.comments).hasSize(1);
        return EXTERNAL.comments.getFirst().path("body").asText();
    }

    private String changes(String field) {
        return jdbc.queryForObject(
            "SELECT changes::jsonb ->> ? FROM incidents", String.class, field
        );
    }

    /** 장애와 분석 표에 저장된 모든 값. */
    private String storedText() {
        return jdbc.queryForObject("SELECT string_agg(i::text, ' ') FROM incidents i", String.class)
            + jdbc.queryForObject(
                "SELECT string_agg(a::text, ' ') FROM incident_analyses a", String.class);
    }

    private static SuspectedChange suspect(int number, String path, int line) {
        return new SuspectedChange(number, Confidence.HIGH, "이유",
            List.of(new ChangeLocation(path, line, "근거")), "확인", "권고");
    }

    private static Map<String, Object> pull(int number, String mergeCommit) {
        Map<String, Object> pull = new HashMap<>(Map.of(
            "number", number,
            "title", "변경 " + number,
            "html_url", "https://github.test/pull/" + number
        ));
        pull.put("merged_at", mergeCommit == null ? null : "2026-12-01T00:00:00Z");
        pull.put("merge_commit_sha", mergeCommit);
        return pull;
    }

    private static Map<String, Object> file(String path, String patch) {
        return Map.of("filename", path, "status", "modified",
            "additions", 1, "deletions", 1, "patch", patch);
    }

    @TestConfiguration
    static class AnalyzerConfiguration {

        @Bean
        IncidentAnalyzer recordingIncidentAnalyzer() {
            return ANALYZER;
        }
    }

    static class RecordingAnalyzer implements IncidentAnalyzer {

        private volatile String evidence;
        private volatile List<SuspectedChange> suspected = List.of();

        @Override
        public IncidentAnalysis analyze(String evidence) {
            this.evidence = evidence;
            return new IncidentAnalysis("요약", List.of(), List.of(), List.of(), suspected);
        }
    }

    /** GitHub의 변경 조회 API를 대신한다. 등록하지 않은 경로는 404로 답한다. */
    private static class GitHubHistory {

        private static final String ROOT = "/repos/owner/repo";

        private final ObjectMapper mapper = new ObjectMapper();
        private final Map<String, Object> responses = new ConcurrentHashMap<>();
        private final Set<String> tokens = ConcurrentHashMap.newKeySet();
        private volatile boolean failing;

        GitHubHistory(ExternalServices external) {
            external.server.createContext(ROOT + "/compare/", this::handle);
            external.server.createContext(ROOT + "/commits/", this::handle);
            external.server.createContext(ROOT + "/pulls/", this::handle);
        }

        void reset() {
            responses.clear();
            tokens.clear();
            failing = false;
        }

        void compare(String base, String head, String status, String... commits) {
            responses.put(ROOT + "/compare/" + base + "..." + head, Map.of(
                "status", status,
                "total_commits", commits.length,
                "commits", Arrays.stream(commits)
                    .map(sha -> Map.of("sha", sha, "commit", Map.of("message", "commit " + sha)))
                    .toList()
            ));
            for (String commit : commits) {
                responses.putIfAbsent(ROOT + "/commits/" + commit + "/pulls", List.of());
            }
        }

        @SafeVarargs
        final void pulls(String commit, Map<String, Object>... pulls) {
            responses.put(ROOT + "/commits/" + commit + "/pulls", List.of(pulls));
        }

        @SafeVarargs
        final void files(int number, Map<String, Object>... files) {
            responses.put(ROOT + "/pulls/" + number + "/files", List.of(files));
        }

        private void handle(HttpExchange exchange) throws IOException {
            tokens.add(exchange.getRequestHeaders().getFirst("Authorization"));
            Object body = responses.get(exchange.getRequestURI().getPath());
            int status = failing ? 500 : body == null ? 404 : 200;
            byte[] bytes = (status == 200 ? mapper.writeValueAsString(body) : "{}")
                .getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        }
    }
}
