package com.waitflow.notification.service;

import com.waitflow.notification.messaging.VacancyNotificationMessage;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(
    name = "waitflow.notification.mq-enabled",
    havingValue = "false",
    matchIfMissing = true
)
public class SynchronousVacancyNotificationDispatcher implements VacancyNotificationDispatcher {

    private final NotificationService notificationService;

    public SynchronousVacancyNotificationDispatcher(NotificationService notificationService) {
        this.notificationService = notificationService;
    }

    @Override
    public void dispatch(VacancyNotificationMessage message) {
        message.requireSupportedVersion();
        notificationService.notifyWaitingUsers(
            message.eventId(),
            message.slotId(),
            message.occurredAt()
        );
    }
}
