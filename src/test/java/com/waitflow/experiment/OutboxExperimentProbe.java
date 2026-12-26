package com.waitflow.experiment;

import com.waitflow.notification.outbox.NotificationOutboxPublisher;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.transaction.TransactionExecution;
import org.springframework.transaction.TransactionExecutionListener;

/**
 * 운영 코드를 바꾸지 않고 발행 트랜잭션의 시작~종료 시간과 dispatch 호출 결과를 기록한다.
 */
class OutboxExperimentProbe implements TransactionExecutionListener, BeanPostProcessor {

    private static final String PUBLISH_TRANSACTION =
        NotificationOutboxPublisher.class.getName() + ".publishPending";

    private final Class<?> dispatcherType;
    private final List<PublishTransaction> transactions = new CopyOnWriteArrayList<>();
    private final List<DispatchCall> dispatches = new CopyOnWriteArrayList<>();
    private final ThreadLocal<OpenTransaction> open = new ThreadLocal<>();

    OutboxExperimentProbe(Class<?> dispatcherType) {
        this.dispatcherType = dispatcherType;
    }

    void clear() {
        transactions.clear();
        dispatches.clear();
    }

    /** 이벤트를 1건 이상 처리한 발행 트랜잭션만 반환한다. */
    List<PublishTransaction> transactions() {
        return new ArrayList<>(transactions);
    }

    List<DispatchCall> dispatches() {
        return new ArrayList<>(dispatches);
    }

    @Override
    public void afterBegin(TransactionExecution transaction, Throwable beginFailure) {
        if (beginFailure == null
            && PUBLISH_TRANSACTION.equals(transaction.getTransactionName())) {
            open.set(new OpenTransaction(System.currentTimeMillis(), System.nanoTime()));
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
        OpenTransaction current = open.get();
        if (current == null
            || !PUBLISH_TRANSACTION.equals(transaction.getTransactionName())) {
            return;
        }
        open.remove();
        if (current.events > 0) {
            transactions.add(new PublishTransaction(
                current.startedAtEpochMs,
                elapsedMs(current.startedNanos),
                current.events,
                current.failures,
                outcome
            ));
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
                if (method.getDeclaringClass() == Object.class) {
                    return method.invoke(bean, arguments);
                }
                long startedAt = System.currentTimeMillis();
                long startedNanos = System.nanoTime();
                String failure = null;
                try {
                    return method.invoke(bean, arguments);
                } catch (InvocationTargetException exception) {
                    Throwable cause = exception.getCause();
                    failure = cause.getClass().getSimpleName() + ": " + cause.getMessage();
                    throw cause;
                } finally {
                    dispatches.add(new DispatchCall(
                        startedAt, elapsedMs(startedNanos), failure
                    ));
                    OpenTransaction current = open.get();
                    if (current != null) {
                        current.events++;
                        if (failure != null) {
                            current.failures++;
                        }
                    }
                }
            }
        );
    }

    private static double elapsedMs(long startedNanos) {
        return (System.nanoTime() - startedNanos) / 1_000_000.0;
    }

    record PublishTransaction(
        long startedAtEpochMs, double heldMs, int events, int failures, String outcome
    ) {
    }

    record DispatchCall(long startedAtEpochMs, double elapsedMs, String failure) {
    }

    private static final class OpenTransaction {
        private final long startedAtEpochMs;
        private final long startedNanos;
        private int events;
        private int failures;

        private OpenTransaction(long startedAtEpochMs, long startedNanos) {
            this.startedAtEpochMs = startedAtEpochMs;
            this.startedNanos = startedNanos;
        }
    }
}
