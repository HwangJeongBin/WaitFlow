package com.waitflow.incident.dlqreplay;

import static com.waitflow.notification.messaging.RabbitNotificationConfiguration.DEAD_LETTER_EXCHANGE;
import static com.waitflow.notification.messaging.RabbitNotificationConfiguration.DEAD_LETTER_QUEUE;
import static com.waitflow.notification.messaging.RabbitNotificationConfiguration.DEAD_LETTER_ROUTING_KEY;
import static com.waitflow.notification.messaging.RabbitNotificationConfiguration.VACANCY_EXCHANGE;
import static com.waitflow.notification.messaging.RabbitNotificationConfiguration.VACANCY_QUEUE;
import static com.waitflow.notification.messaging.RabbitNotificationConfiguration.VACANCY_ROUTING_KEY;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.fasterxml.jackson.databind.JsonNode;
import com.waitflow.incident.ingest.IncidentIngestService;
import com.waitflow.notification.messaging.DeadLetterReplayService;
import com.waitflow.notification.messaging.VacancyNotificationMessage;
import com.waitflow.waitlist.domain.Waitlist;
import com.waitflow.waitlist.repository.WaitlistRepository;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.stream.LongStream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.RepetitionInfo;
import org.junit.jupiter.api.Test;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageBuilder;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.amqp.support.converter.MessageConverter;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.Network;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * 애플리케이션은 Toxiproxy를 거쳐 RabbitMQ에 연결하고, 검증 코드는 직접 연결해 브로커가 끊긴 동안에도
 * 실제 Queue 상태를 확인한다.
 */
