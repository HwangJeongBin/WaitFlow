package com.waitflow.incident.change;

import com.waitflow.incident.change.ChangeSet.ChangedFile;
import com.waitflow.incident.change.ChangeSet.Commit;
import com.waitflow.incident.change.ChangeSet.PullRequest;
import com.waitflow.incident.change.ChangeSet.RemovedPullRequest;
import com.waitflow.incident.change.ChangeSet.Status;
import com.waitflow.incident.config.ConditionalOnIncidentEnabled;
import com.waitflow.incident.domain.Incident;
import com.waitflow.incident.external.GitHubChangeClient;
import com.waitflow.incident.external.GitHubChangeClient.CommitSummary;
import com.waitflow.incident.external.GitHubChangeClient.Comparison;
import com.waitflow.incident.external.GitHubChangeClient.MergedPullRequest;
import com.waitflow.incident.external.GitHubChangeClient.PullRequestFiles;
import com.waitflow.incident.task.IncidentTaskException;
import com.waitflow.incident.task.IncidentTaskOutcome;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;

/** 이전 배포와 현재 배포 사이에 병합된 Pull Request만 원인 후보로 모은다. */
@Service
@ConditionalOnIncidentEnabled
public class ChangeCollector {

    private static final int MAX_PULL_REQUESTS = 20;
    private static final int MAX_DEPLOYMENTS = 100;
    private static final Duration TIME_LIMIT = Duration.ofMinutes(2);
    private static final Duration MAX_RETRY_WAIT = Duration.ofMinutes(1);

    private final DeploymentRecorder deploymentRecorder;
    private final DeploymentRepository deploymentRepository;
    private final GitHubChangeClient gitHub;
    private final ChangeSetStore store;

    public ChangeCollector(
        DeploymentRecorder deploymentRecorder,
        DeploymentRepository deploymentRepository,
        GitHubChangeClient gitHub,
        ChangeSetStore store
    ) {
        this.deploymentRecorder = deploymentRecorder;
        this.deploymentRepository = deploymentRepository;
        this.gitHub = gitHub;
        this.store = store;
    }

    public IncidentTaskOutcome collect(Incident incident) {
        try {
            deploymentRecorder.ensureRecorded();
            store.save(incident.id(), find(incident));
            return new IncidentTaskOutcome.Done();
        } catch (IncidentTaskException exception) {
            // 분석은 이 작업이 끝나야 시작하므로 호출 한도가 풀리기를 오래 기다리지 않는다.
            Duration wait = exception.getRetryAfter();
            if (wait != null && wait.compareTo(MAX_RETRY_WAIT) > 0) {
                throw new IncidentTaskException(exception.getMessage(), false, null, exception);
            }
            throw exception;
        }
    }

    private ChangeSet find(Incident incident) {
        String head = incident.gitSha();
        if (head == null) {
            return ChangeSet.empty(Status.VERSION_UNKNOWN, null);
        }
        Deployment atStart = incident.deploymentId() == null ? null
            : deploymentRepository.findById(incident.deploymentId()).orElse(null);
        if (atStart == null) {
            return ChangeSet.empty(Status.FIRST_DEPLOYMENT, head);
        }
        // 배포 전후에 걸친 장애는 어느 버전에서 시작했는지 확실하지 않으므로 두 배포의 변경을 모두 본다.
        boolean boundary = !head.equals(atStart.gitSha());
        List<Deployment> earlier = deploymentRepository.findBefore(atStart.id(), MAX_DEPLOYMENTS);
        String base = earlier.stream()
            .map(Deployment::gitSha)
            .filter(sha -> sha != null)
            .findFirst()
            .orElse(null);
        boolean widened = base != null && earlier.getFirst().gitSha() == null;
        widened |= atStart.gitSha() == null;
        if (boundary && atStart.gitSha() != null) {
            if (base == null) {
                return compare(atStart.gitSha(), head, true, false);
            }
            if (base.equals(head)) {
                // 장애가 시작된 뒤 되돌렸다. 되돌리기 전의 배포에 들어간 변경이 후보다.
                return compare(base, atStart.gitSha(), true, widened);
            }
        }
        if (base == null) {
            return ChangeSet.empty(Status.FIRST_DEPLOYMENT, head);
        }
        return compare(base, head, boundary, widened);
    }

