package com.waitflow.incident.analysis;

public interface IncidentAnalyzer {

    /**
     * @param evidence JSON으로 직렬화한 장애 자료
     * @throws com.waitflow.incident.task.IncidentTaskException 사용할 수 있는 결과를 얻지 못했을 때
     */
    IncidentAnalysis analyze(String evidence);
}
