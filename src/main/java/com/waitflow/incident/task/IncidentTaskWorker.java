package com.waitflow.incident.task;

import com.waitflow.incident.config.ConditionalOnIncidentEnabled;
import com.waitflow.incident.config.IncidentDatabaseConfiguration;
import com.waitflow.incident.config.IncidentProperties;
import com.waitflow.incident.domain.ClaimedIncidentTask;
import com.waitflow.incident.domain.IncidentTaskStatus;
import com.waitflow.incident.domain.IncidentTaskType;
import com.waitflow.incident.repository.IncidentTaskRepository;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.util.Collection;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Component
@ConditionalOnIncidentEnabled
public class IncidentTaskWorker {

    private static final int MAX_COLLECT_ATTEMPTS = 3;
    private static final Logger log = LoggerFactory.getLogger(IncidentTaskWorker.class);

    private final IncidentTaskRepository taskRepository;
    private final IncidentTaskHandler handler;
    private final IncidentProperties properties;
    private final MeterRegistry meterRegistry;
    private final TransactionTemplate transactionTemplate;

    public IncidentTaskWorker(
        IncidentTaskRepository taskRepository,
        IncidentTaskHandler handler,
        IncidentProperties properties,
        MeterRegistry meterRegistry,
        @Qualifier(IncidentDatabaseConfiguration.TRANSACTION_MANAGER)
        PlatformTransactionManager transactionManager
    ) {
        this.taskRepository = taskRepository;
        this.handler = handler;
        this.properties = properties;
        this.meterRegistry = meterRegistry;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    /** 작업 1건을 처리한다. 처리할 작업이 없으면 false를 반환한다. */
    public boolean runOne(Collection<IncidentTaskType> types) {
        Optional<ClaimedIncidentTask> claimed = taskRepository.claimNext(
            types, properties.worker().leaseDuration()
        );
        claimed.ifPresent(this::process);
        return claimed.isPresent();
    }

    private void process(ClaimedIncidentTask task) {
        if (task.attempts() > maxAttempts(task)) {
            // 처리 도중 프로세스가 반복해서 종료된 작업
            fail(task, "attempts exhausted without a recorded result");
            return;
        }
        try {
            switch (handler.handle(task)) {
                case IncidentTaskOutcome.Done ignored ->
                    finish(task, IncidentTaskStatus.DONE, null, true);
                case IncidentTaskOutcome.Skipped skipped ->
                    finish(
                        task, IncidentTaskStatus.SKIPPED, skipped.reason(), skipped.reportOnIssue()
                    );
                case IncidentTaskOutcome.Waiting waiting ->
                    taskRepository.retryLater(task, waiting.delay(), false, waiting.reason());
            }
        } catch (IncidentTaskException exception) {
            if (exception.isRetryable() && task.attempts() < maxAttempts(task)) {
                Duration delay = exception.getRetryAfter() == null
                    ? backoff(task.attempts())
                    : exception.getRetryAfter();
                taskRepository.retryLater(task, delay, true, exception.getMessage());
                count(task, "retry");
            } else {
                fail(task, exception.getMessage());
            }
        } catch (RuntimeException exception) {
            log.error("Incident task failed unexpectedly: id={}, type={}",
                task.id(), task.type(), exception);
            if (task.attempts() < maxAttempts(task)) {
                taskRepository.retryLater(
                    task, backoff(task.attempts()), true, exception.getClass().getSimpleName()
                );
                count(task, "retry");
            } else {
                fail(task, exception.getClass().getSimpleName());
            }
        }
    }

    private void finish(
        ClaimedIncidentTask task,
        IncidentTaskStatus status,
        String detail,
        boolean reportOnIssue
    ) {
        transactionTemplate.executeWithoutResult(transaction -> {
            boolean owned = taskRepository.finish(task, status, detail);
            // 성공, 최종 실패, 호출 한도 초과를 모두 Issue에 남긴다. AI를 꺼 두었으면 남기지 않는다.
            if (owned && task.type() == IncidentTaskType.ANALYZE && reportOnIssue) {
                taskRepository.enqueue(
                    task.incidentId(), IncidentTaskType.COMMENT_ANALYSIS, task.occurrence()
                );
            }
            // 변경을 모으지 못해도 분석은 진행한다.
            if (owned && task.type() == IncidentTaskType.COLLECT_CHANGES) {
                taskRepository.enqueue(
                    task.incidentId(), IncidentTaskType.ANALYZE, task.occurrence()
                );
            }
        });
        count(task, status.name().toLowerCase());
    }

    private void fail(ClaimedIncidentTask task, String reason) {
        log.warn("Incident task gave up: id={}, type={}, reason={}",
            task.id(), task.type(), reason);
        finish(task, IncidentTaskStatus.FAILED, reason, true);
    }

    private int maxAttempts(ClaimedIncidentTask task) {
        return switch (task.type()) {
            case ANALYZE -> properties.ai().maxAttempts();
            case COLLECT_CHANGES ->
                Math.min(MAX_COLLECT_ATTEMPTS, properties.worker().maxAttempts());
            default -> properties.worker().maxAttempts();
        };
    }

    private Duration backoff(int attempts) {
        Duration delay = properties.worker().retryBaseDelay()
            .multipliedBy(1L << Math.min(attempts - 1, 20));
        Duration max = properties.worker().retryMaxDelay();
        return delay.compareTo(max) > 0 ? max : delay;
    }

    private void count(ClaimedIncidentTask task, String outcome) {
        meterRegistry.counter(
            "waitflow.incident.tasks",
            "type", task.type().name().toLowerCase(),
            "outcome", outcome
        ).increment();
    }
}
