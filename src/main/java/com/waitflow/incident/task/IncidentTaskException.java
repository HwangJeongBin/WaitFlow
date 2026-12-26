package com.waitflow.incident.task;

import java.time.Duration;

public class IncidentTaskException extends RuntimeException {

    private final boolean retryable;
    private final Duration retryAfter;

    public IncidentTaskException(String message, boolean retryable) {
        this(message, retryable, null, null);
    }

    public IncidentTaskException(
        String message,
        boolean retryable,
        Duration retryAfter,
        Throwable cause
    ) {
        super(message, cause);
        this.retryable = retryable;
        this.retryAfter = retryAfter;
    }

    public boolean isRetryable() {
        return retryable;
    }

    public Duration getRetryAfter() {
        return retryAfter;
    }
}
