package com.waitflow.notification.service;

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
    public void dispatch(long slotId) {
        notificationService.notifyWaitingUsers(slotId);
    }
}
