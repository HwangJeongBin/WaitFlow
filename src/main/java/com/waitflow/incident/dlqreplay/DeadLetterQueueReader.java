package com.waitflow.incident.dlqreplay;

import static com.waitflow.notification.messaging.RabbitNotificationConfiguration.DEAD_LETTER_QUEUE;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.rabbitmq.client.GetResponse;
import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.stereotype.Component;

/** DLQ 메시지를 꺼내지 않고 확인만 한다. */
@Component
@ConditionalOnDlqAutoReplay
public class DeadLetterQueueReader {

    private final RabbitTemplate rabbitTemplate;
    private final ObjectMapper objectMapper;

    public DeadLetterQueueReader(RabbitTemplate rabbitTemplate, ObjectMapper objectMapper) {
        this.rabbitTemplate = rabbitTemplate;
        this.objectMapper = objectMapper;
    }

    long depth() {
        Long count = rabbitTemplate.execute(channel -> channel.messageCount(DEAD_LETTER_QUEUE));
        return count == null ? 0 : count;
    }

    /** 앞에서부터 최대 {@code limit}건을 읽고 원래 자리로 되돌린다. */
    List<DeadLetter> peek(int limit) {
        return rabbitTemplate.execute(channel -> {
            List<DeadLetter> letters = new ArrayList<>();
            long lastTag = 0;
            while (letters.size() < limit) {
                GetResponse response = channel.basicGet(DEAD_LETTER_QUEUE, false);
                if (response == null) {
                    break;
                }
                lastTag = response.getEnvelope().getDeliveryTag();
                letters.add(toDeadLetter(response.getBody()));
            }
            if (lastTag != 0) {
                channel.basicNack(lastTag, true, true);
                // NACK에는 응답이 없다. 같은 채널에서 응답이 있는 요청을 보내 되돌리기가 끝난 뒤
                // 반환해야 다음 재처리가 방금 확인한 메시지를 가져간다.
                channel.messageCount(DEAD_LETTER_QUEUE);
            }
            return letters;
        });
    }

    private DeadLetter toDeadLetter(byte[] body) {
        try {
            JsonNode message = objectMapper.readTree(body);
            if (message != null && message.path("eventId").isTextual()) {
                return new DeadLetter(
                    UUID.fromString(message.path("eventId").textValue()).toString(), true
                );
            }
        } catch (IOException | IllegalArgumentException exception) {
            // 아래에서 읽을 수 없는 메시지로 처리한다.
        }
        return new DeadLetter("sha256:" + sha256(body), false);
    }

    private static String sha256(byte[] body) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(body));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
    }
}
