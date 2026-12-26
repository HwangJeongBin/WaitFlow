package com.waitflow.incident.change;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.OffsetDateTime;
import java.util.List;

/** AI에 보내는 변경 자료. Database에는 {@link #withoutDiffs()}만 저장한다. */
public record ChangeEvidence(
    String notice,
    String status,
    String fromVersion,
    String toVersion,
    boolean deploymentBoundary,
    boolean rangeWidened,
    boolean truncated,
    List<PullRequest> pullRequests,
    List<ChangeSet.Commit> commitsWithoutPullRequest,
    List<ChangeSet.RemovedPullRequest> removedPullRequests
) {

    public ChangeEvidence withoutDiffs() {
        return new ChangeEvidence(
            notice, status, fromVersion, toVersion, deploymentBoundary, rangeWidened, truncated,
            pullRequests.stream()
                .map(pull -> new PullRequest(
                    pull.number(), pull.title(), pull.mergedAt(),
                    pull.files().stream().map(File::withoutDiff).toList()
                ))
                .toList(),
            commitsWithoutPullRequest, removedPullRequests
        );
    }

    public record PullRequest(
        int number, String title, OffsetDateTime mergedAt, List<File> files
    ) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record File(
        String path,
        String status,
        int additions,
        int deletions,
        String diff,
        String diffSha256,
        String diffOmittedBecause
    ) {

        private File withoutDiff() {
            return new File(
                path, status, additions, deletions, null, diffSha256, diffOmittedBecause
            );
        }
    }
}
