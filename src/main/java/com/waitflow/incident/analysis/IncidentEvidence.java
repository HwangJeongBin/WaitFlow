package com.waitflow.incident.analysis;

import com.waitflow.incident.change.ChangeEvidence;
import com.waitflow.incident.signal.RecentProblemLog;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;

/**
 * AI에 보내는 자료의 전부. 사용자 정보, 메시지 본문과 로그 본문은 포함하지 않는다. 변경의 diff는 AI에만
 * 보내고 저장할 때는 뺀다.
 */
public record IncidentEvidence(
    Alert alert,
    OffsetDateTime collectedAt,
    Map<String, String> dependencyHealth,
    Map<String, Double> metrics,
    List<RecentProblemLog.Entry> recentProblems,
    List<PreviousIncident> previousIncidents,
    ChangeEvidence changes
) {

    public IncidentEvidence withoutDiffs() {
        return new IncidentEvidence(
            alert, collectedAt, dependencyHealth, metrics, recentProblems, previousIncidents,
            changes.withoutDiffs()
        );
    }

    public record Alert(
        String name,
        String severity,
        String component,
        String summary,
        String description,
        String status,
        OffsetDateTime startedAt,
        OffsetDateTime resolvedAt
    ) {
    }

    public record PreviousIncident(
        OffsetDateTime startedAt,
        OffsetDateTime resolvedAt,
        int occurrence
    ) {
    }
}
