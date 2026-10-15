package com.waitflow.notification.messaging;

public record DeadLetterReplayResult(
    int requested,
    int replayed,
    boolean dlqEmpty
) {
}
