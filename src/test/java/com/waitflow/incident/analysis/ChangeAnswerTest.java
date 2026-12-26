package com.waitflow.incident.analysis;

import static org.assertj.core.api.Assertions.assertThat;

import com.waitflow.incident.analysis.IncidentAnalysis.ActionKind;
import com.waitflow.incident.analysis.IncidentAnalysis.ChangeLocation;
import com.waitflow.incident.analysis.IncidentAnalysis.Confidence;
import com.waitflow.incident.analysis.IncidentAnalysis.Recommendation;
import com.waitflow.incident.analysis.IncidentAnalysis.SuspectedChange;
import com.waitflow.incident.change.ChangeSet;
import com.waitflow.incident.change.ChangeSet.ChangedFile;
import com.waitflow.incident.change.ChangeSet.PullRequest;
import com.waitflow.incident.change.ChangeSet.RemovedPullRequest;
import com.waitflow.incident.change.ChangeSet.Status;
import com.waitflow.incident.change.PreparedChanges;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** AI의 답을 보낸 자료와 대조하는 부분과 그 결과를 댓글 문장으로 바꾸는 부분. */
class ChangeAnswerTest {

    private static final String PATH = "src/main/java/A.java";

    @Test
    void keepsAnswersThatPointAtTheMaterialThatWasSent() {
        var verified = verify(false, suspect(7, Confidence.HIGH, new ChangeLocation(PATH, 3, "설명")));

        assertThat(verified.discarded()).isZero();
        assertThat(verified.analysis().suspectedChanges()).singleElement().satisfies(change -> {
            assertThat(change.prNumber()).isEqualTo(7);
            assertThat(change.confidence()).isEqualTo(Confidence.HIGH);
            assertThat(change.locations().getFirst().line()).isEqualTo(3);
        });
    }

    @Test
    void discardsPullRequestsAndFilesThatWereNotCandidates() {
        var verified = verify(false,
            suspect(99, Confidence.HIGH, new ChangeLocation(PATH, 3, "없는 PR")),
            suspect(7, Confidence.HIGH, new ChangeLocation("src/main/java/None.java", 3, "없는 파일"))
        );

        assertThat(verified.analysis().suspectedChanges()).isEmpty();
        assertThat(verified.discarded()).isEqualTo(3); // PR 1건, 파일 1건, 근거가 없어진 PR 1건
        assertThat(ChangeText.suspected(verified.analysis().suspectedChanges(), changes(false)))
            .contains("원인 불명");
    }

    @Test
    void removesALineNumberThatWasNotSent() {
        var verified = verify(false, suspect(7, Confidence.LOW, new ChangeLocation(PATH, 500, "줄")));

        assertThat(verified.discarded()).isEqualTo(1);
        assertThat(verified.analysis().suspectedChanges().getFirst().locations().getFirst().line())
            .isZero();
    }

    @Test
    void lowersConfidenceWhenTheIncidentSpansADeployment() {
        var verified = verify(true, suspect(7, Confidence.HIGH, new ChangeLocation(PATH, 3, "설명")));

        assertThat(verified.analysis().suspectedChanges().getFirst().confidence())
            .isEqualTo(Confidence.MEDIUM);
    }

    @Test
    void removesUnknownPullRequestsFromSentencesAndAcceptsMissingFields() {
        IncidentAnalysis answer = new IncidentAnalysis(
            "PR 99와 #7, PR 5를 확인", null, null,
            List.of(new Recommendation(ActionKind.ROLLBACK, "pull request 98 되돌리기", null)),
            null
        );

        IncidentAnalysis verified = AnalysisVerifier.verify(answer, prepared(false)).analysis();

        assertThat(verified.summary()).isEqualTo("(후보에 없는 PR)와 #7, PR 5를 확인");
        assertThat(verified.recommendations().getFirst().action()).isEqualTo("(후보에 없는 PR) 되돌리기");
        assertThat(verified.recommendations().getFirst().rationale()).isEmpty();
        assertThat(verified.likelyCauses()).isEmpty();
        assertThat(verified.suspectedChanges()).isEmpty();
    }

    @Test
    void writesTitlesAndLinksFromTheCandidatesOnly() {
        String text = ChangeText.suspected(List.of(suspect(7, Confidence.HIGH,
            new ChangeLocation(PATH, 3, "https://evil.test 참고, #1"))), changes(false));

        assertThat(text)
            .contains("**가능성 높음** [PR 7](https://github.test/pull/7) 예약 순서 변경")
            .contains("`" + PATH + ":3`")
            .contains("확인 방법: 확인", "되돌리기: 권고")
            .doesNotContain("https://evil.test", "#1");
    }

    @Test
    void describesTheComparedRange() {
        assertThat(ChangeText.compared(changes(true)))
            .contains("`aaaaaaa`부터 `bbbbbbb`까지", "배포 경계", "후보 PR 1개", "5번 빠진 변경");
        assertThat(ChangeText.compared(ChangeSet.empty(Status.FIRST_DEPLOYMENT, "b".repeat(40))))
            .contains("비교할 이전 배포 기록이 없습니다.");
        assertThat(ChangeText.compared(ChangeSet.empty(Status.DISABLED, null))).isEmpty();
    }

    private static AnalysisVerifier.Verified verify(boolean boundary, SuspectedChange... suspected) {
        return AnalysisVerifier.verify(
            new IncidentAnalysis("요약", List.of(), List.of(), List.of(), List.of(suspected)),
            prepared(boundary)
        );
    }

    private static SuspectedChange suspect(int number, Confidence confidence, ChangeLocation at) {
        return new SuspectedChange(number, confidence, "이유", List.of(at), "확인", "권고");
    }

    private static PreparedChanges prepared(boolean boundary) {
        return new PreparedChanges(
            changes(boundary), null, Map.of(7, Map.of(PATH, Set.of(1, 2, 3)))
        );
    }

    private static ChangeSet changes(boolean boundary) {
        return new ChangeSet(
            Status.COLLECTED, "a".repeat(40), "b".repeat(40), boundary, false, false,
            List.of(new PullRequest(
                7, "예약 순서 변경", "https://github.test/pull/7", OffsetDateTime.now(),
                List.of(new ChangedFile(PATH, "modified", 1, 1, false)), false
            )),
            List.of(),
            List.of(new RemovedPullRequest(5, "빠진 변경"))
        );
    }
}
