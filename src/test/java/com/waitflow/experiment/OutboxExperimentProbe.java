package com.waitflow.experiment;

import com.waitflow.notification.outbox.NotificationOutboxClaimService;
import com.waitflow.notification.outbox.NotificationOutboxResultService;
import com.waitflow.notification.service.VacancyNotificationDispatchResult;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.transaction.TransactionExecution;
import org.springframework.transaction.TransactionExecutionListener;

/**
 * 운영 코드를 바꾸지 않고 묶음마다 가져오기 트랜잭션, 트랜잭션 밖의 발행, 결과 기록
 * 트랜잭션의 시간을 기록한다. 가져온 이벤트가 없는 Poll은 세지 않는다.
 */
class OutboxExperimentProbe implements TransactionExecutionListener, BeanPostProcessor {

    private static final String CLAIM_TRANSACTION =
        NotificationOutboxClaimService.class.getName() + ".claimDue";
    private static final String RECORD_TRANSACTION =
        NotificationOutboxResultService.class.getName() + ".record";

    private final Class<?> dispatcherType;
    private final List<OpenBatch> batches = new CopyOnWriteArrayList<>();
    private final Map<String, Long> failures = new ConcurrentHashMap<>();
    private final ThreadLocal<OpenBatch> current = new ThreadLocal<>();

    OutboxExperimentProbe(Class<?> dispatcherType) {
        this.dispatcherType = dispatcherType;
    }

    void clear() {
        batches.clear();
        failures.clear();
    }

    List<PublishBatch> batches() {
        return batches.stream().map(OpenBatch::snapshot).toList();
    }

    /** 실패 사유별 메시지 수. */
    Map<String, Long> failures() {
        return Map.copyOf(failures);
    }

    @Override
    public void afterBegin(TransactionExecution transaction, Throwable beginFailure) {
        if (beginFailure != null) {
            return;
        }
        if (CLAIM_TRANSACTION.equals(transaction.getTransactionName())) {
            current.set(new OpenBatch());
        } else if (RECORD_TRANSACTION.equals(transaction.getTransactionName())
            && current.get() != null) {
            current.get().recordStartedNanos = System.nanoTime();
        }
    }

    @Override
    public void afterCommit(TransactionExecution transaction, Throwable commitFailure) {
        finish(transaction, commitFailure == null ? "COMMITTED" : "COMMIT_FAILED");
    }

    @Override
    public void afterRollback(TransactionExecution transaction, Throwable rollbackFailure) {
        finish(transaction, "ROLLED_BACK");
    }

    private void finish(TransactionExecution transaction, String outcome) {
        OpenBatch batch = current.get();
        if (batch == null) {
            return;
        }
        if (CLAIM_TRANSACTION.equals(transaction.getTransactionName())) {
            batch.claimHeldMs = elapsedMs(batch.claimStartedNanos);
        } else if (RECORD_TRANSACTION.equals(transaction.getTransactionName())) {
            batch.recordHeldMs = elapsedMs(batch.recordStartedNanos);
            batch.recordOutcome = outcome;
            current.remove();
        }
    }

    @Override
    public Object postProcessAfterInitialization(Object bean, String beanName) {
        if (!dispatcherType.isInstance(bean)) {
            return bean;
        }
        return Proxy.newProxyInstance(
            dispatcherType.getClassLoader(),
            new Class<?>[] {dispatcherType},
            (proxy, method, arguments) -> {
                OpenBatch batch = current.get();
                boolean measured = batch != null && "dispatchAll".equals(method.getName());
                long startedNanos = System.nanoTime();
                if (measured) {
                    batch.events = ((List<?>) arguments[0]).size();
                    batches.add(batch);
                }
                try {
                    Object returned = method.invoke(bean, arguments);
                    if (measured) {
                        batch.dispatchMs = elapsedMs(startedNanos);
                        countResults(batch, (List<?>) returned);
                    }
                    return returned;
                } catch (InvocationTargetException exception) {
                    throw exception.getCause();
                }
            }
        );
    }

    private void countResults(OpenBatch batch, List<?> results) {
        for (Object value : results) {
            VacancyNotificationDispatchResult result = (VacancyNotificationDispatchResult) value;
            switch (result.status()) {
                case CONFIRMED -> batch.confirmed++;
                case NOT_SENT -> batch.notSent++;
                case FAILED -> {
                    batch.failed++;
                    failures.merge(String.valueOf(result.error()), 1L, Long::sum);
                }
            }
        }
    }

    private static double elapsedMs(long startedNanos) {
        return (System.nanoTime() - startedNanos) / 1_000_000.0;
    }

    /** 끝나지 않은 단계의 시간은 {@code null}이다. */
    record PublishBatch(
        long startedAtEpochMs,
        int events,
        int confirmed,
        int failed,
        int notSent,
        Double claimHeldMs,
        Double dispatchMs,
        Double recordHeldMs,
        String recordOutcome
    ) {
    }

    private static final class OpenBatch {
        private final long startedAtEpochMs = System.currentTimeMillis();
        private final long claimStartedNanos = System.nanoTime();
        private volatile long recordStartedNanos;
        private volatile int events;
        private volatile int confirmed;
        private volatile int failed;
        private volatile int notSent;
        private volatile Double claimHeldMs;
        private volatile Double dispatchMs;
        private volatile Double recordHeldMs;
        private volatile String recordOutcome;

        private PublishBatch snapshot() {
            return new PublishBatch(
                startedAtEpochMs, events, confirmed, failed, notSent,
                claimHeldMs, dispatchMs, recordHeldMs, recordOutcome
            );
        }
    }
}
