package com.waitflow.slot.service;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

@Configuration(proxyBeanMethods = false)
@EnableScheduling
@ConditionalOnProperty(name = "waitflow.demo.schedule.enabled", havingValue = "true")
public class DemoSlotScheduleSchedulingConfiguration {
}
