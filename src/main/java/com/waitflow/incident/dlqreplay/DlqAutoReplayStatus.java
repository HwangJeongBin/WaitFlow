package com.waitflow.incident.dlqreplay;

import com.waitflow.incident.dlqreplay.DlqAutoReplayProperties.Mode;
import java.time.OffsetDateTime;
import java.util.List;

public record DlqAutoReplayStatus(
    Mode mode,
    boolean stopped,
    String reason,
    String changedBy,
    OffsetDateTime changedAt,
    List<Attempt> recentAttempts
) {

    public record Attempt(
        long runId,
        Mode mode,
        OffsetDateTime healthySince,
        String messageKey,
        String outcome,
        String reason,
        OffsetDateTime createdAt
    ) {
    }
}