    private ChangeSet compare(String base, String head, boolean boundary, boolean widened) {
        if (base.equals(head)) {
            return new ChangeSet(Status.NO_CHANGE, base, head, boundary, widened, false,
                List.of(), List.of(), List.of());
        }
        long deadline = System.nanoTime() + TIME_LIMIT.toNanos();
        Comparison added = gitHub.compare(base, head);
        Range range = pullRequests(added, deadline);
        boolean historyRemoved =
            "behind".equals(added.status()) || "diverged".equals(added.status());
        List<RemovedPullRequest> removed = historyRemoved
            ? pullRequests(gitHub.compare(head, base), deadline).pullRequests().stream()
                .limit(MAX_PULL_REQUESTS)
                .map(pull -> new RemovedPullRequest(
                    pull.number(), ChangeRedactor.title(pull.title())
                ))
                .toList()
            : List.of();

        List<PullRequest> candidates = new ArrayList<>();
        for (MergedPullRequest pull : range.pullRequests()) {
            if (candidates.size() == MAX_PULL_REQUESTS) {
                break;
            }
            checkTime(deadline);
            candidates.add(withFiles(pull));
        }
        return new ChangeSet(
            "behind".equals(added.status()) ? Status.ROLLED_BACK : Status.COLLECTED,
            base, head, boundary, widened,
            added.truncated() || range.pullRequests().size() > MAX_PULL_REQUESTS,
            candidates, range.direct(), removed
        );
    }

    /**
     * 병합 commit이 구간 안에 있는 Pull Request만 고른다. merge, squash와 rebase 병합 모두 GitHub가
     * {@code merge_commit_sha}에 기본 브랜치의 commit을 기록한다. 최근 병합 순서로 반환한다.
     */
    private Range pullRequests(Comparison comparison, long deadline) {
        Set<String> shas = comparison.commits().stream()
            .map(CommitSummary::sha)
            .collect(Collectors.toSet());
        Map<Integer, MergedPullRequest> found = new LinkedHashMap<>();
        List<Commit> direct = new ArrayList<>();
        for (CommitSummary commit : comparison.commits()) {
            checkTime(deadline);
            List<MergedPullRequest> merged = gitHub.findMergedPullRequests(commit.sha()).stream()
                .filter(pull -> shas.contains(pull.mergeCommitSha()))
                .toList();
            if (merged.isEmpty()) {
                direct.add(new Commit(commit.sha(), ChangeRedactor.title(commit.title())));
            }
            merged.forEach(pull -> found.put(pull.number(), pull));
        }
        return new Range(
            found.values().stream()
                .sorted(Comparator.comparing(MergedPullRequest::mergedAt).reversed())
                .toList(),
            direct
        );
    }

    private PullRequest withFiles(MergedPullRequest pull) {
        PullRequestFiles files = gitHub.findFiles(pull.number());
        return new PullRequest(
            pull.number(),
            ChangeRedactor.title(pull.title()),
            pull.url(),
            pull.mergedAt(),
            files.files().stream()
                .map(file -> new ChangedFile(
                    ChangeRedactor.visible(file.path()),
                    file.status(),
                    file.additions(),
                    file.deletions(),
                    ChangeRedactor.containsSecret(file.patch())
                ))
                .toList(),
            files.truncated()
        );
    }

    private static void checkTime(long deadline) {
        if (System.nanoTime() - deadline > 0) {
            throw new IncidentTaskException("GitHub change lookup took too long", true);
        }
    }

    private record Range(List<MergedPullRequest> pullRequests, List<Commit> direct) {
    }
}
