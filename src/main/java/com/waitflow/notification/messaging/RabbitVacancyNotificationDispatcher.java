package com.waitflow.notification.messaging;

import com.waitflow.notification.service.VacancyNotificationDispatcher;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "waitflow.notification.mq-enabled", havingValue = "true")
public class RabbitVacancyNotificationDispatcher implements VacancyNotificationDispatcher {

    private final RabbitTemplate rabbitTemplate;

    public RabbitVacancyNotificationDispatcher(RabbitTemplate rabbitTemplate) {
        this.rabbitTemplate = rabbitTemplate;
    }

    @Override
    public void dispatch(VacancyNotificationMessage message) {
        message.requireSupportedVersion();
        rabbitTemplate.invoke(operations -> {
            operations.convertAndSend(
                RabbitNotificationConfiguration.VACANCY_EXCHANGE,
                RabbitNotificationConfiguration.VACANCY_ROUTING_KEY,
                message,
                amqpMessage -> {
                    amqpMessage.getMessageProperties().setMessageId(
                        message.eventId().toString()
                    );
                    return amqpMessage;
                }
            );
            operations.waitForConfirmsOrDie(5_000);
            return null;
        });
    }
}
