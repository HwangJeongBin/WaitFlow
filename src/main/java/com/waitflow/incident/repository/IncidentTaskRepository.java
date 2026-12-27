package com.waitflow.incident.repository;

import com.waitflow.incident.config.ConditionalOnIncidentEnabled;
import com.waitflow.incident.config.IncidentDatabaseConfiguration;
import com.waitflow.incident.domain.ClaimedIncidentTask;
import com.waitflow.incident.domain.IncidentTaskStatus;
import com.waitflow.incident.domain.IncidentTaskType;
import java.time.Duration;
import java.util.Collection;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** 시각 비교는 인스턴스 시계 차이를 피하기 위해 모두 Database 시계를 사용한다. */
@Repository
@ConditionalOnIncidentEnabled
public class IncidentTaskRepository {

    private static final int MAX_DETAIL_LENGTH = 500;

    private final JdbcClient jdbcClient;

    public IncidentTaskRepository(
        @Qualifier(IncidentDatabaseConfiguration.JDBC_CLIENT) JdbcClient jdbcClient
    ) {
        this.jdbcClient = jdbcClient;
    }

    public void enqueue(long incidentId, IncidentTaskType type, int occurrence) {
        jdbcClient.sql("""
            INSERT INTO incident_tasks (incident_id, type, occurrence)
            VALUES (:incidentId, :type, :occurrence)
            ON CONFLICT (incident_id, type, occurrence) DO NOTHING
            """)
            .param("incidentId", incidentId)
            .param("type", type.name())
            .param("occurrence", occurrence)
            .update();
    }

    /** Database 밖에서 이미 끝낸 작업을 완료 상태로 남겨 다시 실행되지 않게 한다. */
    public void recordDone(
        long incidentId,
        IncidentTaskType type,
        int occurrence,
        String detail
    ) {
        jdbcClient.sql("""
            INSERT INTO incident_tasks (
                incident_id, type, occurrence, status, detail, finished_at
            ) VALUES (:incidentId, :type, :occurrence, 'DONE', :detail, CURRENT_TIMESTAMP)
            ON CONFLICT (incident_id, type, occurrence) DO NOTHING
            """)
            .param("incidentId", incidentId)
            .param("type", type.name())
            .param("occurrence", occurrence)
            .param("detail", limit(detail))
            .update();
    }

    /** 대기 중이거나 lease가 끝난 작업 1건을 점유한다. */
    public Optional<ClaimedIncidentTask> claimNext(
        Collection<IncidentTaskType> types,
        Duration lease
    ) {
        return jdbcClient.sql("""
            UPDATE incident_tasks
            SET status = 'PROCESSING',
                attempts = attempts + 1,
                claim_token = :claimToken,
                lease_until = CURRENT_TIMESTAMP + :leaseMillis * INTERVAL '1 millisecond'
            WHERE id = (
                SELECT id
                FROM incident_tasks
                WHERE type IN (:types)
                  AND ((status = 'PENDING' AND next_attempt_at <= CURRENT_TIMESTAMP)
                    OR (status = 'PROCESSING' AND lease_until <= CURRENT_TIMESTAMP))
                ORDER BY next_attempt_at, id
                LIMIT 1
                FOR UPDATE SKIP LOCKED
            )
            RETURNING id, incident_id, type, occurrence, attempts, claim_token
            """)
            .param("claimToken", UUID.randomUUID())
            .param("leaseMillis", lease.toMillis())
            .param("types", types.stream().map(Enum::name).toList())
            .query((row, rowNumber) -> new ClaimedIncidentTask(
                row.getLong("id"),
                row.getLong("incident_id"),
                IncidentTaskType.valueOf(row.getString("type")),
                row.getInt("occurrence"),
                row.getInt("attempts"),
                row.getObject("claim_token", UUID.class)
            ))
            .optional();
    }

    public boolean finish(ClaimedIncidentTask task, IncidentTaskStatus status, String detail) {
        return jdbcClient.sql("""
            UPDATE incident_tasks
            SET status = :status, detail = :detail, finished_at = CURRENT_TIMESTAMP,
                claim_token = NULL, lease_until = NULL
            WHERE id = :id AND status = 'PROCESSING' AND claim_token = :claimToken
            """)
            .param("status", status.name())
            .param("detail", limit(detail))
            .param("id", task.id())
            .param("claimToken", task.claimToken())
            .update() == 1;
    }

    public void retryLater(
        ClaimedIncidentTask task,
        Duration delay,
        boolean countAttempt,
        String detail
    ) {
        jdbcClient.sql("""
            UPDATE incident_tasks
            SET status = 'PENDING',
                attempts = attempts - :refund,
                next_attempt_at = CURRENT_TIMESTAMP + :delayMillis * INTERVAL '1 millisecond',
                detail = :detail, claim_token = NULL, lease_until = NULL
            WHERE id = :id AND status = 'PROCESSING' AND claim_token = :claimToken
            """)
            .param("refund", countAttempt ? 0 : 1)
            .param("delayMillis", delay.toMillis())
            .param("detail", limit(detail))
            .param("id", task.id())
            .param("claimToken", task.claimToken())
            .update();
    }

    public Optional<IncidentTaskStatus> findStatus(
        long incidentId,
        IncidentTaskType type,
        int occurrence
    ) {
        return jdbcClient.sql("""
            SELECT status FROM incident_tasks
            WHERE incident_id = :incidentId AND type = :type AND occurrence = :occurrence
            """)
            .param("incidentId", incidentId)
            .param("type", type.name())
            .param("occurrence", occurrence)
            .query(String.class)
            .optional()
            .map(IncidentTaskStatus::valueOf);
    }

    private static String limit(String detail) {
        return detail == null || detail.length() <= MAX_DETAIL_LENGTH
            ? detail
            : detail.substring(0, MAX_DETAIL_LENGTH);
    }
}
