package com.waitflow.incident;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.waitflow.common.exception.BusinessException;
import com.waitflow.common.exception.ErrorCode;
import com.waitflow.common.error.ExceptionSignature;
import com.waitflow.common.error.UnhandledException;
import com.waitflow.incident.IncidentResponseIntegrationTest.ExternalServices;
import com.waitflow.incident.analysis.IncidentAnalysis;
import com.waitflow.incident.analysis.IncidentAnalyzer;
import com.waitflow.incident.config.IncidentDatabaseConfiguration;
import com.waitflow.incident.config.IncidentProperties;
import com.waitflow.incident.domain.IncidentSignal;
import com.waitflow.incident.exception.ExceptionIncidentMonitor;
import com.waitflow.incident.ingest.IncidentIngestService;
import com.waitflow.incident.ingest.IncidentIntake;
import com.waitflow.incident.repository.IncidentRepository;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.sql.Connection;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** 실제 처리 Thread까지 켜고 예외 발생부터 알림과 Issue까지 확인한다. */
@Testcontainers
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
        "waitflow.incident.enabled=true",
        "waitflow.incident.webhook-token=test-incident-webhook-token",
        "waitflow.incident.worker.poll-interval=100ms",
        "waitflow.incident.notification.direct-after=1s",
        "waitflow.incident.exceptions.quiet-period=6s",
        "waitflow.incident.github.enabled=true",
        "waitflow.incident.github.repository=owner/repo",
        "waitflow.incident.github.token=test-github-token",
        "waitflow.incident.database.maximum-pool-size=2",
        "waitflow.incident.database.connection-timeout=1s",
        "spring.datasource.hikari.maximum-pool-size=4",
        "spring.datasource.hikari.connection-timeout=1000"
    }
)
@Import(ExceptionIncidentIntegrationTest.FailingController.class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class ExceptionIncidentIntegrationTest {

    private static final ExternalServices EXTERNAL = new ExternalServices();
    private static final Duration LIMIT = Duration.ofSeconds(20);

    @Container
    @ServiceConnection
    static final PostgreSQLContainer<?> POSTGRES =
        new PostgreSQLContainer<>("postgres:17-alpine");

    @Autowired
    private TestRestTemplate rest;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private DataSource dataSource;
    @Autowired
    @Qualifier(IncidentDatabaseConfiguration.DATA_SOURCE)
    private DataSource incidentDataSource;
    @Autowired
    private IncidentIntake intake;
    @Autowired
    private IncidentIngestService ingestService;
    @Autowired
    private IncidentRepository incidentRepository;
    @Autowired
    private IncidentProperties properties;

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
        // 앞 테스트의 예외 장애가 조용한 기간을 지나 복구된 뒤 시작한다.
        await().atMost(LIMIT).until(() -> count("incidents WHERE status = 'OPEN'") == 0
            && count("incident_tasks WHERE finished_at IS NULL") == 0);
        jdbc.execute("TRUNCATE incidents, incident_tasks, incident_ai_calls, incident_analyses");
        EXTERNAL.reset();
    }

    @Test
    void floodOfOneExceptionOpensOneIncidentAndRecoversWhenQuiet() throws Exception {
        try (ExecutorService executor = Executors.newFixedThreadPool(10)) {
            for (var result : executor.invokeAll(Collections.nCopies(
                100, () -> rest.getForEntity("/test/failure/7", String.class).getStatusCode()
            ))) {
                assertThat(result.get()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
            }
        }

        await().atMost(LIMIT).until(() -> EXTERNAL.issues.size() == 1 && opened() == 1);
        String description = jdbc.queryForObject(
            "SELECT description FROM incidents", String.class
        );
        assertThat(description)
            .contains("java.lang.IllegalStateException", "GET /test/failure/{id}")
            .doesNotContain("private value");

        await().atMost(LIMIT).until(() -> EXTERNAL.notifications.size() == 2);
        assertThat(EXTERNAL.notifications.getLast()).contains("복구");
        assertThat(count("incidents")).isEqualTo(1);
        assertThat(EXTERNAL.issues).hasSize(1);
    }

    @Test
    void businessAndClientErrorsAreNotIncidents() throws Exception {
        assertThat(rest.getForEntity("/test/business", String.class).getStatusCode())
            .isEqualTo(HttpStatus.CONFLICT);
        assertThat(rest.getForEntity("/test/failure/not-a-number", String.class).getStatusCode())
            .isEqualTo(HttpStatus.BAD_REQUEST);

        Thread.sleep(1_500);
        assertThat(count("incidents")).isZero();
    }

    @Test
    void notifiesOnceWhileTheConnectionPoolIsExhausted() throws Exception {
        List<Connection> held = holdEveryConnection();
        try {
            for (int index = 0; index < 3; index++) {
                assertThat(rest.getForEntity("/test/database", String.class).getStatusCode())
                    .isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
            }
            await().atMost(LIMIT).until(() -> opened() == 1);
            assertThat(EXTERNAL.notifications.getFirst())
                .contains("데이터베이스 연결", "먼저 알립니다");
            assertThat(EXTERNAL.issues).isEmpty();
        } finally {
            for (Connection connection : held) {
                connection.close();
            }
        }

        await().atMost(LIMIT).until(() -> EXTERNAL.issues.size() == 1);
        assertThat(jdbc.queryForObject(
            "SELECT detail FROM incident_tasks WHERE type = 'NOTIFY_OPENED'", String.class
        )).isEqualTo("sent before registration");
        // 복구 알림까지 끝난 뒤에도 최초 알림은 한 번이어야 한다.
        await().atMost(LIMIT).until(() -> EXTERNAL.notifications.size() == 2);
        assertThat(opened()).isEqualTo(1);
        assertThat(count("incidents")).isEqualTo(1);
        assertThat(EXTERNAL.issues).hasSize(1);
    }

    @Test
    void recordsAndOpensTheIssueWhileOnlyTheApplicationPoolIsExhausted() throws Exception {
        List<Connection> held = hold(dataSource, 4);
        try {
            assertThat(rest.getForEntity("/test/database", String.class).getStatusCode())
                .isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);

            // 기본 Pool을 돌려주기 전에 기록과 Issue가 끝나야 한다.
            await().atMost(LIMIT).until(() -> EXTERNAL.issues.size() == 1 && opened() == 1);
            JdbcTemplate incidentJdbc = new JdbcTemplate(incidentDataSource);
            await().atMost(LIMIT).until(() -> incidentJdbc.queryForObject("""
                SELECT count(*) FROM incident_tasks
                WHERE type = 'CREATE_ISSUE' AND status = 'DONE'
                """, Integer.class) == 1);
        } finally {
            for (Connection connection : held) {
                connection.close();
            }
        }

        await().atMost(LIMIT).until(() -> EXTERNAL.notifications.size() == 2);
        assertThat(opened()).isEqualTo(1);
        assertThat(count("incidents")).isEqualTo(1);
        assertThat(EXTERNAL.issues).hasSize(1);
    }

    @Test
    void directNotificationFailureLeavesTheNoticeToTheTask() throws Exception {
        EXTERNAL.notificationStatus = 503;
        List<Connection> held = holdEveryConnection();
        try {
            rest.getForEntity("/test/database", String.class);
            await().atMost(LIMIT).until(() -> EXTERNAL.notificationAttempts.get() >= 1);
        } finally {
            EXTERNAL.notificationStatus = 200;
            for (Connection connection : held) {
                connection.close();
            }
        }

        await().atMost(LIMIT).until(() -> EXTERNAL.notifications.size() == 2);
        assertThat(opened()).isEqualTo(1);
        assertThat(count("incidents")).isEqualTo(1);
    }

    @Test
    void incidentThatEndsBeforeItIsRecordedStillReportsRecovery() {
        OffsetDateTime startedAt = OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.MILLIS);
        intake.expect(signal(true, startedAt));

        intake.register(signal(false, startedAt));

        await().atMost(LIMIT).until(() -> EXTERNAL.notifications.size() == 2);
        assertThat(opened()).isEqualTo(1);
        assertThat(EXTERNAL.notifications.getLast()).contains("복구");
        assertThat(count("incidents WHERE status = 'RESOLVED'")).isEqualTo(1);
    }

    @Test
    void staysOpenWhileAnotherServerStillSeesTheException() throws Exception {
        rest.getForEntity("/test/failure/7", String.class);
        await().atMost(LIMIT).until(() -> opened() == 1);
        ExceptionIncidentMonitor other = otherServer();
        UnhandledException exception = sameExceptionAsRequest();
        try {
            // 이 서버는 조용한 기간(6초)보다 오래 조용하지만 다른 서버에서는 계속 난다.
            for (int index = 0; index < 20; index++) {
                other.onUnhandledException(at(exception, Instant.now()));
                Thread.sleep(500);
                assertThat(count("incidents WHERE status = 'OPEN'")).isEqualTo(1);
            }
            await().atMost(LIMIT).until(() -> EXTERNAL.notifications.size() == 2);
        } finally {
            other.stop();
        }
        Thread.sleep(1_000);

        assertThat(opened()).isEqualTo(1);
        assertThat(EXTERNAL.notifications).hasSize(2);
        assertThat(count("incidents")).isEqualTo(1);
    }

    @Test
    void recoversIncidentOfAServerThatStopped() {
        ExceptionIncidentMonitor other = otherServer();
        other.onUnhandledException(at(sameExceptionAsRequest(), Instant.now()));
        await().atMost(LIMIT).until(() -> opened() == 1);

        other.stop();

        await().atMost(LIMIT).until(() -> EXTERNAL.notifications.size() == 2);
        assertThat(EXTERNAL.notifications.getLast()).contains("복구");
    }

    /** 같은 Database를 쓰는 다른 서버의 점검 Thread */
    private ExceptionIncidentMonitor otherServer() {
        ExceptionIncidentMonitor other = new ExceptionIncidentMonitor(
            intake, ingestService, incidentRepository, properties, new SimpleMeterRegistry()
        );
        other.start();
        return other;
    }

    /** 이 테스트의 요청이 만드는 것과 지문이 같은 예외 */
    private UnhandledException sameExceptionAsRequest() {
        try {
            new FailingController(jdbc).fail(1);
            throw new AssertionError("unreachable");
        } catch (IllegalStateException exception) {
            return new UnhandledException(
                exception, ExceptionSignature.of(exception), "GET /test/failure/{id}", "test",
                Instant.now()
            );
        }
    }

    private static UnhandledException at(UnhandledException source, Instant occurredAt) {
        return new UnhandledException(
            source.throwable(), source.signature(), source.operation(), source.requestId(), occurredAt
        );
    }

    private static IncidentSignal signal(boolean firing, OffsetDateTime startedAt) {
        return new IncidentSignal(
            firing, "short-incident", "ShortIncident", "critical", "application", "짧은 장애", "설명",
            startedAt, firing ? null : startedAt.plusSeconds(1)
        );
    }

    /** 기본 Pool과 장애 처리 Pool을 모두 점유해 Database에 기록할 수 없는 상황을 만든다. */
    private List<Connection> holdEveryConnection() throws Exception {
        List<Connection> held = hold(dataSource, 4);
        held.addAll(hold(incidentDataSource, 2));
        return held;
    }

    private static List<Connection> hold(DataSource pool, int size) throws Exception {
        List<Connection> held = new ArrayList<>();
        while (held.size() < size) {
            try {
                held.add(pool.getConnection());
            } catch (java.sql.SQLTransientConnectionException exception) {
                // 다른 Thread가 잠깐 쓰고 있으면 돌려받을 때까지 다시 시도한다.
            }
        }
        return held;
    }

    private static long opened() {
        return EXTERNAL.notifications.stream().filter(text -> text.contains("장애 발생")).count();
    }

    private int count(String source) {
        return jdbc.queryForObject("SELECT count(*) FROM " + source, Integer.class);
    }

    @TestConfiguration
    static class AnalyzerConfiguration {

        @Bean
        IncidentAnalyzer fakeIncidentAnalyzer() {
            return evidence -> new IncidentAnalysis(
                "요약", List.of(), List.of(), List.of(), List.of()
            );
        }
    }

    @RestController
    static class FailingController {

        private final JdbcTemplate jdbc;

        FailingController(JdbcTemplate jdbc) {
            this.jdbc = jdbc;
        }

        @GetMapping("/test/failure/{id}")
        String fail(@PathVariable long id) {
            throw new IllegalStateException("private value " + System.nanoTime() + id);
        }

        @GetMapping("/test/business")
        String business() {
            throw new BusinessException(ErrorCode.LOGIN_ID_UNAVAILABLE);
        }

        @GetMapping("/test/database")
        Integer database() {
            return jdbc.queryForObject("SELECT 1", Integer.class);
        }
    }
}
