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
public class NotificationOutboxCleanupJob {

    private final NotificationOutboxCleanupService cleanupService;

    public NotificationOutboxCleanupJob(NotificationOutboxCleanupService cleanupService) {
        this.cleanupService = cleanupService;
    }

    @Scheduled(fixedDelayString = "${waitflow.notification.outbox.cleanup-interval:1h}")
    public void deleteExpiredPublished() {
        cleanupService.deleteExpiredPublished();
    }
}
