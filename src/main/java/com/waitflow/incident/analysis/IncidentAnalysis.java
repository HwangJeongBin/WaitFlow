package com.waitflow.incident.analysis;

import com.fasterxml.jackson.annotation.JsonPropertyDescription;
import java.util.List;

public record IncidentAnalysis(
    @JsonPropertyDescription("장애 상황을 두세 문장으로 정리한 한국어 요약")
    String summary,
    @JsonPropertyDescription("가능성이 높은 순서의 원인 후보. 근거가 없으면 빈 목록")
    List<Cause> likelyCauses,
    @JsonPropertyDescription("원인을 확정하려면 추가로 확인해야 하는 정보")
    List<String> missingInformation,
    @JsonPropertyDescription("사람이 검토하고 직접 실행할 조치 권고")
    List<Recommendation> recommendations,
    @JsonPropertyDescription("장애를 일으켰을 가능성이 높은 순서의 Pull Request. 최대 3개이며 근거가 부족하면 빈 목록")
    List<SuspectedChange> suspectedChanges
) {

    public enum Confidence {
        HIGH, MEDIUM, LOW
    }

    public enum ActionKind {
        CHECK, ROLLBACK, BLOCK, RESTART, DLQ_REPLAY, OTHER
    }

    public record Cause(
        @JsonPropertyDescription("원인 후보") String cause,
        Confidence confidence,
        @JsonPropertyDescription("제공된 자료 중 이 판단의 근거가 된 값") String evidence
    ) {
    }

    public record SuspectedChange(
        @JsonPropertyDescription("changes.pullRequests에 있는 Pull Request 번호") int prNumber,
        Confidence confidence,
        @JsonPropertyDescription("이 변경이 관측된 증상을 만드는 과정") String reason,
        @JsonPropertyDescription("근거가 된 파일과 줄") List<ChangeLocation> locations,
        @JsonPropertyDescription("사람이 이 판단을 확인하는 방법") String verification,
        @JsonPropertyDescription("되돌리기를 권하는지와 되돌릴 때의 위험") String revertAdvice
    ) {
    }

    public record ChangeLocation(
        @JsonPropertyDescription("해당 Pull Request가 바꾼 파일의 경로") String path,
        @JsonPropertyDescription("diff에 표시된 줄 번호. 특정할 수 없으면 0") int line,
        @JsonPropertyDescription("이 줄이 근거인 이유") String explanation
    ) {
    }

    public record Recommendation(
        ActionKind kind,
        @JsonPropertyDescription("구체적인 조치") String action,
        @JsonPropertyDescription("권고하는 이유와 실행할 때의 위험") String rationale
    ) {
    }
}
