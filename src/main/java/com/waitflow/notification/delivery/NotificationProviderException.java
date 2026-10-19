package com.waitflow.notification.delivery;

public class NotificationProviderException extends RuntimeException {

    private final boolean retryable;
    private final String reason;

    public NotificationProviderException(
        String message,
        boolean retryable,
        String reason
    ) {
        super(message);
        this.retryable = retryable;
        this.reason = reason;
    }

    public NotificationProviderException(
        String message,
        Throwable cause,
        boolean retryable,
        String reason
    ) {
        super(message, cause);
        this.retryable = retryable;
        this.reason = reason;
    }

    public boolean isRetryable() {
        return retryable;
    }

    public String getReason() {
        return reason;
    }
}
