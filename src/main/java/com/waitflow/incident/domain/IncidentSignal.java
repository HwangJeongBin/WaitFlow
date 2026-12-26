package com.waitflow.incident.domain;

import java.time.OffsetDateTime;

public record IncidentSignal(
    boolean firing,
    String fingerprint,
    String alertName,
    String severity,
    String component,
    String summary,
    String description,
    OffsetDateTime startedAt,
    OffsetDateTime endedAt
) {
}
