package com.waitflow.notification.outbox;

import com.waitflow.notification.messaging.VacancyNotificationMessage;
import com.waitflow.notification.service.VacancyNotificationDispatcher;
import java.time.Duration;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@ConditionalOnProperty(name = "waitflow.notification.mq-enabled", havingValue = "true")
public class NotificationOutboxPublisher {

    private static final Logger log = LoggerFactory.getLogger(NotificationOutboxPublisher.class);

    private final NotificationOutboxRepository outboxRepository;
    private final VacancyNotificationDispatcher notificationDispatcher;
    private final int batchSize;
    private final Duration retryBaseDelay;
    private final Duration retryMaxDelay;

    public NotificationOutboxPublisher(
        NotificationOutboxRepository outboxRepository,
        VacancyNotificationDispatcher notificationDispatcher,
        @Value("${waitflow.notification.outbox.batch-size:100}") int batchSize,
        @Value("${waitflow.notification.outbox.retry-base-delay:1s}")
        Duration retryBaseDelay,
        @Value("${waitflow.notification.outbox.retry-max-delay:1m}")
        Duration retryMaxDelay
    ) {
        this.outboxRepository = outboxRepository;
        this.notificationDispatcher = notificationDispatcher;
        this.batchSize = batchSize;
        this.retryBaseDelay = retryBaseDelay;
        this.retryMaxDelay = retryMaxDelay;
    }

    @Transactional
    public int publishPending() {
        List<NotificationOutboxEvent> events = outboxRepository.findDueForUpdate(batchSize);
        for (NotificationOutboxEvent event : events) {
            try {
                notificationDispatcher.dispatch(new VacancyNotificationMessage(
                    VacancyNotificationMessage.CURRENT_VERSION,
                    event.getEventId(),
                    event.getSlotId(),
                    event.getOccurredAt()
                ));
                event.markPublished();
            } catch (RuntimeException exception) {
                Duration retryDelay = retryDelay(event.getAttempts() + 1);
                event.markFailed(exception, retryDelay);
                log.warn(
                    "Outbox publish failed; scheduled for retry: outboxId={}, slotId={}, attempts={}",
                    event.getId(),
                    event.getSlotId(),
                    event.getAttempts()
                );
            }
        }
        return events.size();
    }

    private Duration retryDelay(int attempt) {
        long multiplier = 1L << Math.min(attempt - 1, 20);
        Duration calculated;
        try {
            calculated = retryBaseDelay.multipliedBy(multiplier);
        } catch (ArithmeticException exception) {
            return retryMaxDelay;
        }
        return calculated.compareTo(retryMaxDelay) > 0 ? retryMaxDelay : calculated;
    }
}
