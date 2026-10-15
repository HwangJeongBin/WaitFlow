package com.waitflow.notification.messaging;

import com.rabbitmq.client.Channel;
import com.rabbitmq.client.GetResponse;
import java.io.IOException;
import java.time.Duration;
import java.util.concurrent.TimeoutException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.AmqpException;
import org.springframework.amqp.rabbit.connection.Connection;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

@Service
@ConditionalOnProperty(
    name = {
        "waitflow.notification.mq-enabled",
        "waitflow.notification.dlq-replay.enabled"
    },
    havingValue = "true"
)
public class DeadLetterReplayService {

    private static final Logger log = LoggerFactory.getLogger(DeadLetterReplayService.class);

    private final ConnectionFactory connectionFactory;
    private final int maxBatchSize;
    private final Duration confirmTimeout;

    public DeadLetterReplayService(
        ConnectionFactory connectionFactory,
        @Value("${waitflow.notification.dlq-replay.max-batch-size:10}") int maxBatchSize,
        @Value("${waitflow.notification.dlq-replay.confirm-timeout:5s}")
        Duration confirmTimeout
    ) {
        if (maxBatchSize <= 0) {
            throw new IllegalArgumentException("DLQ replay max batch size must be positive");
        }
        if (confirmTimeout.isZero() || confirmTimeout.isNegative()) {
            throw new IllegalArgumentException("DLQ replay confirm timeout must be positive");
        }
        this.connectionFactory = connectionFactory;
        this.maxBatchSize = maxBatchSize;
        this.confirmTimeout = confirmTimeout;
    }

    public DeadLetterReplayResult replay(int requested) {
        if (requested <= 0 || requested > maxBatchSize) {
            throw new IllegalArgumentException(
                "DLQ replay batch size must be between 1 and " + maxBatchSize
            );
        }

        Connection connection = connectionFactory.createConnection();
        Channel channel = connection.createChannel(false);
        int replayed = 0;
        boolean dlqEmpty = false;
        try {
            channel.queueDeclarePassive(RabbitNotificationConfiguration.VACANCY_QUEUE);
            channel.confirmSelect();
            for (int index = 0; index < requested; index++) {
                GetResponse message = channel.basicGet(
                    RabbitNotificationConfiguration.DEAD_LETTER_QUEUE,
                    false
                );
                if (message == null) {
                    dlqEmpty = true;
                    break;
                }

                long deliveryTag = message.getEnvelope().getDeliveryTag();
                try {
                    channel.basicPublish(
                        RabbitNotificationConfiguration.VACANCY_EXCHANGE,
                        RabbitNotificationConfiguration.VACANCY_ROUTING_KEY,
                        true,
                        message.getProps(),
                        message.getBody()
                    );
                    channel.waitForConfirmsOrDie(confirmTimeout.toMillis());
                    channel.basicAck(deliveryTag, false);
                    replayed++;
                    dlqEmpty = message.getMessageCount() == 0;
                } catch (IOException | InterruptedException | TimeoutException exception) {
                    requeue(channel, deliveryTag, exception);
                    if (exception instanceof InterruptedException) {
                        Thread.currentThread().interrupt();
                    }
                    throw new AmqpException(
                        "DLQ replay failed after replaying " + replayed + " messages",
                        exception
                    );
                }
            }
            log.info(
                "Replayed notification dead letters: requested={}, replayed={}, dlqEmpty={}",
                requested,
                replayed,
                dlqEmpty
            );
            return new DeadLetterReplayResult(requested, replayed, dlqEmpty);
        } catch (IOException exception) {
            throw new AmqpException("Failed to access the notification DLQ", exception);
        } finally {
            close(channel);
            connection.close();
        }
    }

    private void requeue(Channel channel, long deliveryTag, Exception originalException) {
        if (!channel.isOpen()) {
            return;
        }
        try {
            channel.basicNack(deliveryTag, false, true);
        } catch (IOException requeueException) {
            originalException.addSuppressed(requeueException);
        }
    }

    private void close(Channel channel) {
        if (!channel.isOpen()) {
            return;
        }
        try {
            channel.close();
        } catch (IOException | TimeoutException exception) {
            log.debug("Failed to close DLQ replay channel", exception);
        }
    }
}
