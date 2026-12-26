package com.waitflow.incident.task;

import com.waitflow.incident.analysis.IncidentAnalysisService;
import com.waitflow.incident.change.ChangeCollector;
import com.waitflow.incident.config.ConditionalOnIncidentEnabled;
import com.waitflow.incident.config.IncidentProperties;
import com.waitflow.incident.domain.ClaimedIncidentTask;
import com.waitflow.incident.domain.Incident;
import com.waitflow.incident.domain.IncidentTaskStatus;
import com.waitflow.incident.domain.IncidentTaskType;
import com.waitflow.incident.external.GitHubIssueClient;
import com.waitflow.incident.external.GitHubIssueClient.CreatedIssue;
import com.waitflow.incident.external.IncidentNotifier;
import com.waitflow.incident.repository.IncidentRepository;
import com.waitflow.incident.repository.IncidentTaskRepository;
import java.time.Duration;
import java.util.Optional;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnIncidentEnabled
public class IncidentTaskHandler {

    private static final Duration ISSUE_WAIT = Duration.ofSeconds(10);

    private final IncidentRepository incidentRepository;
    private final IncidentTaskRepository taskRepository;
    private final IncidentNotifier notifier;
    private final GitHubIssueClient gitHub;
    private final ChangeCollector changeCollector;
    private final IncidentAnalysisService analysisService;
    private final IncidentProperties properties;

    public IncidentTaskHandler(
        IncidentRepository incidentRepository,
        IncidentTaskRepository taskRepository,
        IncidentNotifier notifier,
        GitHubIssueClient gitHub,
        ChangeCollector changeCollector,
        IncidentAnalysisService analysisService,
        IncidentProperties properties
    ) {
        this.incidentRepository = incidentRepository;
        this.taskRepository = taskRepository;
        this.notifier = notifier;
        this.gitHub = gitHub;
        this.changeCollector = changeCollector;
        this.analysisService = analysisService;
        this.properties = properties;
    }

    public IncidentTaskOutcome handle(ClaimedIncidentTask task) {
        Incident incident = incidentRepository.getById(task.incidentId());
        return switch (task.type()) {
            case NOTIFY_OPENED, NOTIFY_REOPENED, NOTIFY_RESOLVED -> sendNotification(task, incident);
            case CREATE_ISSUE -> createIssue(task, incident);
            case COLLECT_CHANGES -> changeCollector.collect(incident);
            case ANALYZE -> analysisService.analyze(incident);
            case COMMENT_REOPENED -> comment(task, incident, IncidentText.reopened(incident));
            case COMMENT_RESOLVED -> comment(task, incident, IncidentText.resolved(incident));
            case COMMENT_ANALYSIS -> comment(
                task, incident, analysisService.renderComment(incident.id())
            );
        };
    }

    private IncidentTaskOutcome sendNotification(ClaimedIncidentTask task, Incident incident) {
        if (!properties.notification().enabled()) {
            return new IncidentTaskOutcome.Skipped("notification channel is not configured");
        }
        notifier.send(
            incident.incidentKey() + "-" + task.type() + "-" + task.occurrence(),
            IncidentText.notification(task.type(), incident)
        );
        return new IncidentTaskOutcome.Done();
    }

    private IncidentTaskOutcome createIssue(ClaimedIncidentTask task, Incident incident) {
        if (!properties.github().enabled()) {
            return new IncidentTaskOutcome.Skipped("GitHub issue creation is disabled");
        }
        if (incident.issueNumber() != null) {
            return new IncidentTaskOutcome.Done();
        }
        String marker = "waitflow-incident:" + incident.incidentKey();
        // 생성 직후 응답을 잃은 이전 시도가 있을 수 있으므로 재시도할 때는 먼저 찾는다.
        Optional<CreatedIssue> existing = task.attempts() > 1
            ? gitHub.findIssue(marker)
            : Optional.empty();
        CreatedIssue issue = existing.orElseGet(() -> gitHub.createIssue(
            IncidentText.issueTitle(incident),
            IncidentText.issueBody(incident),
            marker
        ));
        incidentRepository.saveIssue(incident.id(), issue.number(), issue.url());
        return new IncidentTaskOutcome.Done();
    }

    private IncidentTaskOutcome comment(
        ClaimedIncidentTask task,
        Incident incident,
        String body
    ) {
        if (!properties.github().enabled()) {
            return new IncidentTaskOutcome.Skipped("GitHub issue creation is disabled");
        }
        if (incident.issueNumber() == null) {
            IncidentTaskStatus creation = taskRepository
                .findStatus(incident.id(), IncidentTaskType.CREATE_ISSUE, 1)
                .orElse(IncidentTaskStatus.FAILED);
            return switch (creation) {
                case PENDING, PROCESSING, DONE ->
                    new IncidentTaskOutcome.Waiting(ISSUE_WAIT, "waiting for the issue");
                case SKIPPED, FAILED -> new IncidentTaskOutcome.Skipped("issue was not created");
            };
        }
        String marker = "waitflow-comment:" + incident.incidentKey()
            + ":" + task.type() + ":" + task.occurrence();
        if (task.attempts() == 1 || !gitHub.hasComment(incident.issueNumber(), marker)) {
            gitHub.addComment(incident.issueNumber(), body, marker);
        }
        return new IncidentTaskOutcome.Done();
    }
}
