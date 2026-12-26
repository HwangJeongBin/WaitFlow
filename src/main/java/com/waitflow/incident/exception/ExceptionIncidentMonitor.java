package com.waitflow.incident.exception;

import com.waitflow.common.error.ExceptionSignature;
import com.waitflow.common.error.UnhandledException;
import com.waitflow.common.error.UnhandledExceptionListener;
import com.waitflow.incident.config.ConditionalOnIncidentEnabled;
import com.waitflow.incident.config.IncidentProperties;
import com.waitflow.incident.domain.Incident;
import com.waitflow.incident.domain.IncidentSignal;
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
 * <p>예외에는 해제 신호가 없으므로 일정 시간 다시 나지 않으면 복구로 본다. 발생 여부를 인스턴스마다 따로
 * 세므로 여러 대로 늘리면 한 대가 조용한 것만으로 복구 처리될 수 있다.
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
    private final IncidentRepository incidentRepository;
    private final Duration quietPeriod;
    private final Counter occurrences;
    private final Map<String, Active> active = new ConcurrentHashMap<>();
    private ScheduledExecutorService executor;

    public ExceptionIncidentMonitor(
        IncidentIntake intake,
        IncidentRepository incidentRepository,
        IncidentProperties properties,
        MeterRegistry meterRegistry
    ) {
        this.intake = intake;
        this.incidentRepository = incidentRepository;
        this.quietPeriod = properties.exceptions().quietPeriod();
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
            return new Active(signal, exception.occurredAt(), false, Instant.EPOCH);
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
    }

    private void check(String fingerprint) {
        Active current = active.get(fingerprint);
        Instant now = Instant.now();
        if (current == null || now.isBefore(current.nextAttemptAt())) {
            return;
        }
        if (!current.registered()) {
            intake.register(current.signal());
            active.computeIfPresent(fingerprint, (key, latest) -> latest.asRegistered());
            return;
        }
        if (now.isBefore(current.lastSeen().plus(quietPeriod))
            || !active.remove(fingerprint, current)) {
            return;
        }
        try {
            intake.register(resolved(current));
        } catch (RuntimeException exception) {
            // 그사이 다시 났으면 끊기지 않은 같은 장애로 이어 간다.
            active.merge(fingerprint, current, (newer, old) -> old.seenAt(newer.lastSeen()));
            throw exception;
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

    private static IncidentSignal resolved(Active active) {
        IncidentSignal signal = active.signal();
        return new IncidentSignal(
            false, signal.fingerprint(), signal.alertName(), signal.severity(),
            signal.component(), signal.summary(), signal.description(),
            signal.startedAt(), toUtc(active.lastSeen())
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

    /** 재시작 전에 등록한 예외 장애도 조용해지면 복구 처리되도록 이어받는다. */
    private void adoptOpenIncidents() {
        try {
            for (Incident incident : incidentRepository.findOpen()) {
                if (ALERT_NAME.equals(incident.alertName())) {
                    active.put(incident.fingerprint(), new Active(
                        new IncidentSignal(
                            true, incident.fingerprint(), incident.alertName(),
                            incident.severity(), incident.component(), incident.summary(),
                            incident.description(), incident.startedAt(), null
                        ),
                        Instant.now(), true, Instant.EPOCH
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

    private record Active(
        IncidentSignal signal, Instant lastSeen, boolean registered, Instant nextAttemptAt
    ) {

        Active seenAt(Instant at) {
            return at.isAfter(lastSeen)
                ? new Active(signal, at, registered, nextAttemptAt) : this;
        }

        Active asRegistered() {
            return new Active(signal, lastSeen, true, Instant.EPOCH);
        }

        Active retryAt(Instant at) {
            return new Active(signal, lastSeen, registered, at);
        }
    }
}
