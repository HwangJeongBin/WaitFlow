package com.waitflow.incident.ingest;

import com.waitflow.common.build.BuildVersion;
import com.waitflow.incident.config.ConditionalOnIncidentEnabled;
import com.waitflow.incident.config.IncidentDatabaseConfiguration;
import com.waitflow.incident.config.IncidentProperties;
import com.waitflow.incident.domain.Incident;
import com.waitflow.incident.domain.IncidentSignal;
import com.waitflow.incident.domain.IncidentStatus;
import com.waitflow.incident.domain.IncidentTaskType;
import com.waitflow.incident.repository.IncidentRepository;
import com.waitflow.incident.repository.IncidentTaskRepository;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Optional;
import java.util.function.BooleanSupplier;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 경보를 장애 기록으로 바꾸고 후속 작업을 같은 Transaction에 저장한다. 외부 호출은 하지 않으므로
 * GitHub, 알림 채널이나 AI가 멈춰도 경보 수신은 성공한다.
 */
@Service
@ConditionalOnIncidentEnabled
public class IncidentIngestService {

    private final IncidentRepository incidentRepository;
    private final IncidentTaskRepository taskRepository;
    private final BuildVersion buildVersion;
    private final Duration reopenWindow;
    private final boolean changesEnabled;

    public IncidentIngestService(
        IncidentRepository incidentRepository,
        IncidentTaskRepository taskRepository,
        BuildVersion buildVersion,
        IncidentProperties properties
    ) {
        this.incidentRepository = incidentRepository;
        this.taskRepository = taskRepository;
        this.buildVersion = buildVersion;
        this.reopenWindow = properties.reopenWindow();
        this.changesEnabled = properties.github().changesEnabled();
    }

    @Transactional(IncidentDatabaseConfiguration.TRANSACTION_MANAGER)
    public void ingest(IncidentSignal signal) {
        ingest(signal, () -> true);
    }

    /**
     * {@code notifyByTask}는 새 발생을 기록할 때 한 번 묻는다. false면 이미 직접 알린 것이므로 최초 알림
     * 작업을 완료 상태로 남기고, 예외를 던지면 기록 전체를 취소한다.
     */
    @Transactional(IncidentDatabaseConfiguration.TRANSACTION_MANAGER)
    public void ingest(IncidentSignal signal, BooleanSupplier notifyByTask) {
        incidentRepository.lockFingerprint(signal.fingerprint());
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.MICROS);
        Optional<Incident> latest = incidentRepository.findLatestByFingerprint(
            signal.fingerprint()
        );
        if (signal.firing()) {
            fire(signal, latest, now, notifyByTask);
        } else {
            latest.ifPresent(incident -> resolve(signal, incident, now));
        }
    }

    /**
     * 진행 중인 장애의 마지막 발생 시각을 늦춘다.
     *
     * @return 진행 중인 장애가 없으면 false
     */
    @Transactional(IncidentDatabaseConfiguration.TRANSACTION_MANAGER)
    public boolean extendIfOpen(String fingerprint, OffsetDateTime lastSeen) {
        Optional<Incident> open = lockOpen(fingerprint);
        open.ifPresent(incident -> incidentRepository.touch(incident.id(), lastSeen));
        return open.isPresent();
    }

    /** 잠근 뒤 다시 확인하므로 여러 서버가 함께 판단해도 복구 알림은 한 번만 등록된다. */
    @Transactional(IncidentDatabaseConfiguration.TRANSACTION_MANAGER)
    public void resolveIfQuiet(String fingerprint, OffsetDateTime quietSince) {
        lockOpen(fingerprint)
            .filter(incident -> !incident.lastReceivedAt().isAfter(quietSince))
            .ifPresent(incident -> resolve(
                incident, incident.lastReceivedAt(), incident.lastReceivedAt()
            ));
    }

    private Optional<Incident> lockOpen(String fingerprint) {
        incidentRepository.lockFingerprint(fingerprint);
        return incidentRepository.findLatestByFingerprint(fingerprint)
            .filter(incident -> incident.status() == IncidentStatus.OPEN);
    }

    private void fire(
        IncidentSignal signal,
        Optional<Incident> latest,
        OffsetDateTime now,
        BooleanSupplier notifyByTask
    ) {
        if (latest.isEmpty()) {
            open(signal, now, notifyByTask);
            return;
        }
        Incident incident = latest.get();
        if (incident.status() == IncidentStatus.OPEN) {
            incidentRepository.touch(incident.id(), now);
            return;
        }
        if (!signal.startedAt().isAfter(incident.startedAt())) {
            return; // 복구 처리 뒤 늦게 도착한 같은 발생 건의 중복 전송
        }
        if (signal.startedAt().isAfter(incident.resolvedAt().plus(reopenWindow))) {
            open(signal, now, notifyByTask);
            return;
        }
        incidentRepository.reopen(
            incident.id(), signal.startedAt(), now, buildVersion.gitSha().orElse(null)
        );
        int occurrence = incident.occurrence() + 1;
        enqueueNotice(
            incident.id(), IncidentTaskType.NOTIFY_REOPENED, occurrence, notifyByTask
        );
        taskRepository.enqueue(incident.id(), IncidentTaskType.COMMENT_REOPENED, occurrence);
    }

    private void open(
        IncidentSignal signal,
        OffsetDateTime now,
        BooleanSupplier notifyByTask
    ) {
        long incidentId = incidentRepository.insert(
            signal, now, buildVersion.gitSha().orElse(null)
        );
        enqueueNotice(incidentId, IncidentTaskType.NOTIFY_OPENED, 1, notifyByTask);
        taskRepository.enqueue(incidentId, IncidentTaskType.CREATE_ISSUE, 1);
        // 변경 수집은 어떻게 끝나든 분석을 이어서 등록한다.
        taskRepository.enqueue(
            incidentId,
            changesEnabled ? IncidentTaskType.COLLECT_CHANGES : IncidentTaskType.ANALYZE,
            1
        );
    }

    private void enqueueNotice(
        long incidentId,
        IncidentTaskType type,
        int occurrence,
        BooleanSupplier notifyByTask
    ) {
        if (notifyByTask.getAsBoolean()) {
            taskRepository.enqueue(incidentId, type, occurrence);
        } else {
            taskRepository.recordDone(incidentId, type, occurrence, "sent before registration");
        }
    }

    private void resolve(IncidentSignal signal, Incident incident, OffsetDateTime now) {
        if (
            incident.status() != IncidentStatus.OPEN
                || signal.startedAt().isBefore(incident.startedAt())
        ) {
            return;
        }
        OffsetDateTime resolvedAt = signal.endedAt() == null
            || signal.endedAt().isBefore(incident.startedAt()) ? now : signal.endedAt();
        resolve(incident, resolvedAt, now);
    }

    private void resolve(Incident incident, OffsetDateTime resolvedAt, OffsetDateTime receivedAt) {
        incidentRepository.resolve(incident.id(), resolvedAt, receivedAt);
        taskRepository.enqueue(
            incident.id(), IncidentTaskType.NOTIFY_RESOLVED, incident.occurrence()
        );
        taskRepository.enqueue(
            incident.id(), IncidentTaskType.COMMENT_RESOLVED, incident.occurrence()
        );
    }
}
