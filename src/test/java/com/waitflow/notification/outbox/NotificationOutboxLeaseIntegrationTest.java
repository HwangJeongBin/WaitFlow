package com.waitflow.notification.outbox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mockingDetails;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;

import com.waitflow.notification.messaging.RabbitNotificationConfiguration;
import com.waitflow.notification.messaging.RabbitVacancyNotificationDispatcher;
import com.waitflow.notification.messaging.VacancyNotificationMessage;
import com.waitflow.notification.outbox.NotificationOutboxResultService.RecordedResult;
import com.waitflow.notification.service.NotificationService;
import com.waitflow.notification.service.VacancyNotificationDispatchResult;
import com.waitflow.waitlist.domain.Waitlist;
import com.waitflow.waitlist.domain.WaitlistStatus;
import com.waitflow.waitlist.repository.WaitlistRepository;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.core.Binding;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * 실제 PostgreSQL과 RabbitMQ로 임대 동작을 검증한다. 앱 종료는 다음 단계를 호출하지 않고
 * 임대 시각을 과거로 옮겨 재현한다. DB에 남는 상태는 프로세스가 죽은 경우와 같다.
 */
@Testcontainers
@SpringBootTest(properties = {
    "waitflow.notification.mq-enabled=true",
    "waitflow.notification.outbox.scheduling-enabled=false",
    "waitflow.cache.slot.enabled=false",
    "spring.rabbitmq.connection-timeout=1s"
})
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@Sql(statements = {
    "DELETE FROM notification_deliveries",
    "DELETE FROM notification_inbox",
    "DELETE FROM notification_outbox",
    "DELETE FROM waitlists"
})
class NotificationOutboxLeaseIntegrationTest {

    private static final int AMQP_PORT = 5672;
    private static final Duration WAIT = Duration.ofSeconds(20);

    @Container
    @ServiceConnection
    static final PostgreSQLContainer<?> POSTGRES =
        new PostgreSQLContainer<>("postgres:17-alpine");

    @Container
    static final GenericContainer<?> RABBITMQ =
        new GenericContainer<>("rabbitmq:4-alpine")
            .withEnv("RABBITMQ_DEFAULT_USER", "waitflow")
            .withEnv("RABBITMQ_DEFAULT_PASS", "waitflow")
            .withExposedPorts(AMQP_PORT)
            .waitingFor(Wait.forLogMessage(".*Server startup complete.*", 1));

