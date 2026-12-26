package com.waitflow.incident.dlqreplay;

import com.waitflow.incident.dlqreplay.DlqAutoReplayProperties.Mode;
import com.waitflow.incident.dlqreplay.DlqAutoReplayRepository.AttemptCount;
import com.waitflow.incident.domain.IncidentSignal;
import com.waitflow.incident.ingest.IncidentIngestService;
import com.waitflow.notification.messaging.DeadLetterReplayService;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 정해진 규칙으로만 DLQ 자동 재처리 여부를 판단하고, 실제 재처리는 기존 {@link
 * DeadLetterReplayService}에 1건씩 맡긴다.
 *
 * <p>횟수는 재처리보다 먼저 별도 Transaction으로 저장한다. 도중에 프로세스가 죽어도 횟수가 남아 같은
 * 메시지를 제한 없이 반복하지 않는다.
 */
@Service
@ConditionalOnDlqAutoReplay
public class DlqAutoReplayService {

    private static final Logger log = LoggerFactory.getLogger(DlqAutoReplayService.class);
    private static final String FINGERPRINT = "dlq-auto-replay-stopped";
    private static final String SYSTEM = "dlq-auto-replay";
    private static final int RECENT_ATTEMPTS = 50;

    private final DlqAutoReplayProperties properties;
    private final DlqAutoReplayRepository repository;
    private final DeadLetterQueueReader queue;
    private final DeadLetterReplayService replayService;
    private final IncidentIngestService incidents;
    private final TransactionTemplate newTransaction;
    private final DependencyHealthWindow health;

    public DlqAutoReplayService(
        DlqAutoReplayProperties properties,
        DlqAutoReplayRepository repository,
        DeadLetterQueueReader queue,
        DeadLetterReplayService replayService,
        IncidentIngestService incidents,
        PlatformTransactionManager transactionManager
    ) {
        this.properties = properties;
        this.repository = repository;
        this.queue = queue;
        this.replayService = replayService;
        this.incidents = incidents;
        this.newTransaction = new TransactionTemplate(transactionManager);
        this.newTransaction.setPropagationBehavior(
            TransactionDefinition.PROPAGATION_REQUIRES_NEW
        );
        this.health = new DependencyHealthWindow(
            properties.healthyFor(),
            properties.pollInterval().multipliedBy(3).plus(Duration.ofMinutes(1)),
            Instant::now
        );
    }

    /** 규칙을 모두 만족하면 최대 {@code batchSize}건을 처리한다. */
    DlqAutoReplayOutcome runOnce() {
        long depth;
        try {
            repository.ping();
            depth = queue.depth();
        } catch (RuntimeException exception) {
            health.unhealthy();
            log.debug("DLQ auto replay dependencies are unhealthy", exception);
            return DlqAutoReplayOutcome.NOT_HEALTHY;
        }
        health.healthy();
        Instant healthySince = health.satisfiedSince();
        if (healthySince == null) {
            return DlqAutoReplayOutcome.NOT_HEALTHY;
        }
        if (depth == 0) {
            return DlqAutoReplayOutcome.EMPTY;
        }
        try {
            return newTransaction.execute(status -> {
                if (!repository.tryLockRun()) {
                    return DlqAutoReplayOutcome.BUSY;
                }
                if (repository.findControl().stopped()) {
                    return DlqAutoReplayOutcome.STOPPED;
                }
                return properties.mode() == Mode.RECORD
                    ? record(depth, healthySince)
                    : replay(depth, healthySince);
            });
        } catch (RuntimeException exception) {
            health.unhealthy();
            log.warn("DLQ auto replay run failed: {}", exception.getClass().getSimpleName());
            return DlqAutoReplayOutcome.INTERRUPTED;
        }
    }

    /** 반환된 뒤에는 다시 켤 때까지 어떤 메시지도 자동으로 재처리되지 않는다. */
    public void stop(String reason, String changedBy) {
        newTransaction.executeWithoutResult(status -> {
            repository.lockControl();
            repository.updateControl(true, reason, changedBy);
        });
        log.info("DLQ auto replay stopped: changedBy={}", changedBy);
    }

    public void resume(String changedBy) {
        newTransaction.executeWithoutResult(status -> {
            repository.lockControl();
            repository.updateControl(false, null, changedBy);
            OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
            incidents.ingest(signal(false, "DLQ 자동 재처리를 다시 켰습니다.", now, now));
        });
        log.info("DLQ auto replay resumed: changedBy={}", changedBy);
    }

    public DlqAutoReplayStatus status() {
        DlqAutoReplayControl control = repository.findControl();
        return new DlqAutoReplayStatus(
            properties.mode(),
            control.stopped(),
            control.reason(),
            control.changedBy(),
            control.changedAt(),
            repository.findRecentAttempts(RECENT_ATTEMPTS)
        );
    }

    private DlqAutoReplayOutcome record(long depth, Instant healthySince) {
        List<Decision> decisions = queue.peek(properties.batchSize()).stream()
            .map(this::decide)
            .filter(decision -> !repository.isRecorded(
                decision.letter().key(), decision.reason()
            ))
            .toList();
        if (!decisions.isEmpty()) {
            long runId = repository.startRun(
                Mode.RECORD, depth, properties.batchSize(), healthySince
            );
            decisions.forEach(decision -> repository.insertAttempt(
                runId, decision.letter().key(), "RECORDED", decision.reason()
            ));
            repository.finishRun(runId, DlqAutoReplayOutcome.RECORDED);
            log.info("Recorded DLQ auto replay targets: count={}", decisions.size());
        }
        return DlqAutoReplayOutcome.RECORDED;
    }

