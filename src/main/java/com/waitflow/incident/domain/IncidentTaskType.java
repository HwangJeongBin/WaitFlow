package com.waitflow.incident.domain;

public enum IncidentTaskType {
    NOTIFY_OPENED,
    NOTIFY_REOPENED,
    NOTIFY_RESOLVED,
    CREATE_ISSUE,
    COMMENT_REOPENED,
    COMMENT_RESOLVED,
    COLLECT_CHANGES,
    ANALYZE,
    COMMENT_ANALYSIS
}
