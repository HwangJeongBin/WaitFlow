package com.waitflow.incident.task;

import java.time.Duration;

public sealed interface IncidentTaskOutcome {

    record Done() implements IncidentTaskOutcome {
    }

    /** {@code reportOnIssue}가 참이면 하지 않은 분석도 Issue에 안내한다. */
    record Skipped(String reason, boolean reportOnIssue) implements IncidentTaskOutcome {

        public Skipped(String reason) {
            this(reason, false);
        }
    }

    /** 선행 작업을 기다린다. 시도 횟수를 쓰지 않는다. */
    record Waiting(Duration delay, String reason) implements IncidentTaskOutcome {
    }
}
