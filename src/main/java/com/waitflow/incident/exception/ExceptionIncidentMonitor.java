package com.waitflow.incident.exception;

import com.waitflow.common.error.ExceptionSignature;
import com.waitflow.common.error.UnhandledException;
import com.waitflow.common.error.UnhandledExceptionListener;
import com.waitflow.incident.config.ConditionalOnIncidentEnabled;
import com.waitflow.incident.config.IncidentProperties;
import com.waitflow.incident.domain.Incident;
import com.waitflow.incident.domain.IncidentSignal;
import com.waitflow.incident.ingest.IncidentIngestService;
import com.waitflow.incident.ingest.IncidentIntake;
import com.waitflow.incident.repository.IncidentRepository;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;

/**
 * 처리되지 않은 예외를 지문별 장애로 등록한다. 몰리는 예외는 메모리에서 마지막 발생 시각만 바꾸고,
 * Database 기록은 전용 Thread가 맡아 요청 Thread를 붙잡지 않는다.
 *
 * <p>예외에는 해제 신호가 없으므로 일정 시간 다시 나지 않으면 복구로 본다. 한 서버가 조용한 것만으로
 * 복구되지 않도록 마지막 발생 시각을 Database에 공유하고, 복구는 그 값으로만 판단한다.
 */
@Component
@ConditionalOnIncidentEnabled
public class ExceptionIncidentMonitor implements UnhandledExceptionListener, SmartLifecycle {

    static final String ALERT_NAME = "UnhandledException";
    static final int MAX_FINGERPRINTS = 50;

    private static final Logger log = LoggerFactory.getLogger(ExceptionIncidentMonitor.class);
    private static final String FINGERPRINT_PREFIX = "exception:";
    private static final String OVERFLOW = FINGERPRINT_PREFIX + "overflow";
    private static final Duration CHECK_INTERVAL = Duration.ofMillis(500);
    private static final Duration RETRY_DELAY = Duration.ofSeconds(2);

    private final IncidentIntake intake;
    private final IncidentIngestService ingestService;
    private final IncidentRepository incidentRepository;
    private final Duration quietPeriod;
    private final Duration shareInterval;
    private final Duration resolveInterval;
    private final Counter occurrences;
    private final Map<String, Active> active = new ConcurrentHashMap<>();
    private volatile Instant nextResolveAt = Instant.MAX;
    private ScheduledExecutorService executor;

    public ExceptionIncidentMonitor(
        IncidentIntake intake,
        IncidentIngestService ingestService,
        IncidentRepository incidentRepository,
        IncidentProperties properties,
        MeterRegistry meterRegistry
    ) {
        this.intake = intake;
        this.ingestService = ingestService;
        this.incidentRepository = incidentRepository;
        this.quietPeriod = properties.exceptions().quietPeriod();
        this.shareInterval = quietPeriod.dividedBy(4);
        this.resolveInterval = quietPeriod.dividedBy(20);
        this.occurrences = Counter.builder("waitflow.incident.exceptions")
            .description("Unhandled exceptions observed by the incident monitor")
            .register(meterRegistry);
    }

    @Override
    public void onUnhandledException(UnhandledException exception) {
        occurrences.increment();
        String fingerprint = FINGERPRINT_PREFIX + exception.signature().fingerprint();
        // 지문이 끝없이 늘어 알림이 쏟아지는 것을 막는다. 넘친 예외는 장애 하나로 묶는다.
        boolean overflow = active.size() >= MAX_FINGERPRINTS && !active.containsKey(fingerprint);
        active.compute(overflow ? OVERFLOW : fingerprint, (key, current) -> {
            if (current != null) {
                return current.seenAt(exception.occurredAt());
            }
            IncidentSignal signal = overflow
                ? overflowSignal(exception)
                : signal(key, exception);
            intake.expect(signal);
            return new Active(
                signal, exception.occurredAt(), false, Instant.EPOCH, Instant.EPOCH
            );
        });
    }

    private void checkAll() {
        active.keySet().forEach(fingerprint -> {
            try {
                check(fingerprint);
            } catch (RuntimeException exception) {
                log.warn("Exception incident update failed: {}",
                    exception.getClass().getSimpleName());
                active.computeIfPresent(fingerprint, (key, current) ->
                    current.retryAt(Instant.now().plus(RETRY_DELAY)));
            }
        });
        resolveQuiet();
    }

    private void check(String fingerprint) {
        Active current = active.get(fingerprint);
        Instant now = Instant.now();
        if (current == null || now.isBefore(current.nextAttemptAt())) {
            return;
        }
        if (!current.registered()) {
            intake.register(current.signal());
            markShared(fingerprint, current, now);
            return;
        }
        if (current.lastSeen().isAfter(current.sharedUntil())) {
            if (ingestService.extendIfOpen(fingerprint, toUtc(current.lastSeen()))) {
                markShared(fingerprint, current, now);
            } else {
                startAgain(fingerprint);
            }
            return;
        }
        if (!now.isBefore(current.lastSeen().plus(quietPeriod))) {
            active.remove(fingerprint, current);
        }
    }

    private void markShared(String fingerprint, Active shared, Instant now) {
        active.computeIfPresent(fingerprint, (key, latest) ->
            latest.sharedUntil(shared.lastSeen(), now.plus(shareInterval)));
    }

