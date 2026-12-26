package com.waitflow.experiment;

import static com.waitflow.support.UserApiTestRequest.signIn;
import static com.waitflow.support.UserApiTestRequest.userEntity;
import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.rabbitmq.client.AMQP;
import com.rabbitmq.client.Channel;
import com.rabbitmq.client.Connection;
import com.rabbitmq.client.ConnectionFactory;
import com.waitflow.experiment.OutboxExperimentProbe.PublishBatch;
import com.waitflow.notification.messaging.RabbitNotificationConfiguration;
import com.waitflow.notification.service.VacancyNotificationDispatcher;
import com.zaxxer.hikari.HikariDataSource;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.BooleanSupplier;
import java.util.function.ToDoubleFunction;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.Network;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * Outbox 장애 실험. 통과 여부가 아니라 측정값을 JSON으로 남기는 것이 목적이다.
 *
 * <p>애플리케이션의 AMQP 연결은 발행자와 소비자 모두 Toxiproxy를 거친다. 측정용 감사 큐와
 * 측정용 SQL은 애플리케이션의 연결과 Hikari Pool을 쓰지 않는다.
 *
 * <pre>
 * .\mvnw.cmd "-Dtest=OutboxBrokerFailureExperiment#experimentA_*" test
 * </pre>
 */
@Testcontainers
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
        "waitflow.notification.mq-enabled=true",
        "waitflow.notification.outbox.scheduling-enabled=true",
        // 알림 작업 행 생성까지만 관찰한다. 외부 Webhook은 호출하지 않는다.
        "waitflow.notification.delivery.enabled=true",
        "waitflow.notification.delivery.scheduling-enabled=false"
    }
)
class OutboxBrokerFailureExperiment {

    private static final int RUNS = Integer.getInteger("outbox.experiment.runs", 5);
    private static final int EVENTS = Integer.getInteger("outbox.experiment.events", 1_000);
    private static final int CONFIRM_LOSS_EVENTS =
        Integer.getInteger("outbox.experiment.confirm-loss-events", 10);
    private static final Duration OUTAGE =
        Duration.ofSeconds(Integer.getInteger("outbox.experiment.outage-seconds", 60));
    private static final Duration CONFIRM_LOSS_HOLD = Duration.ofSeconds(
        Integer.getInteger("outbox.experiment.confirm-loss-hold-seconds", 305)
    );
    private static final Path OUTPUT = Path.of(
        System.getProperty("outbox.experiment.output", "docs/experiments/results")
    );
    private static final int CANCEL_THREADS = 8;
    private static final long SAMPLE_INTERVAL_MS = 50;
    private static final String AUDIT_QUEUE = "experiment.audit";
    private static final String PROXY = "rabbitmq";

    private static final Network NETWORK = Network.newNetwork();

    @Container
    @ServiceConnection
    static final PostgreSQLContainer<?> POSTGRES =
        new PostgreSQLContainer<>("postgres:17-alpine");

    @Container
    static final GenericContainer<?> RABBIT = new GenericContainer<>("rabbitmq:4-alpine")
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

    private static final HttpClient HTTP = HttpClient.newHttpClient();
    private static final Map<String, Integer> AUDIT = new ConcurrentHashMap<>();
    private static Connection auditConnection;
    private static Channel auditChannel;

