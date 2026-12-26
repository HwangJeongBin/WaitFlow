package com.waitflow.incident.analysis;

import com.waitflow.incident.change.ChangeEvidence;
import com.waitflow.incident.config.ConditionalOnIncidentEnabled;
import com.waitflow.incident.domain.Incident;
import com.waitflow.incident.repository.IncidentRepository;
import com.waitflow.incident.signal.RecentProblemLog;
import io.micrometer.core.instrument.Measurement;
import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.springframework.boot.actuate.health.CompositeHealth;
import org.springframework.boot.actuate.health.HealthComponent;
import org.springframework.boot.actuate.health.HealthEndpoint;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnIncidentEnabled
public class IncidentEvidenceCollector {

    private static final int MAX_METRICS = 300;
    private static final int PREVIOUS_INCIDENTS = 5;
    private static final List<String> METRIC_PREFIXES = List.of(
        "waitflow.notification.",
        "waitflow.reservation.",
        "waitflow.slot.",
        "hikaricp.connections",
        "http.server.requests",
        "rabbitmq.",
        "jvm.threads.live",
        "process.cpu.usage",
        "system.cpu.usage"
    );

    private final MeterRegistry meterRegistry;
    private final HealthEndpoint healthEndpoint;
    private final IncidentRepository incidentRepository;
    private final RecentProblemLog recentProblemLog;

    public IncidentEvidenceCollector(
        MeterRegistry meterRegistry,
        HealthEndpoint healthEndpoint,
        IncidentRepository incidentRepository,
        RecentProblemLog recentProblemLog
    ) {
        this.meterRegistry = meterRegistry;
        this.healthEndpoint = healthEndpoint;
        this.incidentRepository = incidentRepository;
        this.recentProblemLog = recentProblemLog;
    }

    public IncidentEvidence collect(Incident incident, ChangeEvidence changes) {
        return new IncidentEvidence(
            new IncidentEvidence.Alert(
                incident.alertName(),
                incident.severity(),
                incident.component(),
                incident.summary(),
                incident.description(),
                incident.status().name(),
                incident.startedAt(),
                incident.resolvedAt()
            ),
            OffsetDateTime.now(ZoneOffset.UTC),
            health(),
            metrics(),
            recentProblemLog.entries(),
            incidentRepository.findPreviousByAlertName(
                    incident.alertName(), incident.id(), PREVIOUS_INCIDENTS
                ).stream()
                .map(previous -> new IncidentEvidence.PreviousIncident(
                    previous.startedAt(), previous.resolvedAt(), previous.occurrence()
                ))
                .toList(),
            changes
        );
    }

    private Map<String, String> health() {
        Map<String, String> statuses = new TreeMap<>();
        HealthComponent health = healthEndpoint.health();
        statuses.put("application", health.getStatus().getCode());
        if (health instanceof CompositeHealth composite && composite.getComponents() != null) {
            composite.getComponents().forEach(
                (name, component) -> statuses.put(name, component.getStatus().getCode())
            );
        }
        return statuses;
    }

    private Map<String, Double> metrics() {
        Map<String, Double> values = new TreeMap<>();
        for (Meter meter : meterRegistry.getMeters()) {
            String name = meter.getId().getName();
            String uri = meter.getId().getTag("uri");
            if (METRIC_PREFIXES.stream().noneMatch(name::startsWith)
                || (uri != null && uri.startsWith("/actuator"))) {
                continue;
            }
            StringBuilder key = new StringBuilder(name);
            meter.getId().getTags().stream()
                .filter(tag -> !"application".equals(tag.getKey()))
                .forEach(tag -> key.append(' ').append(tag.getKey()).append('=')
                    .append(tag.getValue()));
            for (Measurement measurement : meter.measure()) {
                double value = measurement.getValue();
                if (values.size() < MAX_METRICS && Double.isFinite(value)) {
                    values.put(
                        key + " " + measurement.getStatistic().getTagValueRepresentation(), value
                    );
                }
            }
        }
        return values;
    }
}