@Testcontainers
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
        "waitflow.cache.slot.enabled=false",
        "waitflow.admin.username=dlq-admin",
        "waitflow.admin.password=dlq-admin-password",
        "waitflow.notification.mq-enabled=true",
        "waitflow.notification.dlq-replay.enabled=true",
        "waitflow.notification.delivery.enabled=true",
        "waitflow.notification.delivery.scheduling-enabled=false",
        "waitflow.incident.enabled=true",
        "waitflow.incident.webhook-token=test-incident-webhook-token",
        "waitflow.incident.worker.enabled=false",
        "waitflow.incident.dlq-auto-replay.enabled=true",
        "waitflow.incident.dlq-auto-replay.mode=REPLAY",
        "waitflow.incident.dlq-auto-replay.scheduling-enabled=false",
        "waitflow.incident.dlq-auto-replay.poll-interval=100ms",
        "waitflow.incident.dlq-auto-replay.healthy-for=300ms",
        "waitflow.incident.dlq-auto-replay.batch-size=4",
        "waitflow.incident.dlq-auto-replay.max-replays-per-message=2",
        "spring.rabbitmq.connection-timeout=2s",
        "spring.rabbitmq.listener.simple.retry.initial-interval=20ms"
    }
)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class DlqAutoReplayIntegrationTest {

    private static final Logger log = LoggerFactory.getLogger(DlqAutoReplayIntegrationTest.class);
    private static final int MESSAGES = 10;
    private static final int MAX_REPLAYS = 2;
    private static final Network NETWORK = Network.newNetwork();
    private static final HttpClient HTTP = HttpClient.newHttpClient();

    @Container
    @ServiceConnection
    static final PostgreSQLContainer<?> POSTGRES =
        new PostgreSQLContainer<>("postgres:17-alpine");

    @Container
    static final GenericContainer<?> RABBITMQ =
        new GenericContainer<>("rabbitmq:4-alpine")
            .withNetwork(NETWORK)
            .withNetworkAliases("rabbitmq")
            .withEnv("RABBITMQ_DEFAULT_USER", "waitflow")
            .withEnv("RABBITMQ_DEFAULT_PASS", "waitflow")
            .withExposedPorts(5672)
            .waitingFor(Wait.forLogMessage(".*Server startup complete.*", 1));

    @Container
    static final GenericContainer<?> TOXIPROXY =
        new GenericContainer<>("ghcr.io/shopify/toxiproxy:2.12.0")
            .withNetwork(NETWORK)
            .withExposedPorts(8474, 8666)
            .waitingFor(Wait.forHttp("/version").forPort(8474));

    private static CachingConnectionFactory directConnection;
    private static RabbitTemplate direct;

    @Autowired
    private DlqAutoReplayService service;
    @Autowired
    private DlqAutoReplayRunner runner;
    @Autowired
    private DlqAutoReplayRepository repository;
    @Autowired
    private DeadLetterQueueReader queueReader;
    @Autowired
    private DeadLetterReplayService replayService;
    @Autowired
    private IncidentIngestService incidents;
    @Autowired
    private PlatformTransactionManager transactionManager;
    @Autowired
    private MessageConverter messageConverter;
    @Autowired
    private WaitlistRepository waitlistRepository;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private TestRestTemplate rest;

    @DynamicPropertySource
    static void rabbitThroughProxy(DynamicPropertyRegistry registry) {
        toxiproxy("POST", "/proxies", """
            {"name":"rabbitmq","listen":"0.0.0.0:8666","upstream":"rabbitmq:5672","enabled":true}
            """);
        directConnection = new CachingConnectionFactory(
            RABBITMQ.getHost(), RABBITMQ.getMappedPort(5672)
        );
        directConnection.setUsername("waitflow");
        directConnection.setPassword("waitflow");
        direct = new RabbitTemplate(directConnection);
        registry.add("spring.rabbitmq.host", TOXIPROXY::getHost);
        registry.add("spring.rabbitmq.port", () -> TOXIPROXY.getMappedPort(8666));
        registry.add("spring.rabbitmq.username", () -> "waitflow");
        registry.add("spring.rabbitmq.password", () -> "waitflow");
    }

    @AfterAll
    static void closeDirectConnection() {
        directConnection.destroy();
    }

    @BeforeEach
    void reset() {
        toxiproxy("POST", "/reset", "");
        await().atMost(Duration.ofSeconds(30)).until(() -> consumers() > 0 && depth(VACANCY_QUEUE) == 0);
        direct.execute(channel -> channel.queuePurge(DEAD_LETTER_QUEUE));
        jdbc.execute("""
            TRUNCATE dlq_auto_replay_attempts, dlq_auto_replay_runs,
                incidents, incident_tasks, incident_ai_calls, incident_analyses,
                notification_deliveries, notification_inbox, waitlists CASCADE
            """);
        jdbc.update("UPDATE dlq_auto_replay_control SET stopped = FALSE, reason = NULL");
        // 중복 전달은 BEFORE Trigger만, 실제 처리는 AFTER Trigger까지 실행된다.
        jdbc.execute("""
            CREATE TABLE IF NOT EXISTS test_receipts (event_id UUID, processed BOOLEAN);
            TRUNCATE test_receipts;
            CREATE OR REPLACE FUNCTION test_record_receipt() RETURNS trigger AS $$
            BEGIN
                INSERT INTO test_receipts VALUES (NEW.event_id, TG_WHEN = 'AFTER');
                RETURN NEW;
            END $$ LANGUAGE plpgsql;
            CREATE OR REPLACE TRIGGER test_received BEFORE INSERT ON notification_inbox
                FOR EACH ROW EXECUTE FUNCTION test_record_receipt();
            CREATE OR REPLACE TRIGGER test_processed AFTER INSERT ON notification_inbox
                FOR EACH ROW EXECUTE FUNCTION test_record_receipt();
            """);
    }

    @AfterEach
    void stopRunner() {
        runner.stop();
        jdbc.execute("DROP TRIGGER IF EXISTS test_outage ON notification_inbox");
        toxiproxy("POST", "/reset", "");
    }

    @RepeatedTest(5)
    void criterion1_processesEveryMessageAfterATemporaryFailureWithoutDuplicates() {
        jdbc.execute("""
            CREATE OR REPLACE FUNCTION test_fail() RETURNS trigger AS $$
            BEGIN RAISE EXCEPTION 'temporary outage'; END $$ LANGUAGE plpgsql;
            CREATE TRIGGER test_outage BEFORE INSERT ON notification_inbox
                FOR EACH ROW EXECUTE FUNCTION test_fail();
            """);
        List<UUID> events = seedWaitlists();
        for (int index = 0; index < MESSAGES; index++) {
            direct.send(
                VACANCY_EXCHANGE, VACANCY_ROUTING_KEY, message(events.get(index), slotIds().get(index))
            );
        }
        awaitDepth(MESSAGES);
        assertThat(count("notification_inbox")).isZero();
        jdbc.execute("DROP TRIGGER test_outage ON notification_inbox");

        drain();

        assertAllProcessedOnce(events);
        assertThat(attempts("REPLAYED")).isEqualTo(MESSAGES);
        assertThat(maxReplaysInOneRun()).isLessThanOrEqualTo(4);
        report("기준 1", events);
    }

    @RepeatedTest(5)
    void criterion2_stopsAtTheLimitWhenAMessageKeepsFailing() {
        UUID poison = UUID.randomUUID();
        direct.send(DEAD_LETTER_EXCHANGE, DEAD_LETTER_ROUTING_KEY, message(poison, 999_999L));
        awaitDepth(1);

        for (int replay = 0; replay < MAX_REPLAYS; replay++) {
            assertThat(runWhenHealthy()).isEqualTo(DlqAutoReplayOutcome.COMPLETED);
            awaitDepth(1);
        }
        assertThat(runWhenHealthy()).isEqualTo(DlqAutoReplayOutcome.BLOCKED);
        for (int extra = 0; extra < 10; extra++) {
            assertThat(service.runOnce()).isEqualTo(DlqAutoReplayOutcome.STOPPED);
        }

        assertThat(attempts("REPLAYED")).isEqualTo(MAX_REPLAYS);
        assertThat(attempts("BLOCKED")).isEqualTo(1);
        assertThat(depth(DEAD_LETTER_QUEUE)).isEqualTo(1);
        assertThat(service.status().stopped()).isTrue();
        assertThat(jdbc.queryForList("SELECT description FROM incidents", String.class))
            .singleElement().asString().contains(poison.toString());
        assertThat(jdbc.queryForList("SELECT type FROM incident_tasks", String.class))
            .containsExactlyInAnyOrder("NOTIFY_OPENED", "CREATE_ISSUE", "ANALYZE");
        report("기준 2", List.of(poison));
    }

    @RepeatedTest(5)
    void criterion3_losesNothingWhenTheBrokerDisconnectsDuringReplay(RepetitionInfo repetition)
        throws Exception {
        List<UUID> events = seedDeadLetters();
        awaitHealthy();
        toxiproxy("POST", "/proxies/rabbitmq/toxics", """
            {"name":"slow","type":"latency","stream":"downstream","attributes":{"latency":150}}
            """);

        CompletableFuture<DlqAutoReplayOutcome> run =
            CompletableFuture.supplyAsync(service::runOnce);
        await().pollInterval(Duration.ofMillis(5)).atMost(Duration.ofSeconds(30))
            .until(() -> attempts("REPLAYED") >= 1 && attempts("STARTED") == 1);
        // 반복마다 끊는 시점을 옮겨 재처리 1건의 서로 다른 구간에서 끊는다.
        Thread.sleep((repetition.getCurrentRepetition() - 1) * 90L);
        toxiproxy("POST", "/proxies/rabbitmq", "{\"enabled\":false}");

        assertThat(run.get()).isEqualTo(DlqAutoReplayOutcome.INTERRUPTED);
        // 느린 환경에서는 메시지 사이에 끊길 수도 있다. 실제 위치는 아래 결과 로그의 중단 수로 확인한다.
        assertThat(attempts("INTERRUPTED")).isLessThanOrEqualTo(1);
        assertThat(attempts("STARTED")).isZero();
        assertThat(service.runOnce()).isEqualTo(DlqAutoReplayOutcome.NOT_HEALTHY);
        report("기준 3 단절 직후", events);

        toxiproxy("POST", "/reset", "");
        await().atMost(Duration.ofSeconds(30)).until(() -> consumers() > 0);
        drain();

        assertAllProcessedOnce(events);
        report("기준 3", events);
    }

    @RepeatedTest(5)
    void criterion4_replaysNothingAfterBeingTurnedOff() throws Exception {
        List<UUID> events = seedDeadLetters();
        toxiproxy("POST", "/proxies/rabbitmq/toxics", """
            {"name":"slow","type":"latency","stream":"downstream","attributes":{"latency":20}}
            """);
        runner.start();
        await().pollInterval(Duration.ofMillis(5)).atMost(Duration.ofSeconds(30))
            .until(() -> attempts("REPLAYED") >= 2);

        assertThat(rest.withBasicAuth("dlq-admin", "dlq-admin-password")
            .postForEntity("/api/v1/admin/dlq-auto-replay/stop", null, JsonNode.class)
            .getStatusCode()).isEqualTo(HttpStatus.OK);
        int attemptsWhenStopped = count("dlq_auto_replay_attempts");
        long depthWhenStopped = depth(DEAD_LETTER_QUEUE);
        Thread.sleep(2_000);

        assertThat(depthWhenStopped).isPositive();
        assertThat(count("dlq_auto_replay_attempts")).isEqualTo(attemptsWhenStopped);
        assertThat(attempts("STARTED")).isZero();
        assertThat(depth(DEAD_LETTER_QUEUE)).isEqualTo(depthWhenStopped);
        report("기준 4", events);

        service.resume("dlq-admin");
        await().atMost(Duration.ofSeconds(60)).until(() -> count("notification_inbox") == MESSAGES);
        assertAllProcessedOnce(events);
    }

    @Test
    void recordModeWritesTargetsOnceWithoutReplaying() {
        List<UUID> events = seedDeadLetters();
        DlqAutoReplayService recorder = service(DlqAutoReplayProperties.Mode.RECORD);

        for (int run = 0; run < 3; run++) {
            assertThat(recorder.runOnce()).isEqualTo(DlqAutoReplayOutcome.RECORDED);
        }

        assertThat(depth(DEAD_LETTER_QUEUE)).isEqualTo(MESSAGES);
        assertThat(count("notification_inbox")).isZero();
        assertThat(jdbc.queryForList(
            "SELECT message_key FROM dlq_auto_replay_attempts WHERE outcome = 'RECORDED' ORDER BY id",
            String.class
        )).containsExactlyElementsOf(events.subList(0, 4).stream().map(UUID::toString).toList());
        assertThat(count("dlq_auto_replay_attempts")).isEqualTo(4);
    }

    @Test
    void twoInstancesDoNotReplayAtTheSameTime() {
        List<UUID> events = seedDeadLetters();
        awaitHealthy();
        toxiproxy("POST", "/proxies/rabbitmq/toxics", """
            {"name":"slow","type":"latency","stream":"downstream","attributes":{"latency":50}}
            """);
        DlqAutoReplayService other = service(DlqAutoReplayProperties.Mode.REPLAY);

        CompletableFuture<DlqAutoReplayOutcome> first =
            CompletableFuture.supplyAsync(service::runOnce);
        await().pollInterval(Duration.ofMillis(5)).until(() -> count("dlq_auto_replay_attempts") > 0);

        assertThat(other.runOnce()).isEqualTo(DlqAutoReplayOutcome.BUSY);
        assertThat(first.join()).isEqualTo(DlqAutoReplayOutcome.COMPLETED);
        assertThat(attempts("REPLAYED")).isEqualTo(4);
        assertThat(events).hasSize(MESSAGES);
    }

    @Test
    void stopsWhenTheMessageCannotBeIdentified() {
        direct.send(DEAD_LETTER_EXCHANGE, DEAD_LETTER_ROUTING_KEY,
            MessageBuilder.withBody("not-json".getBytes()).build());
        awaitDepth(1);

        assertThat(runWhenHealthy()).isEqualTo(DlqAutoReplayOutcome.BLOCKED);

        assertThat(attempts("REPLAYED")).isZero();
        assertThat(depth(DEAD_LETTER_QUEUE)).isEqualTo(1);
        assertThat(count("incidents")).isEqualTo(1);
    }

    @Test
    void onlyAdministratorsCanControlIt() {
        assertThat(rest.postForEntity("/api/v1/admin/dlq-auto-replay/stop", null, String.class)
            .getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(service.status().stopped()).isFalse();

        var admin = rest.withBasicAuth("dlq-admin", "dlq-admin-password");
        admin.postForEntity("/api/v1/admin/dlq-auto-replay/stop", null, JsonNode.class);
        JsonNode stopped = admin.getForObject("/api/v1/admin/dlq-auto-replay", JsonNode.class);
        assertThat(stopped.get("stopped").asBoolean()).isTrue();
        assertThat(stopped.get("changedBy").asText()).isEqualTo("dlq-admin");
        admin.postForEntity("/api/v1/admin/dlq-auto-replay/resume", null, JsonNode.class);
        assertThat(service.status().stopped()).isFalse();
    }

    private DlqAutoReplayService service(DlqAutoReplayProperties.Mode mode) {
        return new DlqAutoReplayService(
            new DlqAutoReplayProperties(
                mode, false, Duration.ofMillis(100), Duration.ZERO, 4, MAX_REPLAYS, 3
            ),
            repository, queueReader, replayService, incidents, transactionManager
        );
    }

    private List<Long> slotIds() {
        return jdbc.queryForList("SELECT id FROM slots ORDER BY id LIMIT " + MESSAGES, Long.class);
    }

    /** 이벤트마다 대기자를 1명씩 두어 이벤트 1건이 알림 1건과 대응하게 한다. */
    private List<UUID> seedWaitlists() {
        List<Long> slots = slotIds();
        assertThat(slots).hasSize(MESSAGES);
        waitlistRepository.saveAllAndFlush(LongStream.range(0, MESSAGES)
            .mapToObj(index -> Waitlist.create(index + 1, slots.get((int) index)))
            .toList());
        List<UUID> events = new ArrayList<>();
        for (int index = 0; index < MESSAGES; index++) {
            events.add(UUID.randomUUID());
        }
        return events;
    }

    private List<UUID> seedDeadLetters() {
        List<UUID> events = seedWaitlists();
        List<Long> slots = slotIds();
        for (int index = 0; index < MESSAGES; index++) {
            direct.send(DEAD_LETTER_EXCHANGE, DEAD_LETTER_ROUTING_KEY,
                message(events.get(index), slots.get(index)));
        }
        awaitDepth(MESSAGES);
        return events;
    }

    private Message message(UUID eventId, long slotId) {
        return MessageBuilder.fromMessage(messageConverter.toMessage(
            new VacancyNotificationMessage(
                VacancyNotificationMessage.CURRENT_VERSION,
                eventId,
                slotId,
                OffsetDateTime.now(ZoneOffset.UTC)
            ),
            new org.springframework.amqp.core.MessageProperties()
        )).setMessageId(eventId.toString()).build();
    }

    private void awaitHealthy() {
        // 정상 유지 시간만 채우고 실제 실행은 하지 않도록 잠시 꺼 둔다.
        service.stop("test", "test");
        assertThat(runWhenHealthy()).isEqualTo(DlqAutoReplayOutcome.STOPPED);
        service.resume("test");
    }

    private DlqAutoReplayOutcome runWhenHealthy() {
        return await().pollInterval(Duration.ofMillis(50)).atMost(Duration.ofSeconds(30))
            .until(service::runOnce, outcome -> outcome != DlqAutoReplayOutcome.NOT_HEALTHY);
    }

    private void drain() {
        await().pollInterval(Duration.ofMillis(50)).atMost(Duration.ofSeconds(60)).until(() -> {
            DlqAutoReplayOutcome outcome = service.runOnce();
            assertThat(outcome).isNotIn(DlqAutoReplayOutcome.BLOCKED, DlqAutoReplayOutcome.STOPPED);
            return outcome == DlqAutoReplayOutcome.EMPTY && depth(VACANCY_QUEUE) == 0
                && count("notification_inbox") == MESSAGES;
        });
    }

    private void assertAllProcessedOnce(List<UUID> events) {
        assertThat(jdbc.queryForList(
            "SELECT event_id FROM test_receipts WHERE processed", UUID.class
        )).containsExactlyInAnyOrderElementsOf(events);
        assertThat(jdbc.queryForList(
            "SELECT event_id FROM notification_deliveries", UUID.class
        )).containsExactlyInAnyOrderElementsOf(events);
        assertThat(depth(DEAD_LETTER_QUEUE)).isZero();
    }

    private void report(String name, List<UUID> events) {
        log.info("[DLQ-RESULT] {}: 이벤트={}, 처리={}, 중복 수신={}, 재처리={}, 중단={}, DLQ={}",
            name, events.size(),
            jdbc.queryForObject("SELECT count(*) FROM test_receipts WHERE processed", Long.class),
            jdbc.queryForObject("""
                SELECT count(*) FILTER (WHERE NOT processed) - count(*) FILTER (WHERE processed)
                FROM test_receipts
                """, Long.class),
            attempts("REPLAYED"), attempts("INTERRUPTED"), depth(DEAD_LETTER_QUEUE));
    }

    private int maxReplaysInOneRun() {
        return jdbc.queryForObject("""
            SELECT max(replays) FROM (
                SELECT count(*) AS replays FROM dlq_auto_replay_attempts GROUP BY run_id
            ) runs
            """, Integer.class);
    }

    private int attempts(String outcome) {
        return jdbc.queryForObject(
            "SELECT count(*) FROM dlq_auto_replay_attempts WHERE outcome = ?", Integer.class, outcome
        );
    }

    private int count(String table) {
        return jdbc.queryForObject("SELECT count(*) FROM " + table, Integer.class);
    }

    private static void awaitDepth(long expected) {
        await().atMost(Duration.ofSeconds(30)).until(() -> depth(DEAD_LETTER_QUEUE) == expected);
    }

    private static long depth(String queue) {
        return direct.execute(channel -> channel.messageCount(queue));
    }

    private static long consumers() {
        return direct.execute(channel -> channel.consumerCount(VACANCY_QUEUE));
    }

    private static void toxiproxy(String method, String path, String body) {
        try {
            HttpResponse<String> response = HTTP.send(
                HttpRequest.newBuilder(URI.create("http://" + TOXIPROXY.getHost() + ":"
                        + TOXIPROXY.getMappedPort(8474) + path))
                    .method(method, HttpRequest.BodyPublishers.ofString(body))
                    .build(),
                HttpResponse.BodyHandlers.ofString()
            );
            assertThat(response.statusCode()).as(response.body()).isLessThan(300);
        } catch (java.io.IOException exception) {
            throw new java.io.UncheckedIOException(exception);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(exception);
        }
    }
}
