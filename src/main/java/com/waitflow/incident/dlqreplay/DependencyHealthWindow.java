package com.waitflow.incident.dlqreplay;

import java.time.Duration;
import java.time.Instant;
import java.util.function.Supplier;

/** 브로커와 DB가 언제부터 끊김 없이 정상이었는지 기억한다. 재시작하면 처음부터 다시 센다. */
class DependencyHealthWindow {

    private final Duration required;
    private final Duration maxGap;
    private final Supplier<Instant> clock;
    private Instant healthySince;
    private Instant lastHealthyAt;

    /** @param maxGap 확인 간격이 이보다 벌어지면 그 사이를 정상으로 보지 않는다. */
    DependencyHealthWindow(Duration required, Duration maxGap, Supplier<Instant> clock) {
        this.required = required;
        this.maxGap = maxGap;
        this.clock = clock;
    }

    synchronized void healthy() {
        Instant now = clock.get();
        if (healthySince == null || now.isAfter(lastHealthyAt.plus(maxGap))) {
            healthySince = now;
        }
        lastHealthyAt = now;
    }

    synchronized void unhealthy() {
        healthySince = null;
        lastHealthyAt = null;
    }

    /** 필요한 시간을 채웠으면 정상이 시작된 시각을, 아니면 {@code null}을 반환한다. */
    synchronized Instant satisfiedSince() {
        if (healthySince == null || clock.get().isBefore(healthySince.plus(required))) {
            return null;
        }
        return healthySince;
    }
}
