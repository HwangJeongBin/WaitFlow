package com.waitflow.incident.dlqreplay;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;

/** 브로커가 응답하지 않아도 공용 Scheduler가 멈추지 않도록 전용 Thread에서 실행한다. */
@Component
@ConditionalOnDlqAutoReplay
public class DlqAutoReplayRunner implements SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(DlqAutoReplayRunner.class);

    private final DlqAutoReplayService service;
    private final DlqAutoReplayProperties properties;
    private ScheduledExecutorService executor;

    public DlqAutoReplayRunner(
        DlqAutoReplayService service,
        DlqAutoReplayProperties properties
    ) {
        this.service = service;
        this.properties = properties;
    }

    @Override
    public synchronized void start() {
        if (executor != null) {
            return;
        }
        executor = Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform().name("dlq-auto-replay").daemon().factory()
        );
        long delay = properties.pollInterval().toMillis();
        executor.scheduleWithFixedDelay(this::run, delay, delay, TimeUnit.MILLISECONDS);
    }

    private void run() {
        try {
            service.runOnce();
        } catch (RuntimeException exception) {
            // 여기서 예외가 나가면 이후 실행이 모두 취소된다.
            log.warn("DLQ auto replay polling failed: {}", exception.getClass().getSimpleName());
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
        return properties.schedulingEnabled();
    }
}
