package com.waitflow.notification.outbox;

import com.waitflow.reservation.event.ReservationCanceledEvent;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

@Component
@ConditionalOnProperty(name = "waitflow.notification.mq-enabled", havingValue = "true")
public class ReservationCanceledOutboxListener {

    private final NotificationOutboxRepository outboxRepository;

    public ReservationCanceledOutboxListener(NotificationOutboxRepository outboxRepository) {
        this.outboxRepository = outboxRepository;
    }

    @TransactionalEventListener(phase = TransactionPhase.BEFORE_COMMIT)
    public void handle(ReservationCanceledEvent event) {
        outboxRepository.save(NotificationOutboxEvent.vacancy(
            event.eventId(),
            event.slotId(),
            event.occurredAt()
        ));
    }
}
