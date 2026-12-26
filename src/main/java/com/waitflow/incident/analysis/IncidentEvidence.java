package com.waitflow.incident.analysis;

import com.waitflow.incident.signal.RecentProblemLog;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;

/** AI에 보내는 자료의 전부. 사용자 정보, 메시지 본문과 로그 본문은 포함하지 않는다. */
public record IncidentEvidence(
    Alert alert,
    OffsetDateTime collectedAt,
    Map<String, String> dependencyHealth,
    Map<String, Double> metrics,
    List<RecentProblemLog.Entry> recentProblems,
    List<PreviousIncident> previousIncidents
) {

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
