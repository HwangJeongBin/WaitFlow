package com.waitflow.incident.dlqreplay;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;

/** 켰는데 장애 대응이나 RabbitMQ 설정이 빠져 있으면 조용히 무시하지 않고 시작에 실패한다. */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@ConditionalOnProperty(name = "waitflow.incident.dlq-auto-replay.enabled", havingValue = "true")
@interface ConditionalOnDlqAutoReplay {
}
