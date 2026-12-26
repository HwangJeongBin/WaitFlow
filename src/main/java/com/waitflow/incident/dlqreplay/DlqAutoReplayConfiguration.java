package com.waitflow.incident.dlqreplay;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
@ConditionalOnDlqAutoReplay
@EnableConfigurationProperties(DlqAutoReplayProperties.class)
class DlqAutoReplayConfiguration {
}
