package com.waitflow.incident.signal;

import static com.waitflow.notification.messaging.RabbitNotificationConfiguration.DEAD_LETTER_QUEUE;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * DLQ에 쌓인 메시지 수를 주기적으로 읽는다. 브로커가 응답하지 않을 때 Prometheus 수집까지 멈추지
 * 않도록 수집 요청과 분리된 Thread에서 읽고, 읽지 못하면 NaN을 노출한다.
 */
@Component
@ConditionalOnProperty(
    name = {"waitflow.incident.enabled", "waitflow.notification.mq-enabled"},
    havingValue = "true"
)
public class DeadLetterQueueMetrics {

    private static final Logger log = LoggerFactory.getLogger(DeadLetterQueueMetrics.class);
    private static final long SAMPLE_SECONDS = 5;

    private final RabbitTemplate rabbitTemplate;
    private final ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor(
        Thread.ofPlatform().name("incident-dlq-metrics").daemon().factory()
    );
    private volatile double messages = Double.NaN;

    public DeadLetterQueueMetrics(RabbitTemplate rabbitTemplate, MeterRegistry meterRegistry) {
        this.rabbitTemplate = rabbitTemplate;
        Gauge.builder("waitflow.notification.dlq.messages", this, metrics -> metrics.messages)
            .description("Number of ready messages in the notification dead letter queue")
            .register(meterRegistry);
    }

    @PostConstruct
    void start() {
        executor.scheduleWithFixedDelay(this::sample, 0, SAMPLE_SECONDS, TimeUnit.SECONDS);
    }

    @PreDestroy
    void stop() {
        executor.shutdownNow();
    }

    private void sample() {
        try {
            Long count = rabbitTemplate.execute(
                channel -> channel.messageCount(DEAD_LETTER_QUEUE)
            );
            messages = count == null ? Double.NaN : count;
        } catch (RuntimeException exception) {
            messages = Double.NaN;
            log.debug("Failed to read the dead letter queue depth", exception);
        }
    }
}
