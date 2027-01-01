package com.waitflow.common.metrics;

import com.waitflow.common.exception.ErrorCode;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.concurrent.TimeUnit;
import org.springframework.stereotype.Component;

@Component
public class WaitflowMetrics {

    private static final String NONE = "none";

    private final MeterRegistry meterRegistry;

    public WaitflowMetrics(MeterRegistry meterRegistry) {
        this.meterRegistry = meterRegistry;
    }

    public void recordReservationCreation(String outcome) {
        meterRegistry.counter(
            "waitflow.reservation.creation",
            "outcome", outcome,
            "reason", NONE
        ).increment();
    }

    public void recordReservationRejection(ErrorCode errorCode) {
        meterRegistry.counter(
            "waitflow.reservation.creation",
            "outcome", "rejected",
            "reason", errorCode.name().toLowerCase()
        ).increment();
    }

    public void recordReservationFailure() {
        meterRegistry.counter(
            "waitflow.reservation.creation",
            "outcome", "failed",
            "reason", "internal"
        ).increment();
    }

    public void recordLoginAttempt(String scope, String outcome) {
        meterRegistry.counter(
            "waitflow.login.attempts",
            "scope", scope,
            "outcome", outcome
        ).increment();
    }

    public void recordNotifiedUsers(int count) {
        if (count > 0) {
            meterRegistry.counter("waitflow.notification.users").increment(count);
        }
    }

    public void recordSlotCacheOperation(
        String operation,
        String outcome,
        long durationNanos
    ) {
        meterRegistry.timer(
            "waitflow.slot.cache.operation",
            "operation", operation,
            "outcome", outcome
        ).record(durationNanos, TimeUnit.NANOSECONDS);
    }
}
