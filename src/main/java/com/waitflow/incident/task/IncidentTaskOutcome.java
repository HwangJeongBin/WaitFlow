package com.waitflow.incident.task;

import java.time.Duration;

public sealed interface IncidentTaskOutcome {

    record Done() implements IncidentTaskOutcome {
    }

    record Skipped(String reason) implements IncidentTaskOutcome {
    }

    /** 선행 작업을 기다린다. 시도 횟수를 쓰지 않는다. */
    record Waiting(Duration delay, String reason) implements IncidentTaskOutcome {
    }
}
