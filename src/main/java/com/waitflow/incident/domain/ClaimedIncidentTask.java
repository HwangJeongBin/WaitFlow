package com.waitflow.incident.domain;

import java.util.UUID;

public record ClaimedIncidentTask(
    long id,
    long incidentId,
    IncidentTaskType type,
    int occurrence,
    int attempts,
    UUID claimToken
) {
}
