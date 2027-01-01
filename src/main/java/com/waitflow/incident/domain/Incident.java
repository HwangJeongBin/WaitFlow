package com.waitflow.incident.domain;

import java.time.OffsetDateTime;
import java.util.UUID;

public record Incident(
    long id,
    UUID incidentKey,
    String fingerprint,
    String alertName,
    String severity,
    String component,
    String summary,
    String description,
    IncidentStatus status,
    int occurrence,
    OffsetDateTime startedAt,
    OffsetDateTime resolvedAt,
    OffsetDateTime lastReceivedAt,
    Long issueNumber,
    String issueUrl,
    String gitSha,
    String lastGitSha,
    Long deploymentId
) {
}
