package com.waitflow.incident.external;

import com.fasterxml.jackson.databind.JsonNode;
import com.waitflow.incident.config.ConditionalOnIncidentEnabled;
import com.waitflow.incident.config.IncidentProperties;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Component;

/** 읽기 전용 token으로 배포 사이의 commit, Pull Request와 diff를 읽는다. */
@Component
@ConditionalOnIncidentEnabled
public class GitHubChangeClient {

    static final int MAX_COMMITS = 50;
    private static final int PAGE_SIZE = 100;
    private static final int MAX_FILE_PAGES = 3;

    private final GitHubApi api;
    private final String token;

    public GitHubChangeClient(GitHubApi api, IncidentProperties properties) {
        this.api = api;
        this.token = properties.github().readToken();
    }

    /** {@code base}에는 없고 {@code head}에 있는 commit. 많으면 최근 것만 남긴다. */
    public Comparison compare(String base, String head) {
        JsonNode first = comparePage(base, head, 1);
        int total = first.path("total_commits").asInt();
        int lastPage = Math.max(1, (total + MAX_COMMITS - 1) / MAX_COMMITS);
        List<CommitSummary> commits = new ArrayList<>();
        for (int page = Math.max(1, lastPage - 1); page <= lastPage; page++) {
            JsonNode source = page == 1 ? first : comparePage(base, head, page);
            for (JsonNode commit : source.path("commits")) {
                String message = commit.path("commit").path("message").asText("");
                commits.add(new CommitSummary(
                    commit.path("sha").asText(), message.lines().findFirst().orElse("")
                ));
            }
        }
        int from = Math.max(0, commits.size() - MAX_COMMITS);
        return new Comparison(
            first.path("status").asText(),
            List.copyOf(commits.subList(from, commits.size())),
            total > MAX_COMMITS
        );
    }

    private JsonNode comparePage(String base, String head, int page) {
        return api.get(token, "/compare/" + base + "..." + head
            + "?per_page=" + MAX_COMMITS + "&page=" + page);
    }

    /** commit과 연결된 Pull Request 중 병합된 것 */
    public List<MergedPullRequest> findMergedPullRequests(String sha) {
        List<MergedPullRequest> found = new ArrayList<>();
        for (JsonNode pull : api.get(token, "/commits/" + sha + "/pulls?per_page=" + PAGE_SIZE)) {
            String mergedAt = pull.path("merged_at").asText("");
            if (pull.path("merged_at").isNull() || mergedAt.isEmpty()) {
                continue;
            }
            found.add(new MergedPullRequest(
                pull.path("number").asInt(),
                pull.path("title").asText(""),
                pull.path("html_url").asText(""),
                OffsetDateTime.parse(mergedAt),
                pull.path("merge_commit_sha").asText("")
            ));
        }
        return found;
    }

    public PullRequestFiles findFiles(int number) {
        List<FilePatch> files = new ArrayList<>();
        for (int page = 1; page <= MAX_FILE_PAGES; page++) {
            JsonNode found = api.get(token, "/pulls/" + number + "/files?per_page="
                + PAGE_SIZE + "&page=" + page);
            for (JsonNode file : found) {
                files.add(new FilePatch(
                    file.path("filename").asText(),
                    file.path("status").asText(),
                    file.path("additions").asInt(),
                    file.path("deletions").asInt(),
                    file.path("patch").asText("")
                ));
            }
            if (found.size() < PAGE_SIZE) {
                return new PullRequestFiles(files, false);
            }
        }
        return new PullRequestFiles(files, true);
    }

    public record Comparison(String status, List<CommitSummary> commits, boolean truncated) {
    }

    public record CommitSummary(String sha, String title) {
    }

    public record MergedPullRequest(
        int number, String title, String url, OffsetDateTime mergedAt, String mergeCommitSha
    ) {
    }

    public record PullRequestFiles(List<FilePatch> files, boolean truncated) {
    }

    /** {@code patch}가 비어 있으면 GitHub가 diff를 생략한 파일이다. */
    public record FilePatch(
        String path, String status, int additions, int deletions, String patch
    ) {
    }
}
