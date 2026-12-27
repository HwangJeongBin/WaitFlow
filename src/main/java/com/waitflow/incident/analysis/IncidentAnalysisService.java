package com.waitflow.incident.analysis;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.waitflow.incident.analysis.IncidentAnalysis.ActionKind;
import com.waitflow.incident.analysis.IncidentAnalysis.Cause;
import com.waitflow.incident.analysis.IncidentAnalysis.Confidence;
import com.waitflow.incident.analysis.IncidentAnalysis.Recommendation;
import com.waitflow.incident.change.ChangeEvidenceBuilder;
import com.waitflow.incident.change.ChangeSet;
import com.waitflow.incident.change.ChangeSetStore;
import com.waitflow.incident.change.PreparedChanges;
import com.waitflow.incident.config.ConditionalOnIncidentEnabled;
import com.waitflow.incident.config.IncidentProperties;
import com.waitflow.incident.domain.Incident;
import com.waitflow.incident.repository.IncidentAnalysisRepository;
import com.waitflow.incident.signal.RecentProblemLog;
import com.waitflow.incident.task.IncidentTaskException;
import com.waitflow.incident.task.IncidentTaskOutcome;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

@Service
@ConditionalOnIncidentEnabled
public class IncidentAnalysisService {

    private final ObjectProvider<IncidentAnalyzer> analyzer;
    private final IncidentEvidenceCollector evidenceCollector;
    private final RecentProblemLog recentProblemLog;
    private final ChangeSetStore changeSetStore;
    private final ChangeEvidenceBuilder changeEvidenceBuilder;
    private final IncidentAnalysisRepository analysisRepository;
    private final ObjectMapper objectMapper;
    private final MeterRegistry meterRegistry;
    private final IncidentProperties.Ai properties;

    public IncidentAnalysisService(
        ObjectProvider<IncidentAnalyzer> analyzer,
        IncidentEvidenceCollector evidenceCollector,
        RecentProblemLog recentProblemLog,
        ChangeSetStore changeSetStore,
        ChangeEvidenceBuilder changeEvidenceBuilder,
        IncidentAnalysisRepository analysisRepository,
        ObjectMapper objectMapper,
        MeterRegistry meterRegistry,
        IncidentProperties properties
    ) {
        this.analyzer = analyzer;
        this.evidenceCollector = evidenceCollector;
        this.recentProblemLog = recentProblemLog;
        this.changeSetStore = changeSetStore;
        this.changeEvidenceBuilder = changeEvidenceBuilder;
        this.analysisRepository = analysisRepository;
        this.objectMapper = objectMapper;
        this.meterRegistry = meterRegistry;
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
        PreparedChanges changes = changeEvidenceBuilder.prepare(
            changeSetStore.load(incident.id()), stackClasses()
        );
        IncidentEvidence evidence = evidenceCollector.collect(incident, changes.evidence());
        String input = write(evidence);
        if (!analysisRepository.reserveCall(incident.id(), properties.maxCallsPerDay())) {
            return new IncidentTaskOutcome.Skipped("daily AI call limit reached", true);
        }
        AnalysisVerifier.Verified verified = AnalysisVerifier.verify(
            available.analyze(input), changes
        );
        analysisRepository.save(
            incident.id(), properties.model(), write(evidence.withoutDiffs()),
            write(verified.analysis()), verified.discarded()
        );
        meterRegistry.counter("waitflow.incident.analysis.discarded")
            .increment(verified.discarded());
        return new IncidentTaskOutcome.Done();
    }

    /** 최근 예외의 호출 위치({@code 클래스.메서드:줄})에서 클래스 이름만 꺼낸다. */
    private Set<String> stackClasses() {
        return recentProblemLog.entries().stream()
            .flatMap(entry -> entry.frames().stream())
            .map(frame -> frame.substring(0, frame.lastIndexOf(':')))
            .map(method -> method.substring(0, method.lastIndexOf('.')))
            .collect(Collectors.toSet());
    }

    public String renderComment(long incidentId) {
        ChangeSet changes = changeSetStore.load(incidentId);
        return analysisRepository.findResult(incidentId)
            .map(this::read)
            .map(analysis -> render(analysis, changes))
            .orElseGet(() ->
                "AI 원인 분석을 완료하지 못했습니다. 지표와 로그를 직접 확인해 주세요."
                    + ChangeText.compared(changes));
    }

    private static String render(IncidentAnalysis analysis, ChangeSet changes) {
        StringBuilder text = new StringBuilder("## AI 원인 분석\n\n")
            .append("> AI가 추정한 내용입니다. 아래 조치는 권고이며 자동으로 실행되지 않습니다.\n\n")
            .append(ChangeText.plain(analysis.summary()))
            .append("\n\n### 원인 후보\n\n");
        if (orEmpty(analysis.likelyCauses()).isEmpty()) {
            text.append("- 수집된 자료만으로는 원인 후보를 좁히지 못했습니다.\n");
        }
        for (Cause cause : orEmpty(analysis.likelyCauses())) {
            text.append("- **").append(confidence(cause.confidence())).append("** ")
                .append(ChangeText.plain(cause.cause()))
                .append("\n  - 근거: ").append(ChangeText.plain(cause.evidence())).append('\n');
        }
        text.append(ChangeText.suspected(orEmpty(analysis.suspectedChanges()), changes));
        text.append("\n### 권고 조치 (사람이 판단해 실행)\n\n");
        for (Recommendation item : orEmpty(analysis.recommendations())) {
            text.append("- [ ] **").append(kind(item.kind())).append("** ")
                .append(ChangeText.plain(item.action()))
                .append("\n  - 이유와 위험: ").append(ChangeText.plain(item.rationale()))
                .append('\n');
        }
        text.append("\n### 추가로 확인할 정보\n\n");
        for (String item : orEmpty(analysis.missingInformation())) {
            text.append("- ").append(ChangeText.plain(item)).append('\n');
        }
        return text.append(ChangeText.compared(changes)).toString();
    }

    private static <T> List<T> orEmpty(List<T> values) {
        return values == null ? List.of() : values;
    }

    static String confidence(Confidence confidence) {
        return switch (confidence) {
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
