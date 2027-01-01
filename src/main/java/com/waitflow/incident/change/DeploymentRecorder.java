package com.waitflow.incident.change;

import com.waitflow.common.build.BuildVersion;
import com.waitflow.incident.config.ConditionalOnIncidentEnabled;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/** 준비가 끝난 시각과 실행 중인 버전을 배포 기록으로 남긴다. 같은 버전은 먼저 준비된 서버만 남긴다. */
@Component
@ConditionalOnIncidentEnabled
public class DeploymentRecorder {

    private static final Logger log = LoggerFactory.getLogger(DeploymentRecorder.class);

    private final DeploymentRepository repository;
    private final BuildVersion buildVersion;
    private volatile OffsetDateTime readyAt;
    private volatile boolean recorded;

    public DeploymentRecorder(DeploymentRepository repository, BuildVersion buildVersion) {
        this.repository = repository;
        this.buildVersion = buildVersion;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void onReady() {
        readyAt = OffsetDateTime.now(ZoneOffset.UTC);
        try {
            ensureRecorded();
        } catch (RuntimeException exception) {
            // 기록하지 못해도 서비스는 시작한다. 원인 후보를 모을 때 다시 시도한다.
            log.warn("Deployment was not recorded: {}", exception.getClass().getSimpleName());
        }
    }

    public synchronized void ensureRecorded() {
        if (recorded || readyAt == null) {
            return;
        }
        repository.record(buildVersion.gitSha().orElse(null), readyAt);
        recorded = true;
    }
}
