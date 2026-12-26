package com.waitflow.incident.ingest;

import com.waitflow.incident.config.ConditionalOnIncidentEnabled;
import com.waitflow.incident.config.IncidentProperties;
import com.waitflow.incident.domain.IncidentSignal;
import com.waitflow.incident.external.IncidentNotifier;
import com.waitflow.incident.repository.IncidentRepository;
import com.waitflow.incident.task.IncidentText;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;

/**
 * 장애 신호를 기록하고, 제때 기록하지 못하면 최초 알림을 Database 없이 직접 보낸다. 알림 작업도 앱의
 * Connection Pool을 쓰므로 Pool이 고갈되면 기록과 알림이 함께 멈추기 때문이다.
 *
 * <p>한 발생 건의 최초 알림은 알림 작업과 직접 전송 중 먼저 맡은 쪽만 보낸다. 이 판단은 메모리에 있어서,
 * 직접 알린 뒤 기록하기 전에 앱이 재시작되면 한 번 더 갈 수 있다.
 */
@Component
@ConditionalOnIncidentEnabled
public class IncidentIntake implements SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(IncidentIntake.class);
    private static final Duration CHECK_INTERVAL = Duration.ofMillis(500);
    private static final Duration DIRECT_RETRY_DELAY = Duration.ofSeconds(5);
    private static final int MAX_NOTICES = 1_000;

    private final IncidentIngestService ingestService;
    private final IncidentRepository incidentRepository;
    private final IncidentNotifier notifier;
    private final IncidentProperties.Notify properties;
    private final Map<Key, Notice> notices = new LinkedHashMap<>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<Key, Notice> eldest) {
            return size() > MAX_NOTICES;
        }
    };
    private ScheduledExecutorService executor;

    public IncidentIntake(
        IncidentIngestService ingestService,
        IncidentRepository incidentRepository,
        IncidentNotifier notifier,
        IncidentProperties properties
    ) {
        this.ingestService = ingestService;
        this.incidentRepository = incidentRepository;
        this.notifier = notifier;
        this.properties = properties.notification();
    }

    /** 기록에 실패하면 예외를 그대로 던진다. 호출자는 같은 신호로 다시 시도해야 한다. */
    public void register(IncidentSignal signal) {
        if (signal.firing()) {
            registerFiring(signal);
            return;
        }
        // 발생을 기록하지 못한 채 끝난 장애도 기록과 복구 알림을 남긴다.
        Notice notice = find(Key.of(signal));
        if (notice != null && !notice.isRegistered()) {
            registerFiring(notice.signal);
        }
        ingestService.ingest(signal);
    }

    /** 기록을 시작하기 전에 직접 알림의 대기 시간을 먼저 잰다. Database를 쓰지 않는다. */
    public void expect(IncidentSignal signal) {
        notice(signal);
    }

    private void registerFiring(IncidentSignal signal) {
        Notice notice = notice(signal);
        Claim claim = new Claim(notice);
        try {
            ingestService.ingest(signal, claim::acquire);
        } catch (RuntimeException | Error exception) {
            claim.release();
            throw exception;
        }
        notice.registered();
    }

    private Notice notice(IncidentSignal signal) {
        synchronized (notices) {
            return notices.computeIfAbsent(Key.of(signal), key ->
                new Notice(signal, properties.directAfter()));
        }
    }

    private Notice find(Key key) {
        synchronized (notices) {
            return notices.get(key);
        }
    }

    private void sendDirectNotices() {
        List<Notice> candidates;
        synchronized (notices) {
            candidates = List.copyOf(notices.values());
        }
        for (Notice notice : candidates) {
            if (!notice.beginDirect()) {
                continue;
            }
            boolean sent = false;
            try {
                notifier.send(
                    "direct-" + notice.signal.fingerprint() + "-" + notice.signal.startedAt(),
                    IncidentText.directNotification(notice.signal)
                );
                sent = true;
            } catch (RuntimeException exception) {
                log.warn("Direct incident notification failed: {}", exception.getMessage());
            } finally {
                notice.finishDirect(sent);
            }
        }
    }

    /** 이미 알린 장애의 반복 신호가 Database 장애 중에 와도 다시 알리지 않도록 진행 중인 장애를 기억한다. */
    private void rememberOpenIncidents() {
        try {
            incidentRepository.findOpen().forEach(incident -> notice(new IncidentSignal(
                true, incident.fingerprint(), incident.alertName(), incident.severity(),
                incident.component(), incident.summary(), incident.description(),
                incident.startedAt(), null
            )).registered());
        } catch (RuntimeException exception) {
            log.warn("Open incidents could not be loaded: {}",
                exception.getClass().getSimpleName());
        }
    }

    @Override
    public synchronized void start() {
        if (executor != null) {
            return;
        }
        rememberOpenIncidents();
        executor = Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform().name("incident-direct-notice").daemon().factory()
        );
        if (properties.enabled()) {
            long interval = CHECK_INTERVAL.toMillis();
            executor.scheduleWithFixedDelay(
                this::sendDirectNotices, interval, interval, TimeUnit.MILLISECONDS
            );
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

    /** 요청을 받기 전에 진행 중인 장애를 불러온다. */
    @Override
    public int getPhase() {
        return 0;
    }

    private record Key(String fingerprint, Instant startedAt) {

        static Key of(IncidentSignal signal) {
            return new Key(signal.fingerprint(), signal.startedAt().toInstant());
        }
    }

    private enum State { WAITING, CLAIMED_BY_TASK, SENDING, SENT, REGISTERED }

    private static final class Notice {

        private final IncidentSignal signal;
        private long directAt;
        private State state = State.WAITING;

        private Notice(IncidentSignal signal, Duration directAfter) {
            this.signal = signal;
            this.directAt = System.nanoTime() + directAfter.toNanos();
        }

        synchronized boolean beginDirect() {
            if (state != State.WAITING || System.nanoTime() - directAt < 0) {
                return false;
            }
            state = State.SENDING;
            return true;
        }

        synchronized void finishDirect(boolean sent) {
            if (state != State.SENDING) {
                return; // 전송하는 사이 이미 알린 장애로 확인됐다.
            }
            state = sent ? State.SENT : State.WAITING;
            directAt = System.nanoTime() + DIRECT_RETRY_DELAY.toNanos();
        }

        synchronized boolean claimForTask() {
            if (state == State.SENDING) {
                // 결과를 알 때까지 기록을 미뤄야 알림이 빠지거나 겹치지 않는다. 호출자가 다시 시도한다.
                throw new IllegalStateException("direct incident notification is in progress");
            }
            if (state == State.SENT) {
                return false;
            }
            state = State.CLAIMED_BY_TASK;
            return true;
        }

        synchronized void releaseTaskClaim() {
            if (state == State.CLAIMED_BY_TASK) {
                state = State.WAITING;
            }
        }

        /** 이후의 반복 신호는 Database를 쓸 수 없어도 직접 알리지 않는다. */
        synchronized void registered() {
            state = State.REGISTERED;
        }

        synchronized boolean isRegistered() {
            return state == State.REGISTERED;
        }
    }

    /** 같은 신호를 동시에 등록할 때 다른 시도가 맡은 알림을 풀지 않도록 시도마다 따로 둔다. */
    private static final class Claim {

        private final Notice notice;
        private boolean acquired;

        private Claim(Notice notice) {
            this.notice = notice;
        }

        boolean acquire() {
            acquired = notice.claimForTask();
            return acquired;
        }

        void release() {
            if (acquired) {
                notice.releaseTaskClaim();
            }
        }
    }
}