    @DynamicPropertySource
    static void rabbitThroughToxiproxy(DynamicPropertyRegistry registry) {
        toxiproxy("POST", "/proxies", """
            {"name":"%s","listen":"0.0.0.0:8666","upstream":"rabbitmq:5672","enabled":true}
            """.formatted(PROXY));
        registry.add("spring.rabbitmq.host", TOXIPROXY::getHost);
        registry.add("spring.rabbitmq.port", () -> TOXIPROXY.getMappedPort(8666));
        registry.add("spring.rabbitmq.username", () -> "waitflow");
        registry.add("spring.rabbitmq.password", () -> "waitflow");
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class ProbeConfiguration {
        @Bean
        static OutboxExperimentProbe outboxExperimentProbe() {
            return new OutboxExperimentProbe(VacancyNotificationDispatcher.class);
        }
    }

    @Autowired
    private TestRestTemplate restTemplate;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private MeterRegistry meterRegistry;
    @Autowired
    private HikariDataSource hikari;
    @Autowired
    private OutboxExperimentProbe probe;
    @Autowired
    private RabbitTemplate rabbitTemplate;

    private final JdbcTemplate sql = new JdbcTemplate(new DriverManagerDataSource(
        POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword()
    ));

    /** 감사 큐는 프록시를 거치지 않으므로 브로커가 실제로 받은 발행을 센다. */
    @BeforeAll
    static void openAuditQueue() throws Exception {
        ConnectionFactory factory = new ConnectionFactory();
        factory.setHost(RABBIT.getHost());
        factory.setPort(RABBIT.getMappedPort(5672));
        factory.setUsername("waitflow");
        factory.setPassword("waitflow");
        auditConnection = factory.newConnection("experiment-audit");
        auditChannel = auditConnection.createChannel();
        auditChannel.exchangeDeclare(
            RabbitNotificationConfiguration.VACANCY_EXCHANGE, "direct", true
        );
        auditChannel.queueDeclare(AUDIT_QUEUE, true, false, false, null);
        auditChannel.queueBind(
            AUDIT_QUEUE,
            RabbitNotificationConfiguration.VACANCY_EXCHANGE,
            RabbitNotificationConfiguration.VACANCY_ROUTING_KEY
        );
        auditChannel.basicConsume(
            AUDIT_QUEUE,
            true,
            (tag, delivery) -> AUDIT.merge(
                delivery.getProperties().getMessageId(), 1, Integer::sum
            ),
            tag -> { }
        );
    }

    @AfterAll
    static void closeAuditQueue() throws Exception {
        auditConnection.close();
    }

    @Test
    void experimentA_connectionOutageAndRecovery() throws Exception {
        repeat("outbox-outage", "toxiproxy-disabled", this::runOutage);
    }

    @Test
    void experimentB_publisherConfirmLoss() throws Exception {
        repeat("outbox-confirm-loss", "downstream-blocked",
            result -> runConfirmLoss(result, Duration.ZERO));
    }

    /**
     * 실험 B의 보충. 첫 실패가 커밋된 뒤에도 막힘을 유지해, 재연결이 오래 멈추고 임대가
     * 끝날 수 있는 구간까지 관찰한다. 기본 유지 시간은 1단계 B에서 막혀 있던 시간이다.
     */
    @Test
    void supplementB_confirmLossHeld() throws Exception {
        repeat("outbox-confirm-loss", "downstream-blocked-held",
            result -> runConfirmLoss(result, CONFIRM_LOSS_HOLD));
    }

    @Test
    void experimentC_slowBroker() throws Exception {
        for (int latency : new int[] {0, 100, 500}) {
            repeat(
                "outbox-slow-broker",
                "latency-" + latency + "ms",
                result -> runSlowBroker(result, latency)
            );
        }
    }

    // ---------------------------------------------------------------- 실험 A

    private void runOutage(Map<String, Object> result) throws Exception {
        List<long[]> reservations = seed(EVENTS);
        long disconnectedAt = System.nanoTime();
        enableProxy(false);

        // 측정 구간에 로그인 시간이 섞이지 않도록 취소할 사용자를 미리 로그인시킨다.
        signIn(restTemplate, reservations.stream().mapToLong(row -> row[1]).toArray());
        long cancelStarted = System.nanoTime();
        Map<Integer, Long> statuses = cancelAll(reservations);
        result.put("cancelElapsedMs", since(cancelStarted));
        result.put("cancelStatusCounts", statuses);
        long succeeded = statuses.getOrDefault(HttpStatus.NO_CONTENT.value(), 0L);
        result.put("cancelSucceeded", succeeded);

        while (System.nanoTime() - disconnectedAt < OUTAGE.toNanos()) {
            Thread.sleep(20);
        }
        result.put("atRecovery", state());
        result.put("attemptsAtRecovery", attempts());
        result.put("outageMs", since(disconnectedAt));

        enableProxy(true);
        waitForCompletion(result, System.nanoTime(), succeeded, Duration.ofMinutes(10));
        summarize(result, succeeded);
    }

    // ---------------------------------------------------------------- 실험 B

    private void runConfirmLoss(Map<String, Object> result, Duration hold) throws Exception {
        seed(CONFIRM_LOSS_EVENTS);
        Map<String, Double> outcomesBefore = outboxOutcomes();
        // 발행용 채널이 없으면 메시지를 보내기 전 channel.open에서 멈춘다. 이미 발행하던
        // 앱에서 확인 응답만 사라지는 조건을 만들려고 채널을 미리 열어 캐시에 둔다.
        rabbitTemplate.execute(channel -> channel.queueDeclarePassive(
            RabbitNotificationConfiguration.VACANCY_QUEUE
        ));
        toxiproxy("POST", "/proxies/" + PROXY + "/toxics", """
            {"name":"confirm-loss","type":"timeout","stream":"downstream",
             "toxicity":1.0,"attributes":{"timeout":0}}
            """);
        long blockedAt = System.nanoTime();

        cancelInOneTransaction();

        // 브로커가 받은 이벤트에 대해 앱이 실패를 커밋한 시점까지 막아 둔다.
        boolean failureCommitted = await(Duration.ofMinutes(15), () ->
            !AUDIT.isEmpty() && count(
                "SELECT count(*) FROM notification_outbox WHERE attempts > 0"
            ) > 0
        );
        result.put("failureCommittedWhileBlocked", failureCommitted);
        if (AUDIT.isEmpty()) {
            throw new IllegalStateException("브로커가 메시지를 받지 못해 확인 유실 조건이 아님");
        }
        while (since(blockedAt) < hold.toMillis()) {
            Thread.sleep(100);
        }
        result.put("blockedMs", since(blockedAt));
        result.put("atRelease", state());
        result.put("attemptsAtRelease", attempts());
        result.put("brokerReceivedAtRelease", auditSummary());
        result.put("queuesAtRelease", queues());

        toxiproxy("DELETE", "/proxies/" + PROXY + "/toxics/confirm-loss", null);
        waitForCompletion(result, System.nanoTime(), CONFIRM_LOSS_EVENTS, Duration.ofMinutes(10));
        summarize(result, CONFIRM_LOSS_EVENTS);
        Map<String, Double> outcomes = outboxOutcomes();
        outcomes.replaceAll((outcome, total) -> total - outcomesBefore.getOrDefault(outcome, 0.0));
        result.put("outboxOutcomes", outcomes);
        result.put("duplicatePublishReproduced",
            AUDIT.values().stream().anyMatch(copies -> copies > 1));
    }

    // ---------------------------------------------------------------- 실험 C

    private void runSlowBroker(Map<String, Object> result, int latencyMs) throws Exception {
        seed(EVENTS);
        if (latencyMs > 0) {
            toxiproxy("POST", "/proxies/" + PROXY + "/toxics", """
                {"name":"slow","type":"latency","stream":"downstream",
                 "toxicity":1.0,"attributes":{"latency":%d,"jitter":0}}
                """.formatted(latencyMs));
        }
        result.put("addedDownstreamLatencyMs", latencyMs);

        ConnectionSampler sampler = new ConnectionSampler();
        sampler.start();
        long started = System.nanoTime();
        cancelInOneTransaction();
        boolean published = await(Duration.ofMinutes(20), () -> count(
            "SELECT count(*) FROM notification_outbox WHERE status <> 'PUBLISHED'"
        ) == 0);
        result.put("publishElapsedMs", since(started));
        result.put("hikari", sampler.finish());
        result.put("publishedWithinLimit", published);
        waitForCompletion(result, started, EVENTS, Duration.ofMinutes(5));
        summarize(result, EVENTS);
    }

    // ---------------------------------------------------------------- 공통 절차

    private void repeat(String scenario, String variant, Scenario body) throws Exception {
        List<String> invalid = new ArrayList<>();
        for (int run = 0; run <= RUNS; run++) {
            reset();
            Map<String, Object> result = new LinkedHashMap<>();
            String runId = "%s_%s_%s_run-%d".formatted(LocalDate.now(), scenario, variant, run);
            result.put("runId", runId);
            result.put("warmup", run == 0);
            result.put("startedAt", OffsetDateTime.now().toString());
            result.put("environment", environment());
            double consumedBefore = listenerCount();
            result.put("listenerCountBefore", consumedBefore);
            try {
                body.run(result);
                result.put("valid", Boolean.TRUE.equals(result.get("completed")));
            } catch (Exception exception) {
                result.put("valid", false);
                result.put("invalidReason", exception.toString());
            }
            if (!Boolean.TRUE.equals(result.get("valid"))) {
                invalid.add(runId);
            }
            result.put("finishedAt", OffsetDateTime.now().toString());
            Files.createDirectories(OUTPUT);
            objectMapper.writerWithDefaultPrettyPrinter()
                .writeValue(OUTPUT.resolve(runId + ".json").toFile(), result);
            Map<String, Object> brief = new LinkedHashMap<>(result);
            brief.keySet().removeAll(List.of("environment", "batches"));
            System.out.println("OUTBOX_EXPERIMENT_RESULT "
                + objectMapper.writeValueAsString(brief));
        }
        assertThat(invalid).as("측정이 끝나지 않은 실행").isEmpty();
    }

    private void reset() throws Exception {
        toxiproxy("POST", "/reset", "");
        sql.execute("""
            TRUNCATE notification_deliveries, notification_inbox, notification_outbox,
                     reservation_idempotency_keys, waitlists, reservations, slots, users
            RESTART IDENTITY CASCADE
            """);
        boolean ready = await(Duration.ofMinutes(3), () -> {
            try {
                return auditChannel.queueDeclarePassive(
                    RabbitNotificationConfiguration.VACANCY_QUEUE
                ).getConsumerCount() == 1;
            } catch (Exception exception) {
                throw new IllegalStateException(exception);
            }
        });
        assertThat(ready).as("소비자 재연결").isTrue();
        auditChannel.queuePurge(RabbitNotificationConfiguration.VACANCY_QUEUE);
        auditChannel.queuePurge(RabbitNotificationConfiguration.DEAD_LETTER_QUEUE);
        Thread.sleep(1_500);
        AUDIT.clear();
        probe.clear();
    }

    /** 슬롯마다 예약 1건, 대기자 1명. 반환값은 {reservationId, ownerUserId}. */
    private List<long[]> seed(int size) {
        sql.update("INSERT INTO users (name) SELECT 'exp-' || n "
            + "FROM generate_series(1, ?) n", size * 2);
        sql.update("""
            INSERT INTO slots (service_name, start_at, end_at, capacity, reserved_count)
            SELECT 'outbox-experiment', now() + interval '30 days' + n * interval '1 hour',
                   now() + interval '30 days' + (n + 1) * interval '1 hour', 1, 1
            FROM generate_series(1, ?) n
            """, size);
        sql.update("INSERT INTO reservations (user_id, slot_id, status) "
            + "SELECT id, id, 'RESERVED' FROM slots");
        sql.update("INSERT INTO waitlists (user_id, slot_id, status, waitlist_type) "
            + "SELECT id + ?, id, 'WAITING', 'SLOT' FROM slots", size);
        sql.execute("ANALYZE");
        assertThat(count("SELECT count(*) FROM reservations")).isEqualTo(size);
        assertThat(count("SELECT count(*) FROM waitlists")).isEqualTo(size);
        return sql.query(
            "SELECT id, user_id FROM reservations ORDER BY id",
            (row, index) -> new long[] {row.getLong(1), row.getLong(2)}
        );
    }

    private Map<Integer, Long> cancelAll(List<long[]> reservations) throws Exception {
        List<Future<Integer>> futures = new ArrayList<>();
        try (ExecutorService executor = Executors.newFixedThreadPool(CANCEL_THREADS)) {
            for (long[] reservation : reservations) {
                futures.add(executor.submit(() -> restTemplate.exchange(
                    "/api/v1/reservations/" + reservation[0],
                    HttpMethod.DELETE,
                    userEntity(reservation[1]),
                    String.class
                ).getStatusCode().value()));
            }
        }
        Map<Integer, Long> counts = new TreeMap<>();
        for (Future<Integer> future : futures) {
            counts.merge(future.get(), 1L, Long::sum);
        }
        return counts;
    }

    /**
     * 모든 이벤트가 한꺼번에 발행 대상이 되도록, 취소 상태와 Outbox 행을 한 SQL 트랜잭션으로
     * 넣는다. API 취소는 배치 크기가 실행마다 달라져 트랜잭션 시간을 비교할 수 없다.
     */
    private void cancelInOneTransaction() {
        sql.execute("""
            WITH canceled AS (
                UPDATE reservations SET status = 'CANCELED', canceled_at = now()
                RETURNING slot_id
            ), released AS (
                UPDATE slots SET reserved_count = 0
                WHERE id IN (SELECT slot_id FROM canceled)
            )
            INSERT INTO notification_outbox
                (event_id, event_type, slot_id, status, occurred_at)
            SELECT gen_random_uuid(), 'VACANCY_NOTIFICATION_REQUESTED', slot_id,
                   'PENDING', now()
            FROM canceled
            """);
    }

    /** 실제 스케줄러와 소비자가 처리하기를 기다리기만 한다. */
    private void waitForCompletion(
        Map<String, Object> result, long origin, long expected, Duration limit
    ) throws Exception {
        long deadline = System.nanoTime() + limit.toNanos();
        Double firstPublished = null;
        Double allPublished = null;
        Double allConsumed = null;
        while (System.nanoTime() < deadline && (allPublished == null || allConsumed == null)) {
            Map<String, Object> state = state();
            double elapsed = since(origin);
            if (firstPublished == null && (long) state.get("published") > 0) {
                firstPublished = elapsed;
            }
            if (allPublished == null && (long) state.get("published") == expected
                && (long) state.get("pending") == 0) {
                allPublished = elapsed;
            }
            if (allConsumed == null && (long) state.get("inboxEvents") == expected
                && (long) state.get("waitlistsNotified") == expected) {
                allConsumed = elapsed;
            }
            Thread.sleep(100);
        }
        result.put("firstPublishedAfterMs", firstPublished);
        result.put("allPublishedAfterMs", allPublished);
        result.put("allNotifiedAfterMs", allConsumed);
        result.put("completed", allPublished != null && allConsumed != null);
        // 뒤늦게 도착하는 중복까지 관찰한다.
        Thread.sleep(5_000);
    }

    private void summarize(Map<String, Object> result, long expected) throws Exception {
        Map<String, Object> state = state();
        double consumed = listenerCount() - (double) result.get("listenerCountBefore");
        result.put("final", state);
        result.put("finalAttempts", attempts());
        result.put("brokerReceived", auditSummary());
        result.put("finalQueues", queues());
        result.put("lostEvents", count("""
            SELECT count(*) FROM reservations r
            WHERE r.status = 'CANCELED' AND NOT EXISTS (
                SELECT 1 FROM notification_outbox o
                JOIN notification_inbox i ON i.event_id = o.event_id
                WHERE o.slot_id = r.slot_id)
            """));
        result.put("listenerInvocations", consumed);
        result.put("duplicateDeliveriesSkipped", consumed - (long) state.get("inboxEvents"));
        result.put("waitlistsWithMultipleDeliveries", count("""
            SELECT count(*) FROM (SELECT waitlist_id FROM notification_deliveries
                GROUP BY waitlist_id HAVING count(*) > 1) duplicated
            """));
        result.put("expectedEvents", expected);

        List<PublishBatch> batches = probe.batches();
        List<PublishBatch> finished = batches.stream()
            .filter(batch -> batch.recordHeldMs() != null)
            .toList();
        result.put("claimTransactionHeldMs", stats(finished, PublishBatch::claimHeldMs));
        result.put("recordTransactionHeldMs", stats(finished, PublishBatch::recordHeldMs));
        // 묶음 하나가 트랜잭션을 연 시간의 합. 발행까지 한 트랜잭션이던 이전 값과 비교한다.
        result.put("transactionHeldMs",
            stats(finished, batch -> batch.claimHeldMs() + batch.recordHeldMs()));
        result.put("dispatchMs", stats(finished, PublishBatch::dispatchMs));
        result.put("unfinishedBatches", batches.size() - finished.size());
        result.put("dispatchFailures", probe.failures());
        result.put("batches", batches);
    }

    // ---------------------------------------------------------------- 관측

    private Map<String, Object> state() {
        return sql.queryForObject("""
            SELECT (SELECT count(*) FROM notification_outbox WHERE status = 'PENDING'),
                   (SELECT count(*) FROM notification_outbox WHERE status = 'PUBLISHED'),
                   (SELECT count(*) FROM notification_inbox),
                   (SELECT count(*) FROM waitlists WHERE status = 'NOTIFIED'),
                   (SELECT count(*) FROM notification_deliveries),
                   (SELECT count(*) FROM notification_outbox WHERE status = 'PUBLISHING')
            """, (row, index) -> {
            Map<String, Object> state = new LinkedHashMap<>();
            state.put("pending", row.getLong(1));
            state.put("published", row.getLong(2));
            state.put("inboxEvents", row.getLong(3));
            state.put("waitlistsNotified", row.getLong(4));
            state.put("deliveryRows", row.getLong(5));
            state.put("publishing", row.getLong(6));
            return state;
        });
    }

    private Map<String, Long> attempts() {
        Map<String, Long> distribution = new LinkedHashMap<>();
        sql.query("SELECT attempts, count(*) FROM notification_outbox GROUP BY 1 ORDER BY 1",
            row -> {
                distribution.put(row.getString(1), row.getLong(2));
            });
        return distribution;
    }

    private static Map<String, Object> auditSummary() {
        Map<String, Integer> snapshot = Map.copyOf(AUDIT);
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("messages", snapshot.values().stream().mapToInt(Integer::intValue).sum());
        summary.put("uniqueEvents", snapshot.size());
        summary.put("eventsPublishedMoreThanOnce",
            snapshot.values().stream().filter(copies -> copies > 1).count());
        summary.put("maxCopiesPerEvent",
            snapshot.values().stream().mapToInt(Integer::intValue).max().orElse(0));
        return summary;
    }

    private static List<String> queues() throws Exception {
        return RABBIT.execInContainer(
            "rabbitmqctl", "-q", "list_queues", "--no-table-headers",
            "name", "messages_ready", "messages_unacknowledged"
        ).getStdout().lines().toList();
    }

    private Map<String, Double> outboxOutcomes() {
        Map<String, Double> outcomes = new TreeMap<>();
        meterRegistry.find("waitflow.notification.outbox.events").counters().forEach(counter ->
            outcomes.put(counter.getId().getTag("outcome"), counter.count()));
        return outcomes;
    }

    private double listenerCount() {
        return meterRegistry.find("spring.rabbitmq.listener").timers().stream()
            .mapToDouble(Timer::count).sum();
    }

    private long count(String query) {
        return sql.queryForObject(query, Long.class);
    }

    private Map<String, Object> environment() {
        Map<String, Object> environment = new LinkedHashMap<>();
        environment.put("commit", System.getProperty("outbox.experiment.commit", "unknown"));
        environment.put("os", System.getProperty("os.name"));
        environment.put("java", System.getProperty("java.version"));
        environment.put("processors", Runtime.getRuntime().availableProcessors());
        environment.put("hikariMaximumPoolSize", hikari.getMaximumPoolSize());
        environment.put("postgres", POSTGRES.getDockerImageName());
        environment.put("rabbitmq", RABBIT.getDockerImageName());
        environment.put("toxiproxy", TOXIPROXY.getDockerImageName());
        environment.put("cancelThreads", CANCEL_THREADS);
        return environment;
    }

    private static <T> Map<String, Object> stats(List<T> values, ToDoubleFunction<T> value) {
        return distribution(values.stream().map(value::applyAsDouble).toList());
    }

    private static Map<String, Object> distribution(List<Double> values) {
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("count", values.size());
        if (values.isEmpty()) {
            return summary;
        }
        List<Double> sorted = new ArrayList<>(values);
        Collections.sort(sorted);
        int size = sorted.size();
        summary.put("min", sorted.getFirst());
        summary.put("median", (sorted.get((size - 1) / 2) + sorted.get(size / 2)) / 2);
        summary.put("max", sorted.getLast());
        summary.put("sum", sorted.stream().mapToDouble(Double::doubleValue).sum());
        return summary;
    }

    private static double since(long nanos) {
        return (System.nanoTime() - nanos) / 1_000_000.0;
    }

    private static boolean await(Duration limit, BooleanSupplier condition) throws Exception {
        long deadline = System.nanoTime() + limit.toNanos();
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) {
                return true;
            }
            Thread.sleep(100);
        }
        return false;
    }

    private static void enableProxy(boolean enabled) {
        toxiproxy("POST", "/proxies/" + PROXY, "{\"enabled\":" + enabled + "}");
    }

    private static void toxiproxy(String method, String path, String body) {
        try {
            HttpResponse<String> response = HTTP.send(
                HttpRequest.newBuilder(URI.create("http://" + TOXIPROXY.getHost() + ":"
                        + TOXIPROXY.getMappedPort(8474) + path))
                    .method(method, body == null
                        ? HttpRequest.BodyPublishers.noBody()
                        : HttpRequest.BodyPublishers.ofString(body))
                    .build(),
                HttpResponse.BodyHandlers.ofString()
            );
            if (response.statusCode() >= 300) {
                throw new IllegalStateException(
                    path + " -> " + response.statusCode() + " " + response.body()
                );
            }
        } catch (java.io.IOException exception) {
            throw new IllegalStateException(exception);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(exception);
        }
    }

    @FunctionalInterface
    private interface Scenario {
        void run(Map<String, Object> result) throws Exception;
    }

    /** Actuator가 노출하는 hikaricp.connections.active와 Pool의 즉시 값을 함께 샘플링한다. */
    private final class ConnectionSampler extends Thread {
        private final List<Double> metric = Collections.synchronizedList(new ArrayList<>());
        private final List<Double> pool = Collections.synchronizedList(new ArrayList<>());
        private volatile boolean running = true;

        private ConnectionSampler() {
            super("hikari-sampler");
            setDaemon(true);
        }

        @Override
        public void run() {
            Gauge gauge = meterRegistry.get("hikaricp.connections.active").gauge();
            while (running) {
                metric.add(gauge.value());
                pool.add((double) hikari.getHikariPoolMXBean().getActiveConnections());
                try {
                    Thread.sleep(SAMPLE_INTERVAL_MS);
                } catch (InterruptedException exception) {
                    return;
                }
            }
        }

        private Map<String, Object> finish() throws InterruptedException {
            running = false;
            join();
            Map<String, Object> summary = new LinkedHashMap<>();
            summary.put("sampleIntervalMs", SAMPLE_INTERVAL_MS);
            summary.put("hikaricp_connections_active", describe(metric));
            summary.put("poolActiveConnections", describe(pool));
            return summary;
        }

        private Map<String, Object> describe(List<Double> samples) {
            Map<String, Object> summary = distribution(samples);
            summary.put("mean",
                samples.stream().mapToDouble(Double::doubleValue).average().orElse(0));
            summary.put("shareWithAtLeastOneActive",
                samples.stream().filter(v -> v >= 1).count() / (double) samples.size());
            return summary;
        }
    }
}