    @DynamicPropertySource
    static void rabbitProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.rabbitmq.host", RABBITMQ::getHost);
        registry.add("spring.rabbitmq.port", () -> RABBITMQ.getMappedPort(AMQP_PORT));
        registry.add("spring.rabbitmq.username", () -> "waitflow");
        registry.add("spring.rabbitmq.password", () -> "waitflow");
    }

    @Autowired
    private NotificationOutboxPublisher publisher;

    @Autowired
    private NotificationOutboxClaimService claimService;

    @Autowired
    private NotificationOutboxResultService resultService;

    @Autowired
    private NotificationOutboxRepository outboxRepository;

    @Autowired
    private WaitlistRepository waitlistRepository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private AmqpAdmin amqpAdmin;

    @Autowired
    private Binding vacancyBinding;

    @MockitoSpyBean
    private RabbitVacancyNotificationDispatcher dispatcher;

    @MockitoSpyBean
    private NotificationService notificationService;

    private Waitlist waitlist;

    @BeforeEach
    void createWaitlist() {
        waitlist = waitlistRepository.saveAndFlush(Waitlist.create(2L, 1L));
    }

    @Test
    void republishesAfterLeaseExpiresWhenWorkerDiesRightAfterClaiming() {
        UUID eventId = saveEvent();
        NotificationOutboxClaim abandoned = claimService.claimDue();
        assertThat(abandoned.items()).hasSize(1);

        assertThat(publisher.publishPending()).isZero();
        assertThat(event(eventId).getStatus()).isEqualTo(NotificationOutboxStatus.PUBLISHING);

        expireLeases();
        assertThat(publisher.publishPending()).isEqualTo(1);

        assertThat(event(eventId).getStatus()).isEqualTo(NotificationOutboxStatus.PUBLISHED);
        assertThat(event(eventId).getAttempts()).isEqualTo(1);
        awaitNotified();
        assertThat(consumerCalls(eventId)).isEqualTo(1);
    }

    @Test
    void inboxAbsorbsDuplicateWhenWorkerDiesAfterBrokerAcceptedMessage() {
        UUID eventId = saveEvent();
        NotificationOutboxClaim abandoned = claimService.claimDue();
        assertThat(dispatch(abandoned)).containsExactly(
            VacancyNotificationDispatchResult.confirmed()
        );
        awaitNotified();
        OffsetDateTime firstNotifiedAt = currentWaitlist().getNotifiedAt();

        expireLeases();
        assertThat(publisher.publishPending()).isEqualTo(1);

        verify(notificationService, timeout(WAIT.toMillis()).times(2))
            .notifyWaitingUsers(eq(eventId), anyLong(), any());
        awaitQueueDrained();
        assertThat(event(eventId).getStatus()).isEqualTo(NotificationOutboxStatus.PUBLISHED);
        assertThat(count("notification_inbox")).isEqualTo(1);
        assertThat(currentWaitlist().getNotifiedAt()).isEqualTo(firstNotifiedAt);
    }

    @Test
    void rejectsLateResultsFromWorkerThatLostItsLease() {
        UUID eventId = saveEvent();
        NotificationOutboxClaim lost = claimService.claimDue();
        expireLeases();
        NotificationOutboxClaim current = claimService.claimDue();
        assertThat(current.recovered()).isEqualTo(1);
        assertThat(current.items()).hasSize(1);

        for (VacancyNotificationDispatchResult late : List.of(
            VacancyNotificationDispatchResult.confirmed(),
            VacancyNotificationDispatchResult.failed("late failure"),
            VacancyNotificationDispatchResult.notSent()
        )) {
            assertThat(resultService.record(lost, List.of(late)))
                .isEqualTo(new RecordedResult(0, 0, 0, 1));
        }

        NotificationOutboxEvent untouched = event(eventId);
        assertThat(untouched.getStatus()).isEqualTo(NotificationOutboxStatus.PUBLISHING);
        assertThat(untouched.getClaimToken()).isEqualTo(current.claimToken());
        assertThat(untouched.getAttempts()).isEqualTo(1);

        assertThat(resultService.record(
            current,
            List.of(VacancyNotificationDispatchResult.confirmed())
        )).isEqualTo(new RecordedResult(1, 0, 0, 0));
        assertThat(event(eventId).getStatus()).isEqualTo(NotificationOutboxStatus.PUBLISHED);
    }

    @Test
    void concurrentWorkersPublishEveryEventExactlyOnce() throws Exception {
        List<UUID> eventIds = IntStream.range(0, 400).mapToObj(ignored -> saveEvent()).toList();
        CyclicBarrier barrier = new CyclicBarrier(2);
        Callable<Integer> worker = () -> {
            barrier.await();
            int handled = 0;
            int claimed;
            while ((claimed = publisher.publishPending()) > 0) {
                handled += claimed;
            }
            return handled;
        };
        List<Integer> handled = new ArrayList<>();
        try (ExecutorService executor = Executors.newFixedThreadPool(2)) {
            for (Future<Integer> future : List.of(
                executor.submit(worker),
                executor.submit(worker)
            )) {
                handled.add(future.get());
            }
        }

        assertThat(handled).allMatch(amount -> amount > 0);
        assertThat(handled.stream().mapToInt(Integer::intValue).sum()).isEqualTo(400);
        assertThat(outboxRepository.countByStatusIn(List.of(NotificationOutboxStatus.PUBLISHED)))
            .isEqualTo(400);
        await().atMost(WAIT).until(() -> count("notification_inbox") == 400);
        awaitQueueDrained();
        Map<UUID, Long> calls = consumerCallsByEvent();
        assertThat(calls).containsOnlyKeys(eventIds).allSatisfy(
            (eventId, amount) -> assertThat(amount).isEqualTo(1)
        );
    }

    @Test
    void holdsNoTransactionWhilePublishing() {
        saveEvent();
        List<Object> observed = new ArrayList<>();
        doAnswer(invocation -> {
            observed.add(TransactionSynchronizationManager.isActualTransactionActive());
            // 다른 연결에서 보이면 가져오기 트랜잭션이 이미 커밋된 것이다.
            try (ExecutorService executor = Executors.newSingleThreadExecutor()) {
                observed.add(executor.submit(() -> jdbcTemplate.queryForObject(
                    "SELECT status FROM notification_outbox",
                    String.class
                )).get());
            }
            return invocation.callRealMethod();
        }).when(dispatcher).dispatchAll(any(), any());

        publisher.publishPending();

        assertThat(observed).containsExactly(false, "PUBLISHING");
    }

    @Test
    void doesNotTreatUnroutableMessageAsPublished() {
        UUID eventId = saveEvent();
        amqpAdmin.removeBinding(vacancyBinding);
        try {
            assertThat(publisher.publishPending()).isEqualTo(1);
        } finally {
            amqpAdmin.declareBinding(vacancyBinding);
        }

        NotificationOutboxEvent unrouted = event(eventId);
        assertThat(unrouted.getStatus()).isEqualTo(NotificationOutboxStatus.PENDING);
        assertThat(unrouted.getAttempts()).isEqualTo(1);
        assertThat(unrouted.getLastError()).contains("not routed");
        assertThat(count("notification_inbox")).isZero();

        makeDue();
        assertThat(publisher.publishPending()).isEqualTo(1);
        assertThat(event(eventId).getStatus()).isEqualTo(NotificationOutboxStatus.PUBLISHED);
        awaitNotified();
    }

    @Test
    void releasesUnsentEventsImmediatelyWhenBrokerIsDown() throws Exception {
        List<UUID> eventIds = List.of(saveEvent(), saveEvent(), saveEvent());
        RABBITMQ.execInContainer("rabbitmqctl", "stop_app");
        try {
            assertThat(publisher.publishPending()).isEqualTo(3);
        } finally {
            RABBITMQ.execInContainer("rabbitmqctl", "start_app");
            RABBITMQ.execInContainer("rabbitmqctl", "await_startup");
        }

        assertThat(eventIds).extracting(id -> event(id).getStatus())
            .containsOnly(NotificationOutboxStatus.PENDING);
        assertThat(eventIds).extracting(id -> event(id).getAttempts())
            .containsExactly(1, 0, 0);
        assertThat(event(eventIds.getFirst()).getLastError()).isNotBlank();

        makeDue();
        await().atMost(WAIT).until(() -> {
            makeDue();
            publisher.publishPending();
            return outboxRepository.countByStatusIn(
                List.of(NotificationOutboxStatus.PUBLISHED)
            ) == 3;
        });
        await().atMost(WAIT).until(() -> count("notification_inbox") == 3);
    }

    @Test
    void recordsPartiallyConfirmedBatchPerEvent() {
        UUID confirmed = saveEvent();
        UUID failed = saveEvent();
        UUID notSent = saveEvent();
        NotificationOutboxClaim claim = claimService.claimDue();

        RecordedResult recorded = resultService.record(claim, List.of(
            VacancyNotificationDispatchResult.confirmed(),
            VacancyNotificationDispatchResult.failed("Publisher confirm timed out"),
            VacancyNotificationDispatchResult.notSent()
        ));

        assertThat(recorded).isEqualTo(new RecordedResult(1, 1, 1, 0));
        assertThat(event(confirmed).getStatus()).isEqualTo(NotificationOutboxStatus.PUBLISHED);
        assertThat(event(failed).getStatus()).isEqualTo(NotificationOutboxStatus.PENDING);
        assertThat(event(failed).getAttempts()).isEqualTo(1);
        assertThat(event(failed).getNextAttemptAt()).isAfter(event(failed).getOccurredAt());
        assertThat(event(notSent).getStatus()).isEqualTo(NotificationOutboxStatus.PENDING);
        assertThat(event(notSent).getAttempts()).isZero();
        assertThat(claimService.claimDue().items())
            .extracting(item -> item.message().eventId())
            .containsExactly(notSent);
    }

    private List<VacancyNotificationDispatchResult> dispatch(NotificationOutboxClaim claim) {
        List<VacancyNotificationMessage> messages = claim.items().stream()
            .map(NotificationOutboxClaim.Item::message)
            .toList();
        return dispatcher.dispatchAll(messages, Duration.ofSeconds(10));
    }

    private UUID saveEvent() {
        return outboxRepository.saveAndFlush(NotificationOutboxEvent.vacancy(
            UUID.randomUUID(),
            1L,
            OffsetDateTime.now(ZoneOffset.UTC)
        )).getEventId();
    }

    private NotificationOutboxEvent event(UUID eventId) {
        return outboxRepository.findAll().stream()
            .filter(event -> event.getEventId().equals(eventId))
            .findFirst()
            .orElseThrow();
    }

    private void expireLeases() {
        jdbcTemplate.update("""
            UPDATE notification_outbox
            SET lease_until = CURRENT_TIMESTAMP - INTERVAL '1 second'
            WHERE status = 'PUBLISHING'
            """);
    }

    private void makeDue() {
        jdbcTemplate.update("""
            UPDATE notification_outbox
            SET next_attempt_at = CURRENT_TIMESTAMP
            WHERE status = 'PENDING'
            """);
    }

    private long count(String table) {
        return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM " + table, Long.class);
    }

    private Waitlist currentWaitlist() {
        return waitlistRepository.findById(waitlist.getId()).orElseThrow();
    }

    private void awaitNotified() {
        await().atMost(WAIT).until(
            () -> currentWaitlist().getStatus() == WaitlistStatus.NOTIFIED
        );
    }

    private void awaitQueueDrained() {
        await().atMost(WAIT).until(() -> {
            String output = RABBITMQ.execInContainer(
                "rabbitmqctl", "-q", "list_queues", "name", "messages"
            ).getStdout();
            return output.lines().anyMatch(line ->
                line.trim().equals(RabbitNotificationConfiguration.VACANCY_QUEUE + "\t0")
            );
        });
    }

    private long consumerCalls(UUID eventId) {
        return consumerCallsByEvent().getOrDefault(eventId, 0L);
    }

    private Map<UUID, Long> consumerCallsByEvent() {
        return mockingDetails(notificationService).getInvocations().stream()
            .filter(call -> call.getMethod().getName().equals("notifyWaitingUsers"))
            .map(call -> (UUID) call.getArgument(0))
            .collect(Collectors.groupingBy(id -> id, Collectors.counting()));
    }
}