    /** 이미 복구 처리된 뒤에 다시 난 예외다. 마지막 발생 시각부터 새로 시작한 장애로 등록한다. */
    private void startAgain(String fingerprint) {
        active.computeIfPresent(fingerprint, (key, latest) -> {
            IncidentSignal previous = latest.signal();
            IncidentSignal signal = firing(
                fingerprint, previous.component(), previous.summary(), previous.description(),
                latest.lastSeen()
            );
            intake.expect(signal);
            return new Active(signal, latest.lastSeen(), false, Instant.EPOCH, Instant.EPOCH);
        });
    }

    /** 이 서버가 본 예외가 아니어도 처리하므로, 예외를 등록한 서버가 멈춰도 장애가 열린 채 남지 않는다. */
    private void resolveQuiet() {
        Instant now = Instant.now();
        if (now.isBefore(nextResolveAt)) {
            return;
        }
        try {
            OffsetDateTime quietSince = toUtc(now.minus(quietPeriod));
            incidentRepository.findOpenFingerprints(ALERT_NAME, quietSince)
                .forEach(fingerprint -> ingestService.resolveIfQuiet(fingerprint, quietSince));
            nextResolveAt = now.plus(resolveInterval);
        } catch (RuntimeException exception) {
            log.warn("Quiet exception incidents could not be resolved: {}",
                exception.getClass().getSimpleName());
            // Database가 멈춘 동안 다른 서버가 공유하지 못한 발생 시각이 먼저 들어오게 기다린다.
            nextResolveAt = Instant.now().plus(quietPeriod.dividedBy(2));
        }
    }

    private static IncidentSignal signal(String fingerprint, UnhandledException exception) {
        ExceptionSignature signature = exception.signature();
        String summary = signature.databaseConnection()
            ? "데이터베이스 연결을 얻지 못했습니다."
            : "처리되지 않은 예외 %s (%s)".formatted(
                signature.simpleType(), shortLocation(signature.location())
            );
        String description = "예외 종류: %s / 위치: %s / 요청: %s / requestId: %s".formatted(
            signature.type(),
            signature.location().isEmpty()
                ? "확인 불가" : signature.location() + ":" + signature.line(),
            exception.operation(),
            exception.requestId() == null ? "없음" : exception.requestId()
        );
        return firing(
            fingerprint, signature.databaseConnection() ? "database" : "application",
            summary, description, exception.occurredAt()
        );
    }

    private static IncidentSignal overflowSignal(UnhandledException exception) {
        return firing(
            OVERFLOW, "application",
            "서로 다른 예외가 %d종을 넘었습니다.".formatted(MAX_FINGERPRINTS),
            "이후 새로 나타난 종류는 이 장애 하나로 묶습니다.",
            exception.occurredAt()
        );
    }

    private static IncidentSignal firing(
        String fingerprint, String component, String summary, String description, Instant startedAt
    ) {
        return new IncidentSignal(
            true, fingerprint, ALERT_NAME, "critical", component,
            limit(summary, 500), limit(description, 2000), toUtc(startedAt), null
        );
    }

    private static String shortLocation(String location) {
        int method = location.lastIndexOf('.');
        return location.substring(location.lastIndexOf('.', method - 1) + 1);
    }

    private static String limit(String value, int maxLength) {
        return value.length() <= maxLength ? value : value.substring(0, maxLength);
    }

    /** PostgreSQL의 정밀도에 맞춰야 재시작 뒤에도 같은 발생 건으로 비교된다. */
    private static OffsetDateTime toUtc(Instant value) {
        return value.truncatedTo(ChronoUnit.MICROS).atOffset(ZoneOffset.UTC);
    }

    /** 진행 중인 장애의 예외가 Database 장애 중에 다시 나도 새 장애로 알리지 않도록 이어받는다. */
    private void adoptOpenIncidents() {
        Instant now = Instant.now();
        try {
            for (Incident incident : incidentRepository.findOpen()) {
                if (ALERT_NAME.equals(incident.alertName())) {
                    active.put(incident.fingerprint(), new Active(
                        new IncidentSignal(
                            true, incident.fingerprint(), incident.alertName(),
                            incident.severity(), incident.component(), incident.summary(),
                            incident.description(), incident.startedAt(), null
                        ),
                        now, true, now, Instant.EPOCH
                    ));
                }
            }
        } catch (RuntimeException exception) {
            log.warn("Open exception incidents could not be loaded: {}",
                exception.getClass().getSimpleName());
        }
    }

    @Override
    public synchronized void start() {
        if (executor != null) {
            return;
        }
        adoptOpenIncidents();
        // 모든 서버가 멈췄던 동안은 예외를 보지 못했으므로, 시작한 뒤로 조용한 시간을 새로 잰다.
        nextResolveAt = Instant.now().plus(quietPeriod);
        executor = Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform().name("incident-exception").daemon().factory()
        );
        long interval = CHECK_INTERVAL.toMillis();
        executor.scheduleWithFixedDelay(
            this::checkAll, interval, interval, TimeUnit.MILLISECONDS
        );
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

    /** 요청을 받기 전에 시작한다. */
    @Override
    public int getPhase() {
        return 0;
    }

    /**
     * @param sharedUntil 이 시각까지의 발생은 Database에 기록했다
     */
    private record Active(
        IncidentSignal signal,
        Instant lastSeen,
        boolean registered,
        Instant sharedUntil,
        Instant nextAttemptAt
    ) {

        Active seenAt(Instant at) {
            return at.isAfter(lastSeen)
                ? new Active(signal, at, registered, sharedUntil, nextAttemptAt) : this;
        }

        Active sharedUntil(Instant until, Instant nextAt) {
            return new Active(signal, lastSeen, true, until, nextAt);
        }

        Active retryAt(Instant at) {
            return new Active(signal, lastSeen, registered, sharedUntil, at);
        }
    }
}
