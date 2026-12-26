package com.waitflow.incident.analysis;

import com.waitflow.incident.analysis.IncidentAnalysis.Cause;
import com.waitflow.incident.analysis.IncidentAnalysis.ChangeLocation;
import com.waitflow.incident.analysis.IncidentAnalysis.Confidence;
import com.waitflow.incident.analysis.IncidentAnalysis.Recommendation;
import com.waitflow.incident.analysis.IncidentAnalysis.SuspectedChange;
import com.waitflow.incident.change.ChangeSet;
import com.waitflow.incident.change.ChangeSet.ChangedFile;
import com.waitflow.incident.change.PreparedChanges;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** AI의 답에서 보낸 자료에 없는 Pull Request, 파일과 줄을 버린다. 나머지 답은 남긴다. */
final class AnalysisVerifier {

    private static final int MAX_SUSPECTED = 3;
    private static final String UNKNOWN_PULL_REQUEST = "(후보에 없는 PR)";
    private static final Pattern PULL_REQUEST = Pattern.compile(
        "(?i)(?:\\bPR[ \\t]*(?:번호)?[ \\t]*#?|\\bpull requests?[ \\t]*#?|\\bGH-|#)(\\d{1,9})(?!\\d)"
    );

    private final PreparedChanges prepared;
    private final Map<Integer, Set<String>> paths = new HashMap<>();
    private final Set<Integer> known = new HashSet<>();
    private int discarded;

    private AnalysisVerifier(PreparedChanges prepared) {
        this.prepared = prepared;
        ChangeSet changes = prepared.changes();
        changes.pullRequests().forEach(pull -> paths.put(
            pull.number(),
            pull.files().stream().map(ChangedFile::path).collect(Collectors.toSet())
        ));
        known.addAll(paths.keySet());
        changes.removedPullRequests().forEach(pull -> known.add(pull.number()));
    }

    static Verified verify(IncidentAnalysis analysis, PreparedChanges prepared) {
        AnalysisVerifier verifier = new AnalysisVerifier(prepared);
        IncidentAnalysis verified = verifier.verify(analysis);
        return new Verified(verified, verifier.discarded);
    }

    private IncidentAnalysis verify(IncidentAnalysis analysis) {
        return new IncidentAnalysis(
            text(analysis.summary()),
            orEmpty(analysis.likelyCauses()).stream()
                .map(cause -> new Cause(
                    text(cause.cause()), cause.confidence(), text(cause.evidence())
                ))
                .toList(),
            orEmpty(analysis.missingInformation()).stream().map(this::text).toList(),
            orEmpty(analysis.recommendations()).stream()
                .map(item -> new Recommendation(
                    item.kind(), text(item.action()), text(item.rationale())
                ))
                .toList(),
            suspected(orEmpty(analysis.suspectedChanges()))
        );
    }

    private List<SuspectedChange> suspected(List<SuspectedChange> answers) {
        List<SuspectedChange> kept = new ArrayList<>();
        Set<Integer> seen = new HashSet<>();
        for (SuspectedChange answer : answers) {
            List<ChangeLocation> locations = paths.containsKey(answer.prNumber())
                ? locations(answer)
                : List.of();
            if (locations.isEmpty() || kept.size() == MAX_SUSPECTED
                || !seen.add(answer.prNumber())) {
                discarded++;
                continue;
            }
            kept.add(new SuspectedChange(
                answer.prNumber(),
                confidence(answer.confidence()),
                text(answer.reason()),
                locations,
                text(answer.verification()),
                text(answer.revertAdvice())
            ));
        }
        return kept;
    }

    private List<ChangeLocation> locations(SuspectedChange answer) {
        List<ChangeLocation> kept = new ArrayList<>();
        for (ChangeLocation location : orEmpty(answer.locations())) {
            if (!paths.get(answer.prNumber()).contains(location.path())) {
                discarded++;
                continue;
            }
            int line = location.line();
            if (line != 0 && !prepared.showed(answer.prNumber(), location.path(), line)) {
                discarded++;
                line = 0;
            }
            kept.add(new ChangeLocation(location.path(), line, text(location.explanation())));
        }
        return kept;
    }

    private Confidence confidence(Confidence answered) {
        boolean uncertainVersion = prepared.changes().deploymentBoundary();
        return uncertainVersion && answered == Confidence.HIGH ? Confidence.MEDIUM : answered;
    }

    /** 문장 속에서 후보가 아닌 Pull Request를 가리키는 표현을 지운다. */
    private String text(String value) {
        if (value == null) {
            return "";
        }
        return PULL_REQUEST.matcher(value).replaceAll(match ->
            known.contains(Integer.valueOf(match.group(1)))
                ? Matcher.quoteReplacement(match.group())
                : UNKNOWN_PULL_REQUEST);
    }

    private static <T> List<T> orEmpty(List<T> values) {
        return values == null ? List.of() : values;
    }

    record Verified(IncidentAnalysis analysis, int discarded) {
    }
}
