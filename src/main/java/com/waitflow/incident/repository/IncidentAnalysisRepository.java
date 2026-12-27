package com.waitflow.incident.repository;

import com.waitflow.incident.config.ConditionalOnIncidentEnabled;
import com.waitflow.incident.config.IncidentDatabaseConfiguration;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
@ConditionalOnIncidentEnabled
public class IncidentAnalysisRepository {

    private final JdbcClient jdbcClient;

    public IncidentAnalysisRepository(
        @Qualifier(IncidentDatabaseConfiguration.JDBC_CLIENT) JdbcClient jdbcClient
    ) {
        this.jdbcClient = jdbcClient;
    }

    public Optional<String> findResult(long incidentId) {
        return jdbcClient.sql("SELECT result FROM incident_analyses WHERE incident_id = :id")
            .param("id", incidentId)
            .query(String.class)
            .optional();
    }

    public void save(
        long incidentId, String model, String evidence, String result, int discardedChanges
    ) {
        jdbcClient.sql("""
            INSERT INTO incident_analyses (
                incident_id, model, evidence, result, discarded_changes
            ) VALUES (:incidentId, :model, :evidence, :result, :discardedChanges)
            ON CONFLICT (incident_id) DO NOTHING
            """)
            .param("incidentId", incidentId)
            .param("model", model)
            .param("evidence", evidence)
            .param("result", result)
            .param("discardedChanges", discardedChanges)
            .update();
    }

    /** 최근 24시간 호출이 한도 미만일 때만 호출 1건을 예약한다. 실패한 호출도 한도에 포함된다. */
    @Transactional(IncidentDatabaseConfiguration.TRANSACTION_MANAGER)
    public boolean reserveCall(long incidentId, int maxCallsPerDay) {
        jdbcClient.sql("""
            SELECT 1 FROM (
                SELECT pg_advisory_xact_lock(hashtextextended('incident-ai-calls', 0))
            ) AS locked
            """)
            .query(Integer.class)
            .single();
        return jdbcClient.sql("""
            INSERT INTO incident_ai_calls (incident_id)
            SELECT :incidentId
            WHERE (
                SELECT count(*) FROM incident_ai_calls
                WHERE called_at > CURRENT_TIMESTAMP - INTERVAL '24 hours'
            ) < :maxCalls
            """)
            .param("incidentId", incidentId)
            .param("maxCalls", maxCallsPerDay)
            .update() == 1;
    }
}
