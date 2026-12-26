package com.waitflow.incident.change;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.waitflow.incident.change.ChangeSet.ChangedFile;
import com.waitflow.incident.change.ChangeSet.PullRequest;
import com.waitflow.incident.change.ChangeSet.Status;
import com.waitflow.incident.external.GitHubChangeClient;
import com.waitflow.incident.external.GitHubChangeClient.FilePatch;
import com.waitflow.incident.external.GitHubChangeClient.PullRequestFiles;
import com.waitflow.incident.task.IncidentTaskException;
import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

class ChangeEvidenceBuilderTest {

    private static final String PATCH = "@@ -1 +1 @@\n-old\n+new";

    private final GitHubChangeClient gitHub = mock(GitHubChangeClient.class);
    private final ChangeEvidenceBuilder builder = new ChangeEvidenceBuilder(gitHub);

    @Test
    void sendsNumberedDiffsAndRemembersTheLinesThatWereSent() {
        PreparedChanges prepared = prepare(patch("src/main/java/A.java", PATCH));

        ChangeEvidence.File file = onlyFile(prepared);
        assertThat(file.diff()).contains("-1: old", "+1: new");
        assertThat(file.diffSha256()).hasSize(64);
        assertThat(prepared.showed(1, "src/main/java/A.java", 1)).isTrue();
        assertThat(prepared.showed(1, "src/main/java/A.java", 2)).isFalse();
        assertThat(prepared.showed(2, "src/main/java/A.java", 1)).isFalse();
    }

    @Test
    void dropsTheDiffTextButKeepsItsHashForStorage() {
        PreparedChanges prepared = prepare(patch("src/main/java/A.java", PATCH));

        ChangeEvidence.File stored = prepared.evidence().withoutDiffs()
            .pullRequests().getFirst().files().getFirst();

        assertThat(stored.diff()).isNull();
        assertThat(stored.diffSha256()).isEqualTo(onlyFile(prepared).diffSha256());
    }

    @Test
    void leavesOutFilesThatMayHoldSecrets() {
        assertOmitted(patch("infra/.env", PATCH), "비밀값이 들어갈 수 있는 파일");
        assertOmitted(
            patch("src/main/java/A.java", PATCH + "\n+ghp_" + "a".repeat(36)),
            "비밀값으로 보이는 문자열이 있음"
        );
    }

    @Test
    void leavesOutFilesThatAreTooLargeOrHaveNoDiff() {
        assertOmitted(
            patch("src/main/java/A.java", "@@ -1 +1 @@\n+" + "가".repeat(3000)),
            "파일 하나의 크기 한도를 넘음"
        );
        assertOmitted(patch("image.png", ""), "GitHub가 diff를 제공하지 않음");
    }

    @Test
    void keepsTheCandidateWhenTheDiffCannotBeRead() {
        when(gitHub.findFiles(anyInt())).thenThrow(new IncidentTaskException("down", true));

        PreparedChanges prepared = builder.prepare(
            changes(patch("src/main/java/A.java", PATCH)), List.of()
        );

        assertThat(onlyFile(prepared).diffOmittedBecause())
            .isEqualTo("GitHub에서 diff를 가져오지 못함");
    }

    @Test
    void fillsTheTotalLimitStartingWithFilesInTheStackTrace() {
        String large = "@@ -1 +1 @@\n+" + "a".repeat(7000);
        FilePatch[] files = IntStream.range(0, 20)
            .mapToObj(index -> patch("src/main/java/com/waitflow/F" + index + ".java", large))
            .toArray(FilePatch[]::new);
        when(gitHub.findFiles(1)).thenReturn(new PullRequestFiles(List.of(files), false));

        List<ChangeEvidence.File> sent = builder
            .prepare(changes(files), List.of("com.waitflow.F19$Inner"))
            .evidence().pullRequests().getFirst().files();

        assertThat(sent.getLast().diff()).isNotNull();
        assertThat(sent.get(18).diffOmittedBecause()).isEqualTo("전체 크기 한도를 넘음");
        assertThat(sent.stream().filter(file -> file.diff() != null)
            .mapToInt(file -> file.diff().getBytes(StandardCharsets.UTF_8).length).sum())
            .isLessThanOrEqualTo(100 * 1024);
    }

    @Test
    void ordersFilesByHowLikelyTheyExplainTheIncident() {
        List<String> stack = List.of("com.waitflow.slot.SlotService");

        assertThat(ChangeEvidenceBuilder.priority(
            "src/main/java/com/waitflow/slot/SlotService.java", stack)).isZero();
        assertThat(ChangeEvidenceBuilder.priority(
            "src/main/resources/application.yml", stack)).isEqualTo(1);
        assertThat(ChangeEvidenceBuilder.priority(
            "src/main/java/com/waitflow/Other.java", stack)).isEqualTo(2);
        assertThat(ChangeEvidenceBuilder.priority(
            "src/test/java/com/waitflow/OtherTest.java", stack)).isEqualTo(3);
    }

    private void assertOmitted(FilePatch file, String reason) {
        PreparedChanges prepared = prepare(file);
        assertThat(onlyFile(prepared).diff()).isNull();
        assertThat(onlyFile(prepared).diffOmittedBecause()).isEqualTo(reason);
        assertThat(prepared.showed(1, file.path(), 1)).isFalse();
    }

    private PreparedChanges prepare(FilePatch file) {
        when(gitHub.findFiles(1)).thenReturn(new PullRequestFiles(List.of(file), false));
        return builder.prepare(changes(file), List.of());
    }

    private static ChangeEvidence.File onlyFile(PreparedChanges prepared) {
        return prepared.evidence().pullRequests().getFirst().files().getFirst();
    }

    private static FilePatch patch(String path, String patch) {
        return new FilePatch(path, "modified", 1, 1, patch);
    }

    private static ChangeSet changes(FilePatch... files) {
        List<ChangedFile> changed = Arrays.stream(files)
            .map(file -> new ChangedFile(file.path(), file.status(), 1, 1, false))
            .toList();
        return new ChangeSet(
            Status.COLLECTED, "a".repeat(40), "b".repeat(40), false, false, false,
            List.of(new PullRequest(
                1, "제목", "https://github.test/pull/1", OffsetDateTime.now(), changed, false
            )),
            List.of(), List.of()
        );
    }
}
