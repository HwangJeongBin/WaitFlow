package com.waitflow.notification.messaging;

import com.waitflow.notification.service.NotificationService;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "waitflow.notification.mq-enabled", havingValue = "true")
public class RabbitVacancyNotificationConsumer {

    private final NotificationService notificationService;

    public RabbitVacancyNotificationConsumer(NotificationService notificationService) {
        this.notificationService = notificationService;
    }

    @RabbitListener(queues = RabbitNotificationConfiguration.VACANCY_QUEUE)
    public void consume(VacancyNotificationMessage message) {
        message.requireSupportedVersion();
        notificationService.notifyWaitingUsers(
            message.eventId(),
            message.slotId(),
            message.occurredAt()
        );
    }
}
