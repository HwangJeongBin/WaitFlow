package com.waitflow.incident.analysis;

import com.waitflow.incident.analysis.IncidentAnalysis.ChangeLocation;
import com.waitflow.incident.analysis.IncidentAnalysis.SuspectedChange;
import com.waitflow.incident.change.ChangeSet;
import com.waitflow.incident.change.ChangeSet.ChangedFile;
import com.waitflow.incident.change.ChangeSet.PullRequest;
import com.waitflow.incident.change.ChangeSet.Status;
import com.waitflow.incident.task.IncidentText;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/** 분석 댓글 중 변경에 관한 부분. 제목과 링크는 AI의 답이 아니라 저장한 후보에서 가져온다. */
final class ChangeText {

    private static final int SHORT_SHA = 7;

    private ChangeText() {
    }

    /** AI와 외부 자료의 문장이 다른 Issue를 가리키거나 링크가 되지 않게 한다. */
    static String plain(String text) {
        return IncidentText.plain(text)
            .replaceAll("#(?=\\d)", "#\u200B")
            .replaceAll("(?i)(https?|ftp)://", "$1:\u200B//")
            .replaceAll("(?i)\\bwww\\.", "www\u200B.");
    }

    static String suspected(List<SuspectedChange> suspected, ChangeSet changes) {
        if (changes.status() == Status.DISABLED) {
            return "";
        }
        StringBuilder text = new StringBuilder("\n### 의심 PR\n\n");
        if (suspected.isEmpty()) {
            return text.append("- 원인 불명: 지목할 근거가 있는 PR 없음\n").toString();
        }
        Map<Integer, PullRequest> candidates = changes.pullRequests().stream()
            .collect(Collectors.toMap(PullRequest::number, Function.identity()));
        for (SuspectedChange change : suspected) {
            PullRequest pull = candidates.get(change.prNumber());
            if (pull == null) {
                continue;
            }
            text.append("- **")
                .append(IncidentAnalysisService.confidence(change.confidence()))
                .append("** ").append(link(pull))
                .append("\n  - 이유: ").append(plain(change.reason())).append('\n');
            for (ChangeLocation location : change.locations()) {
                text.append("  - 근거: ").append(code(location.path()
                        + (location.line() > 0 ? ":" + location.line() : "")))
                    .append(' ').append(plain(location.explanation())).append('\n');
            }
            text.append("  - 확인 방법: ").append(plain(change.verification()))
                .append("\n  - 되돌리기: ").append(plain(change.revertAdvice())).append('\n');
        }
        return text.toString();
    }

    static String compared(ChangeSet changes) {
        if (changes.status() == Status.DISABLED) {
            return "";
        }
        StringBuilder text = new StringBuilder("\n\n### 비교한 변경\n\n- ")
            .append(changes.status().description()).append('\n');
        if (changes.baseSha() != null) {
            text.append("- 버전: ").append(code(shortSha(changes.baseSha()))).append("부터 ")
                .append(code(shortSha(changes.headSha()))).append("까지\n");
        }
        if (changes.deploymentBoundary()) {
            text.append("- 배포 경계: 장애가 시작된 버전과 기록한 버전이 달라 확신을 낮췄습니다.\n");
        }
        if (changes.rangeWidened()) {
            text.append("- 직전 배포의 버전을 알 수 없어 더 앞의 배포부터 비교했습니다.\n");
        }
        if (changes.truncated()) {
            text.append("- 변경이 많아 최근 것만 비교했습니다.\n");
        }
        if (!changes.pullRequests().isEmpty()) {
            text.append("- 후보 PR ").append(changes.pullRequests().size()).append("개: ")
                .append(changes.pullRequests().stream()
                    .map(ChangeText::link).collect(Collectors.joining(", ")))
                .append('\n');
        }
        if (!changes.commitsWithoutPullRequest().isEmpty()) {
            text.append("- PR 없이 들어간 변경 ")
                .append(changes.commitsWithoutPullRequest().size()).append("건\n");
        }
        if (!changes.removedPullRequests().isEmpty()) {
            text.append("- 이전 배포에는 있었으나 빠진 PR: ")
                .append(changes.removedPullRequests().stream()
                    .map(pull -> pull.number() + "번 " + plain(pull.title()))
                    .collect(Collectors.joining(", ")))
                .append('\n');
        }
        List<String> secrets = changes.pullRequests().stream()
            .flatMap(pull -> pull.files().stream())
            .filter(ChangedFile::secretFound)
            .map(file -> code(file.path()))
            .distinct()
            .toList();
        if (!secrets.isEmpty()) {
            text.append("- 비밀값으로 보이는 문자열이 있어 AI에 보내지 않은 파일: ")
                .append(String.join(", ", secrets)).append('\n');
        }
        return text.toString();
    }

    private static String link(PullRequest pull) {
        return "[PR " + pull.number() + "](" + pull.url() + ") " + plain(pull.title());
    }

    private static String code(String text) {
        return "`" + text.replaceAll("[`\\r\\n]", "") + "`";
    }

    private static String shortSha(String sha) {
        return sha.substring(0, SHORT_SHA);
    }
}
