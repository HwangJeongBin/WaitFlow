package com.waitflow.incident.dlqreplay;

import java.time.OffsetDateTime;

record DlqAutoReplayControl(
    boolean stopped,
    String reason,
    String changedBy,
    OffsetDateTime changedAt
) {
}
