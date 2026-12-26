package com.waitflow.incident.change;

import java.time.OffsetDateTime;
import java.util.List;

/** 이전 배포와 현재 배포 사이의 변경. Database에 저장되므로 diff를 담지 않는다. */
public record ChangeSet(
    Status status,
    String baseSha,
    String headSha,
    boolean deploymentBoundary,
    boolean rangeWidened,
    boolean truncated,
    List<PullRequest> pullRequests,
    List<Commit> commitsWithoutPullRequest,
    List<RemovedPullRequest> removedPullRequests
) {

    public enum Status {
        COLLECTED("이전 배포와 현재 배포 사이의 변경을 비교했습니다."),
        ROLLED_BACK("이전 버전으로 되돌린 배포라 새로 들어온 변경이 없습니다."),
        NO_CHANGE("이전 배포와 버전이 같아 새로 들어온 변경이 없습니다."),
        FIRST_DEPLOYMENT("비교할 이전 배포 기록이 없습니다."),
        VERSION_UNKNOWN("실행 중인 버전을 알 수 없어 변경을 비교하지 못했습니다."),
        UNAVAILABLE("GitHub에서 변경 목록을 가져오지 못했습니다."),
        DISABLED("변경 비교가 설정되지 않았습니다.");

        private final String description;

        Status(String description) {
            this.description = description;
        }

        public String description() {
            return description;
        }
    }

    public static ChangeSet empty(Status status, String headSha) {
        return new ChangeSet(
            status, null, headSha, false, false, false, List.of(), List.of(), List.of()
        );
    }

    public record PullRequest(
        int number,
        String title,
        String url,
        OffsetDateTime mergedAt,
        List<ChangedFile> files,
        boolean filesTruncated
    ) {
    }

    /** {@code secretFound}면 diff에 비밀값 형식이 있어 AI에 보내지 않는다. */
    public record ChangedFile(
        String path,
        String status,
        int additions,
        int deletions,
        boolean secretFound
    ) {
    }

    public record Commit(String sha, String title) {
    }

    public record RemovedPullRequest(int number, String title) {
    }
}
