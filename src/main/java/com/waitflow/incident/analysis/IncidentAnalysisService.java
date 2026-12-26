package com.waitflow.incident.analysis;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.waitflow.incident.analysis.IncidentAnalysis.ActionKind;
import com.waitflow.incident.analysis.IncidentAnalysis.Cause;
import com.waitflow.incident.analysis.IncidentAnalysis.Recommendation;
import com.waitflow.incident.config.ConditionalOnIncidentEnabled;
import com.waitflow.incident.config.IncidentProperties;
import com.waitflow.incident.domain.Incident;
import com.waitflow.incident.repository.IncidentAnalysisRepository;
import com.waitflow.incident.task.IncidentTaskException;
import com.waitflow.incident.task.IncidentTaskOutcome;
import com.waitflow.incident.task.IncidentText;
import java.util.List;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

@Service
@ConditionalOnIncidentEnabled
public class IncidentAnalysisService {

    private final ObjectProvider<IncidentAnalyzer> analyzer;
    private final IncidentEvidenceCollector evidenceCollector;
    private final IncidentAnalysisRepository analysisRepository;
    private final ObjectMapper objectMapper;
    private final IncidentProperties.Ai properties;

    public IncidentAnalysisService(
        ObjectProvider<IncidentAnalyzer> analyzer,
        IncidentEvidenceCollector evidenceCollector,
        IncidentAnalysisRepository analysisRepository,
        ObjectMapper objectMapper,
        IncidentProperties properties
    ) {
        this.analyzer = analyzer;
        this.evidenceCollector = evidenceCollector;
        this.analysisRepository = analysisRepository;
        this.objectMapper = objectMapper;
        this.properties = properties.ai();
    }

    public IncidentTaskOutcome analyze(Incident incident) {
        IncidentAnalyzer available = analyzer.getIfAvailable();
        if (available == null) {
            return new IncidentTaskOutcome.Skipped("AI analysis is disabled");
        }
        if (analysisRepository.findResult(incident.id()).isPresent()) {
            return new IncidentTaskOutcome.Done();
        }
        String evidence = write(evidenceCollector.collect(incident));
        if (!analysisRepository.reserveCall(incident.id(), properties.maxCallsPerDay())) {
            return new IncidentTaskOutcome.Skipped("daily AI call limit reached");
        }
        IncidentAnalysis analysis = available.analyze(evidence);
        analysisRepository.save(incident.id(), properties.model(), evidence, write(analysis));
        return new IncidentTaskOutcome.Done();
    }

    public String renderComment(long incidentId) {
        return analysisRepository.findResult(incidentId)
            .map(this::read)
            .map(IncidentAnalysisService::render)
            .orElse("AI 원인 분석을 완료하지 못했습니다. 지표와 로그를 직접 확인해 주세요.");
    }

    private static String render(IncidentAnalysis analysis) {
        StringBuilder text = new StringBuilder("## AI 원인 분석\n\n")
            .append("> AI가 추정한 내용입니다. 아래 조치는 권고이며 자동으로 실행되지 않습니다.\n\n")
            .append(IncidentText.plain(analysis.summary()))
            .append("\n\n### 원인 후보\n\n");
        if (orEmpty(analysis.likelyCauses()).isEmpty()) {
            text.append("- 수집된 자료만으로는 원인 후보를 좁히지 못했습니다.\n");
        }
        for (Cause cause : orEmpty(analysis.likelyCauses())) {
            text.append("- **").append(confidence(cause)).append("** ")
                .append(IncidentText.plain(cause.cause()))
                .append("\n  - 근거: ").append(IncidentText.plain(cause.evidence())).append('\n');
        }
        text.append("\n### 권고 조치 (사람이 판단해 실행)\n\n");
        for (Recommendation item : orEmpty(analysis.recommendations())) {
            text.append("- [ ] **").append(kind(item.kind())).append("** ")
                .append(IncidentText.plain(item.action()))
                .append("\n  - 이유와 위험: ").append(IncidentText.plain(item.rationale()))
                .append('\n');
        }
        text.append("\n### 추가로 확인할 정보\n\n");
        for (String item : orEmpty(analysis.missingInformation())) {
            text.append("- ").append(IncidentText.plain(item)).append('\n');
        }
        return text.toString();
    }

    private static <T> List<T> orEmpty(List<T> values) {
        return values == null ? List.of() : values;
    }

    private static String confidence(Cause cause) {
        return switch (cause.confidence()) {
            case HIGH -> "가능성 높음";
            case MEDIUM -> "가능성 중간";
            case LOW -> "가능성 낮음";
        };
    }

    private static String kind(ActionKind kind) {
        return switch (kind) {
            case CHECK -> "확인";
            case ROLLBACK -> "롤백";
            case BLOCK -> "차단";
            case RESTART -> "재시작";
            case DLQ_REPLAY -> "DLQ 재처리";
            case OTHER -> "기타";
        };
    }

    private String write(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException exception) {
            throw new IncidentTaskException(
                "Incident analysis serialization failed", false, null, exception
            );
        }
    }

    private IncidentAnalysis read(String json) {
        try {
            return objectMapper.readValue(json, IncidentAnalysis.class);
        } catch (JsonProcessingException exception) {
            throw new IncidentTaskException(
                "Stored incident analysis is unreadable", false, null, exception
            );
        }
    }
}
