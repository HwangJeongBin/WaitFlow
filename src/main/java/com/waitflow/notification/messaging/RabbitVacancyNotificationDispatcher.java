package com.waitflow.notification.messaging;

import com.waitflow.notification.service.VacancyNotificationDispatchResult;
import com.waitflow.notification.service.VacancyNotificationDispatcher;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.springframework.amqp.AmqpException;
import org.springframework.amqp.core.ReturnedMessage;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitOperations;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "waitflow.notification.mq-enabled", havingValue = "true")
public class RabbitVacancyNotificationDispatcher implements VacancyNotificationDispatcher {

    private final RabbitTemplate rabbitTemplate;
    private final Duration confirmTimeout;

    public RabbitVacancyNotificationDispatcher(
        RabbitTemplate rabbitTemplate,
        @Value("${waitflow.notification.outbox.confirm-timeout:5s}") Duration confirmTimeout
    ) {
        this.rabbitTemplate = rabbitTemplate;
        this.confirmTimeout = confirmTimeout;
    }

    @Override
    public void dispatch(VacancyNotificationMessage message) {
        VacancyNotificationDispatchResult result =
            dispatchAll(List.of(message), confirmTimeout).getFirst();
        if (result.status() != VacancyNotificationDispatchResult.Status.CONFIRMED) {
            throw new AmqpException(
                result.error() == null ? "Message was not sent" : result.error()
            );
        }
    }

    @Override
    public List<VacancyNotificationDispatchResult> dispatchAll(
        List<VacancyNotificationMessage> messages,
        Duration sendWindow
    ) {
        List<CorrelationData> sent = new ArrayList<>(messages.size());
        RuntimeException sendFailure = null;
        long sendStartedAt = System.nanoTime();
        try {
            // 확인을 기다리는 채널은 캐시로 돌아가지 않으므로, 건마다 새 채널을 열지 않게
            // 한 채널에서 모두 보낸다.
            rabbitTemplate.invoke(operations -> {
                for (VacancyNotificationMessage message : messages) {
                    if (System.nanoTime() - sendStartedAt > sendWindow.toNanos()) {
                        break;
                    }
                    CorrelationData correlation =
                        new CorrelationData(message.eventId().toString());
                    send(operations, message, correlation);
                    sent.add(correlation);
                }
                return null;
            });
        } catch (RuntimeException exception) {
            sendFailure = exception;
        }

        List<VacancyNotificationDispatchResult> results = new ArrayList<>(messages.size());
        long confirmDeadline = System.nanoTime() + confirmTimeout.toNanos();
        for (CorrelationData correlation : sent) {
            results.add(awaitConfirm(correlation, confirmDeadline));
        }
        if (sendFailure != null && results.size() < messages.size()) {
            results.add(VacancyNotificationDispatchResult.failed(sendFailure));
        }
        while (results.size() < messages.size()) {
            results.add(VacancyNotificationDispatchResult.notSent());
        }
        return results;
    }

    private void send(
        RabbitOperations operations,
        VacancyNotificationMessage message,
        CorrelationData correlation
    ) {
        message.requireSupportedVersion();
        operations.convertAndSend(
            RabbitNotificationConfiguration.VACANCY_EXCHANGE,
            RabbitNotificationConfiguration.VACANCY_ROUTING_KEY,
            message,
            amqpMessage -> {
                amqpMessage.getMessageProperties().setMessageId(message.eventId().toString());
                return amqpMessage;
            },
            correlation
        );
    }

    private VacancyNotificationDispatchResult awaitConfirm(
        CorrelationData correlation,
        long deadline
    ) {
        try {
            CorrelationData.Confirm confirm = correlation.getFuture()
                .get(Math.max(deadline - System.nanoTime(), 0), TimeUnit.NANOSECONDS);
            // 라우팅되지 않은 메시지도 ack를 받는다. 반환된 메시지를 먼저 확인해야 한다.
            ReturnedMessage returned = correlation.getReturned();
            if (returned != null) {
                return VacancyNotificationDispatchResult.failed(
                    "Message was not routed: " + returned.getReplyText()
                );
            }
            return confirm.isAck()
                ? VacancyNotificationDispatchResult.confirmed()
                : VacancyNotificationDispatchResult.failed(
                    "Broker did not accept the message: " + confirm.getReason()
                );
        } catch (TimeoutException exception) {
            return VacancyNotificationDispatchResult.failed("Publisher confirm timed out");
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            return VacancyNotificationDispatchResult.failed("Publisher confirm interrupted");
        } catch (ExecutionException exception) {
            return VacancyNotificationDispatchResult.failed(exception);
        }
    }
}
