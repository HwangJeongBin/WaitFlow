package com.waitflow.notification.outbox;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

@Configuration(proxyBeanMethods = false)
@EnableScheduling
@ConditionalOnProperty(name = "waitflow.notification.mq-enabled", havingValue = "true")
public class NotificationOutboxSchedulingConfiguration {
}
