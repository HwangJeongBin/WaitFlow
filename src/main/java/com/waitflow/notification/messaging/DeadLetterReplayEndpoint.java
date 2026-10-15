package com.waitflow.notification.messaging;

import org.springframework.boot.actuate.endpoint.annotation.Endpoint;
import org.springframework.boot.actuate.endpoint.annotation.WriteOperation;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

@Component
@Endpoint(id = "notificationdlq")
@ConditionalOnProperty(
    name = {
        "waitflow.notification.mq-enabled",
        "waitflow.notification.dlq-replay.enabled"
    },
    havingValue = "true"
)
public class DeadLetterReplayEndpoint {

    private final DeadLetterReplayService replayService;

    public DeadLetterReplayEndpoint(DeadLetterReplayService replayService) {
        this.replayService = replayService;
    }

    @WriteOperation
    public DeadLetterReplayResult replay(int limit) {
        return replayService.replay(limit);
    }
}
