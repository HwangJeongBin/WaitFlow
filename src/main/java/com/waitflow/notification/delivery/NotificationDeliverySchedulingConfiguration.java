package com.waitflow.notification.delivery;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

@Configuration(proxyBeanMethods = false)
@EnableScheduling
@ConditionalOnProperty(
    name = {
        "waitflow.notification.delivery.enabled",
        "waitflow.notification.delivery.scheduling-enabled"
    },
    havingValue = "true",
    matchIfMissing = false
)
public class NotificationDeliverySchedulingConfiguration {
}
