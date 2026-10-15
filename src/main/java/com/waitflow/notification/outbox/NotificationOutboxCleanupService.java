package com.waitflow.notification.outbox;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class NotificationOutboxCleanupService {

    private static final Logger log =
        LoggerFactory.getLogger(NotificationOutboxCleanupService.class);

    private final NotificationOutboxRepository outboxRepository;
    private final Duration retention;
    private final int batchSize;

    public NotificationOutboxCleanupService(
        NotificationOutboxRepository outboxRepository,
        @Value("${waitflow.notification.outbox.retention:7d}") Duration retention,
        @Value("${waitflow.notification.outbox.cleanup-batch-size:1000}") int batchSize
    ) {
        if (retention.isZero() || retention.isNegative()) {
            throw new IllegalArgumentException("Outbox retention must be positive");
        }
        if (batchSize <= 0) {
            throw new IllegalArgumentException("Outbox cleanup batch size must be positive");
        }
        this.outboxRepository = outboxRepository;
        this.retention = retention;
        this.batchSize = batchSize;
    }

    @Transactional
    public int deleteExpiredPublished() {
        OffsetDateTime publishedBefore = OffsetDateTime.now(ZoneOffset.UTC).minus(retention);
        int deleted = outboxRepository.deletePublishedBefore(publishedBefore, batchSize);
        if (deleted > 0) {
            log.info(
                "Deleted {} published notification outbox events older than {}",
                deleted,
                publishedBefore
            );
        }
        return deleted;
    }
}
