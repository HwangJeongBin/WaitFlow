package com.waitflow.notification.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.waitflow.reservation.event.ReservationCanceledEvent;
import java.time.OffsetDateTime;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.support.converter.MessageConverter;

class VacancyNotificationMessageTest {

    @Test
    void preservesEventIdentityAcrossJsonMessageConversion() {
        VacancyNotificationMessage expected = VacancyNotificationMessage.from(
            ReservationCanceledEvent.create(1L)
        );
        MessageConverter converter = new RabbitNotificationConfiguration()
            .vacancyNotificationMessageConverter(
            JsonMapper.builder().addModule(new JavaTimeModule()).build()
        );

        Message message = converter.toMessage(expected, new MessageProperties());
        Object converted = converter.fromMessage(message);

        assertThat(converted).isEqualTo(expected);
        assertThat(message.getMessageProperties().getContentType())
            .isEqualTo(MessageProperties.CONTENT_TYPE_JSON);
    }

    @Test
    void rejectsUnsupportedMessageVersion() {
        VacancyNotificationMessage message = new VacancyNotificationMessage(
            2,
            UUID.randomUUID(),
            1L,
            OffsetDateTime.parse("2026-10-19T04:30:00Z")
        );

        assertThatThrownBy(message::requireSupportedVersion)
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("Unsupported vacancy notification version");
    }
}
