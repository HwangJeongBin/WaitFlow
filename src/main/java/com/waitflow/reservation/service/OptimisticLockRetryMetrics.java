package com.waitflow.reservation.service;

import java.util.concurrent.atomic.LongAdder;
import org.springframework.stereotype.Component;

@Component
public class OptimisticLockRetryMetrics {

    private final LongAdder retryCount = new LongAdder();

    public void increment() {
        retryCount.increment();
    }

    public long getRetryCount() {
        return retryCount.sum();
    }

    public void reset() {
        retryCount.reset();
    }
}
