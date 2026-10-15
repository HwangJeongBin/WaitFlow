package com.waitflow.notification.outbox;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(
    name = {
        "waitflow.notification.mq-enabled",
        "waitflow.notification.outbox.scheduling-enabled"
    },
    havingValue = "true",
    matchIfMissing = false
)
public class NotificationOutboxPollingJob {

    private final NotificationOutboxPublisher outboxPublisher;

    public NotificationOutboxPollingJob(NotificationOutboxPublisher outboxPublisher) {
        this.outboxPublisher = outboxPublisher;
    }

    @Scheduled(fixedDelayString = "${waitflow.notification.outbox.poll-interval:1s}")
    public void publishPending() {
        outboxPublisher.publishPending();
    }
}
