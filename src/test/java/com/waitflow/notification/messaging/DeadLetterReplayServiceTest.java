package com.waitflow.notification.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.rabbitmq.client.AMQP;
import com.rabbitmq.client.Channel;
import com.rabbitmq.client.Envelope;
import com.rabbitmq.client.GetResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.amqp.AmqpException;
import org.springframework.amqp.rabbit.connection.Connection;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;

@ExtendWith(MockitoExtension.class)
class DeadLetterReplayServiceTest {

    private static final byte[] BODY = "1".getBytes(StandardCharsets.UTF_8);

    @Mock
    private ConnectionFactory connectionFactory;

    @Mock
    private Connection connection;

    @Mock
    private Channel channel;

    private DeadLetterReplayService replayService;

    @BeforeEach
    void setUp() {
        replayService = new DeadLetterReplayService(
            connectionFactory,
            10,
            Duration.ofSeconds(5)
        );
    }

    @Test
    void acknowledgesDeadLetterOnlyAfterReplayIsConfirmed() throws Exception {
        stubConnection();
        GetResponse deadLetter = deadLetter(0);
        when(channel.basicGet(RabbitNotificationConfiguration.DEAD_LETTER_QUEUE, false))
            .thenReturn(deadLetter);

        DeadLetterReplayResult result = replayService.replay(1);

        assertThat(result.replayed()).isEqualTo(1);
        assertThat(result.dlqEmpty()).isTrue();
        InOrder order = inOrder(channel);
        order.verify(channel).basicPublish(
            RabbitNotificationConfiguration.VACANCY_EXCHANGE,
            RabbitNotificationConfiguration.VACANCY_ROUTING_KEY,
            true,
            deadLetter.getProps(),
            BODY
        );
        order.verify(channel).waitForConfirmsOrDie(5_000);
        order.verify(channel).basicAck(1L, false);
    }

    @Test
    void requeuesDeadLetterWhenReplayIsNotConfirmed() throws Exception {
        stubConnection();
        when(channel.basicGet(RabbitNotificationConfiguration.DEAD_LETTER_QUEUE, false))
            .thenReturn(deadLetter(0));
        when(channel.isOpen()).thenReturn(true);
        org.mockito.Mockito.doThrow(new TimeoutException("confirm timeout"))
            .when(channel)
            .waitForConfirmsOrDie(5_000);

        assertThatThrownBy(() -> replayService.replay(1))
            .isInstanceOf(AmqpException.class)
            .hasMessageContaining("failed after replaying 0 messages");

        verify(channel).basicNack(1L, false, true);
        verify(channel, never()).basicAck(1L, false);
    }

    @Test
    void rejectsBatchLargerThanConfiguredLimitWithoutOpeningConnection() {
        assertThatThrownBy(() -> replayService.replay(11))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("between 1 and 10");

        verify(connectionFactory, never()).createConnection();
    }

    private void stubConnection() {
        when(connectionFactory.createConnection()).thenReturn(connection);
        when(connection.createChannel(false)).thenReturn(channel);
    }

    private GetResponse deadLetter(int remainingMessages) {
        return new GetResponse(
            new Envelope(
                1L,
                false,
                RabbitNotificationConfiguration.DEAD_LETTER_EXCHANGE,
                RabbitNotificationConfiguration.DEAD_LETTER_ROUTING_KEY
            ),
            new AMQP.BasicProperties.Builder().contentType("text/plain").build(),
            BODY,
            remainingMessages
        );
    }
}
