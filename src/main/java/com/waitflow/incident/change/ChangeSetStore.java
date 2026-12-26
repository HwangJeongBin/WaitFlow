package com.waitflow.incident.change;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.waitflow.incident.change.ChangeSet.Status;
import com.waitflow.incident.config.ConditionalOnIncidentEnabled;
import com.waitflow.incident.config.IncidentProperties;
import com.waitflow.incident.repository.IncidentRepository;
import com.waitflow.incident.task.IncidentTaskException;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnIncidentEnabled
public class ChangeSetStore {

    private final IncidentRepository incidentRepository;
    private final ObjectMapper objectMapper;
    private final boolean enabled;

    public ChangeSetStore(
        IncidentRepository incidentRepository,
        ObjectMapper objectMapper,
        IncidentProperties properties
    ) {
        this.incidentRepository = incidentRepository;
        this.objectMapper = objectMapper;
        this.enabled = properties.github().changesEnabled();
    }

    void save(long incidentId, ChangeSet changes) {
        try {
            incidentRepository.saveChanges(incidentId, objectMapper.writeValueAsString(changes));
        } catch (JsonProcessingException exception) {
            throw new IncidentTaskException(
                "Incident changes serialization failed", false, null, exception
            );
        }
    }

    /** 모으지 못했거나 읽을 수 없어도 분석을 막지 않도록 이유만 담아 반환한다. */
    public ChangeSet load(long incidentId) {
        return incidentRepository.findChanges(incidentId)
            .map(this::read)
            .orElseGet(() -> ChangeSet.empty(
                enabled ? Status.UNAVAILABLE : Status.DISABLED, null
            ));
    }

    private ChangeSet read(String json) {
        try {
            return objectMapper.readValue(json, ChangeSet.class);
        } catch (JsonProcessingException exception) {
            return ChangeSet.empty(Status.UNAVAILABLE, null);
        }
    }
}