    private DlqAutoReplayOutcome replay(long depth, Instant healthySince) {
        long runId = newTransaction.execute(status -> repository.startRun(
            Mode.REPLAY, depth, properties.batchSize(), healthySince
        ));
        DlqAutoReplayOutcome outcome = DlqAutoReplayOutcome.INTERRUPTED;
        int replayed = 0;
        try {
            // 시작할 때 있던 메시지까지만 처리해 방금 재처리한 메시지를 같은 실행에서 다시 잡지 않는다.
            long limit = Math.min(depth, properties.batchSize());
            outcome = DlqAutoReplayOutcome.COMPLETED;
            while (outcome == DlqAutoReplayOutcome.COMPLETED && replayed < limit) {
                outcome = newTransaction.execute(status -> replayHead(runId));
                if (outcome == DlqAutoReplayOutcome.COMPLETED) {
                    replayed++;
                }
            }
            if (outcome == DlqAutoReplayOutcome.EMPTY) {
                outcome = DlqAutoReplayOutcome.COMPLETED;
            }
        } catch (RuntimeException exception) {
            outcome = DlqAutoReplayOutcome.INTERRUPTED;
            log.warn("DLQ auto replay interrupted: {}", exception.getClass().getSimpleName());
        }
        if (outcome == DlqAutoReplayOutcome.INTERRUPTED) {
            health.unhealthy();
        }
        DlqAutoReplayOutcome result = outcome;
        newTransaction.executeWithoutResult(status -> repository.finishRun(runId, result));
        log.info("DLQ auto replay finished: runId={}, replayed={}, outcome={}",
            runId, replayed, result);
        return result;
    }

    /** 제어 행을 잠근 채 1건을 처리하므로 끄기 요청은 진행 중인 1건이 끝난 직후 적용된다. */
    private DlqAutoReplayOutcome replayHead(long runId) {
        if (repository.lockControl().stopped()) {
            return DlqAutoReplayOutcome.STOPPED;
        }
        List<DeadLetter> head = queue.peek(1);
        if (head.isEmpty()) {
            return DlqAutoReplayOutcome.EMPTY;
        }
        Decision decision = decide(head.getFirst());
        String key = decision.letter().key();
        if (!decision.allowed()) {
            repository.insertAttempt(runId, key, "BLOCKED", decision.reason());
            block(key, decision.reason());
            return DlqAutoReplayOutcome.BLOCKED;
        }

        long attemptId = newTransaction.execute(status -> repository.insertAttempt(
            runId, key, "STARTED", decision.reason()
        ));
        try {
            boolean replayed = replayService.replay(1).replayed() == 1;
            finishAttempt(attemptId, replayed ? "REPLAYED" : "NOT_FOUND");
            return replayed ? DlqAutoReplayOutcome.COMPLETED : DlqAutoReplayOutcome.EMPTY;
        } catch (RuntimeException exception) {
            log.warn("DLQ auto replay attempt failed: messageKey={}, error={}",
                key, exception.getClass().getSimpleName());
            finishAttempt(attemptId, "INTERRUPTED");
            return DlqAutoReplayOutcome.INTERRUPTED;
        }
    }

    private void finishAttempt(long attemptId, String outcome) {
        newTransaction.executeWithoutResult(
            status -> repository.finishAttempt(attemptId, outcome)
        );
    }

    private Decision decide(DeadLetter letter) {
        if (!letter.readable()) {
            return new Decision(letter, false, "eventId를 읽을 수 없는 메시지");
        }
        AttemptCount count = repository.countAttempts(letter.key());
        if (count.replays() >= properties.maxReplaysPerMessage()) {
            return new Decision(letter, false,
                "자동 재처리 " + count.replays() + "회 뒤 다시 DLQ로 돌아온 메시지");
        }
        if (count.interruptions() >= properties.maxInterruptionsPerMessage()) {
            return new Decision(letter, false,
                "재처리 도중 " + count.interruptions() + "회 끊긴 메시지");
        }
        return new Decision(letter, true,
            "브로커와 DB가 " + properties.healthyFor() + " 이상 정상, 자동 재처리 "
                + (count.replays() + 1) + "/" + properties.maxReplaysPerMessage() + "회째");
    }

    private void block(String messageKey, String reason) {
        repository.updateControl(true, reason + ": " + messageKey, SYSTEM);
        incidents.ingest(signal(
            true,
            "DLQ 자동 재처리를 멈췄습니다. " + reason + "입니다. 메시지: " + messageKey
                + ". 원인을 확인하고 수동으로 처리한 뒤 다시 켜세요.",
            OffsetDateTime.now(ZoneOffset.UTC),
            null
        ));
        log.warn("DLQ auto replay stopped itself: messageKey={}, reason={}", messageKey, reason);
    }

    private static IncidentSignal signal(
        boolean firing,
        String description,
        OffsetDateTime startedAt,
        OffsetDateTime endedAt
    ) {
        return new IncidentSignal(
            firing, FINGERPRINT, "WaitflowDlqAutoReplayStopped", "warning", "notification-dlq",
            "DLQ 자동 재처리 중단", description, startedAt, endedAt
        );
    }

    private record Decision(DeadLetter letter, boolean allowed, String reason) {
    }
}
