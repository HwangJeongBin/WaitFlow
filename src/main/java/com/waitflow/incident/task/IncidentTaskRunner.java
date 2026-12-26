package com.waitflow.incident.task;

import com.waitflow.incident.config.ConditionalOnIncidentEnabled;
import com.waitflow.incident.config.IncidentProperties;
import com.waitflow.incident.domain.IncidentTaskType;
import java.util.EnumSet;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;

/**
 * Outbox와 Delivery가 쓰는 공용 Scheduler를 점유하지 않도록 전용 Thread에서 실행한다. 오래 걸리는
 * 변경 수집과 AI 분석이 알림과 Issue 생성을 막지 않도록 Thread를 둘로 나눈다.
 */
@Component
@ConditionalOnIncidentEnabled
public class IncidentTaskRunner implements SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(IncidentTaskRunner.class);
    private static final Set<IncidentTaskType> ANALYSIS = EnumSet.of(
        IncidentTaskType.COLLECT_CHANGES, IncidentTaskType.ANALYZE
    );
    private static final Set<IncidentTaskType> DELIVERY =
        EnumSet.complementOf(EnumSet.copyOf(ANALYSIS));

    private final IncidentTaskWorker worker;
    private final IncidentProperties properties;
    private ScheduledExecutorService executor;

    public IncidentTaskRunner(IncidentTaskWorker worker, IncidentProperties properties) {
        this.worker = worker;
        this.properties = properties;
    }

    @Override
    public synchronized void start() {
        if (executor != null) {
            return;
        }
        executor = Executors.newScheduledThreadPool(
            2, Thread.ofPlatform().name("incident-", 0).daemon().factory()
        );
        schedule(DELIVERY);
        schedule(ANALYSIS);
    }

    private void schedule(Set<IncidentTaskType> types) {
        long delay = properties.worker().pollInterval().toMillis();
        executor.scheduleWithFixedDelay(
            () -> drain(types), delay, delay, TimeUnit.MILLISECONDS
        );
    }

    private void drain(Set<IncidentTaskType> types) {
        try {
            while (!Thread.currentThread().isInterrupted() && worker.runOne(types)) {
                // 밀린 작업을 이어서 처리한다.
            }
        } catch (RuntimeException exception) {
            // 여기서 예외가 나가면 이후 실행이 모두 취소된다. 점유한 작업은 lease 만료 후 재시도된다.
            log.warn("Incident task polling failed: {}", exception.getClass().getSimpleName());
        }
    }

    @Override
    public synchronized void stop() {
        if (executor != null) {
            executor.shutdownNow();
            executor = null;
        }
    }

    @Override
    public synchronized boolean isRunning() {
        return executor != null;
    }

    @Override
    public boolean isAutoStartup() {
        return properties.worker().enabled();
    }
}
