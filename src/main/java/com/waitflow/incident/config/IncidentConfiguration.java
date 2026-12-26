package com.waitflow.incident.config;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
@ConditionalOnIncidentEnabled
@EnableConfigurationProperties(IncidentProperties.class)
public class IncidentConfiguration {
}
