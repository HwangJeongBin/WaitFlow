package com.waitflow.notification.service;

import com.waitflow.notification.messaging.VacancyNotificationMessage;
import com.waitflow.reservation.event.ReservationCanceledEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

@Component
@ConditionalOnProperty(
    name = "waitflow.notification.mq-enabled",
    havingValue = "false",
    matchIfMissing = true
)
public class ReservationCanceledEventListener {

    private static final Logger log =
        LoggerFactory.getLogger(ReservationCanceledEventListener.class);

    private final VacancyNotificationDispatcher notificationDispatcher;

    public ReservationCanceledEventListener(VacancyNotificationDispatcher notificationDispatcher) {
        this.notificationDispatcher = notificationDispatcher;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void handle(ReservationCanceledEvent event) {
        try {
            notificationDispatcher.dispatch(VacancyNotificationMessage.from(event));
        } catch (RuntimeException exception) {
            log.error(
                "Vacancy notification dispatch failed after reservation cancellation: slotId={}",
                event.slotId(),
                exception
            );
        }
    }
}
