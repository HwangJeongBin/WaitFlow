package com.waitflow.incident.dlqreplay;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * @param healthyFor 브로커와 DB가 이 시간 동안 계속 정상이어야 실행한다.
 * @param maxReplaysPerMessage 메시지 1건을 자동으로 재처리하는 최대 횟수
 * @param maxInterruptionsPerMessage 브로커 단절로 결과를 모르는 시도의 최대 횟수
 */
@ConfigurationProperties("waitflow.incident.dlq-auto-replay")
public record DlqAutoReplayProperties(
    @DefaultValue("RECORD") Mode mode,
    @DefaultValue("true") boolean schedulingEnabled,
    @DefaultValue("30s") Duration pollInterval,
    @DefaultValue("5m") Duration healthyFor,
    @DefaultValue("10") int batchSize,
    @DefaultValue("1") int maxReplaysPerMessage,
    @DefaultValue("3") int maxInterruptionsPerMessage
) {

    public enum Mode {
        /** 재처리하지 않고 대상만 기록한다. */
        RECORD,
        REPLAY
    }

    public DlqAutoReplayProperties {
        if (pollInterval.toMillis() <= 0 || healthyFor.isNegative()) {
            throw new IllegalArgumentException("DLQ auto replay intervals must be positive");
        }
        if (batchSize <= 0 || maxReplaysPerMessage <= 0 || maxInterruptionsPerMessage <= 0) {
            throw new IllegalArgumentException("DLQ auto replay limits must be positive");
        }
    }
}
