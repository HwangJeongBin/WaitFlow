package com.waitflow.notification.delivery;

public enum NotificationDeliveryResult {
    SENT,
    RETRY_SCHEDULED,
    FAILED,
    STALE
}
