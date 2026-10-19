package com.waitflow.notification.messaging;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Map;
import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.support.converter.DefaultJackson2JavaTypeMapper;
import org.springframework.amqp.support.converter.Jackson2JsonMessageConverter;
import org.springframework.amqp.support.converter.MessageConverter;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "waitflow.notification.mq-enabled", havingValue = "true")
public class RabbitNotificationConfiguration {

    public static final String VACANCY_EXCHANGE = "waitflow.notification";
    public static final String VACANCY_QUEUE = "waitflow.notification.vacancy";
    public static final String VACANCY_ROUTING_KEY = "vacancy";
    public static final String DEAD_LETTER_EXCHANGE = "waitflow.notification.dlx";
    public static final String DEAD_LETTER_QUEUE = "waitflow.notification.vacancy.dlq";
    public static final String DEAD_LETTER_ROUTING_KEY = "vacancy.failed";

    @Bean
    MessageConverter vacancyNotificationMessageConverter(ObjectMapper objectMapper) {
        Jackson2JsonMessageConverter converter = new Jackson2JsonMessageConverter(objectMapper);
        DefaultJackson2JavaTypeMapper typeMapper = new DefaultJackson2JavaTypeMapper();
        typeMapper.addTrustedPackages(VacancyNotificationMessage.class.getPackageName());
        converter.setJavaTypeMapper(typeMapper);
        return converter;
    }

    @Bean
    DirectExchange vacancyExchange() {
        return new DirectExchange(VACANCY_EXCHANGE, true, false);
    }

    @Bean
    Queue vacancyQueue() {
        return QueueBuilder.durable(VACANCY_QUEUE)
            .withArguments(Map.of(
                "x-dead-letter-exchange", DEAD_LETTER_EXCHANGE,
                "x-dead-letter-routing-key", DEAD_LETTER_ROUTING_KEY
            ))
            .build();
    }

    @Bean
    Binding vacancyBinding(Queue vacancyQueue, DirectExchange vacancyExchange) {
        return BindingBuilder.bind(vacancyQueue)
            .to(vacancyExchange)
            .with(VACANCY_ROUTING_KEY);
    }

    @Bean
    DirectExchange deadLetterExchange() {
        return new DirectExchange(DEAD_LETTER_EXCHANGE, true, false);
    }

    @Bean
    Queue deadLetterQueue() {
        return QueueBuilder.durable(DEAD_LETTER_QUEUE).build();
    }

    @Bean
    Binding deadLetterBinding(Queue deadLetterQueue, DirectExchange deadLetterExchange) {
        return BindingBuilder.bind(deadLetterQueue)
            .to(deadLetterExchange)
            .with(DEAD_LETTER_ROUTING_KEY);
    }
}
