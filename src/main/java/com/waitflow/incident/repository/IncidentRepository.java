package com.waitflow.incident.repository;

import com.waitflow.incident.config.ConditionalOnIncidentEnabled;
import com.waitflow.incident.config.IncidentDatabaseConfiguration;
import com.waitflow.incident.domain.Incident;
import com.waitflow.incident.domain.IncidentSignal;
import com.waitflow.incident.domain.IncidentStatus;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
@ConditionalOnIncidentEnabled
public class IncidentRepository {

    private static final String SELECT = """
        SELECT id, incident_key, fingerprint, alert_name, severity, component, summary,
               description, status, occurrence, started_at, resolved_at,
               last_received_at, issue_number, issue_url, git_sha, last_git_sha, deployment_id
        FROM incidents
        """;

    private final JdbcClient jdbcClient;

    public IncidentRepository(
        @Qualifier(IncidentDatabaseConfiguration.JDBC_CLIENT) JdbcClient jdbcClient
    ) {
        this.jdbcClient = jdbcClient;
    }

    /** 같은 경보의 동시 수신을 Transaction이 끝날 때까지 직렬화한다. */
    public void lockFingerprint(String fingerprint) {
        jdbcClient.sql("""
            SELECT 1 FROM (
                SELECT pg_advisory_xact_lock(hashtextextended('incident:' || :fingerprint, 0))
            ) AS locked
            """)
            .param("fingerprint", fingerprint)
            .query(Integer.class)
            .single();
    }

    public Optional<Incident> findLatestByFingerprint(String fingerprint) {
        return jdbcClient.sql(SELECT + "WHERE fingerprint = :fingerprint ORDER BY id DESC LIMIT 1")
            .param("fingerprint", fingerprint)
            .query(IncidentRepository::map)
            .optional();
    }

    public List<Incident> findOpen() {
        return jdbcClient.sql(SELECT + "WHERE status = 'OPEN' ORDER BY id")
            .query(IncidentRepository::map)
            .list();
    }

    /** 이 시각 뒤로 신호가 없는 진행 중 장애의 지문 */
    public List<String> findOpenFingerprints(String alertName, OffsetDateTime quietSince) {
        return jdbcClient.sql("""
            SELECT fingerprint FROM incidents
            WHERE status = 'OPEN' AND alert_name = :alertName AND last_received_at <= :quietSince
            ORDER BY id
            """)
            .param("alertName", alertName)
            .param("quietSince", quietSince)
            .query(String.class)
            .list();
    }

    public Incident getById(long id) {
        return jdbcClient.sql(SELECT + "WHERE id = :id")
            .param("id", id)
            .query(IncidentRepository::map)
            .single();
    }

    public List<Incident> findPreviousByAlertName(String alertName, long beforeId, int limit) {
        return jdbcClient.sql(SELECT
            + "WHERE alert_name = :alertName AND id < :beforeId ORDER BY id DESC LIMIT :limit")
            .param("alertName", alertName)
            .param("beforeId", beforeId)
            .param("limit", limit)
            .query(IncidentRepository::map)
            .list();
    }

    public long insert(IncidentSignal signal, OffsetDateTime receivedAt, String gitSha) {
        return jdbcClient.sql("""
            INSERT INTO incidents (
                incident_key, fingerprint, alert_name, severity, component,
                summary, description, status, started_at, last_received_at,
                git_sha, last_git_sha, deployment_id
            ) VALUES (
                :incidentKey, :fingerprint, :alertName, :severity, :component,
                :summary, :description, 'OPEN', :startedAt, :receivedAt,
                CAST(:gitSha AS CHAR(40)), CAST(:gitSha AS CHAR(40)),
                (
                    SELECT id FROM app_deployments
                    WHERE started_at <= :startedAt ORDER BY id DESC LIMIT 1
                )
            )
            RETURNING id
            """)
            .param("incidentKey", UUID.randomUUID())
            .param("fingerprint", signal.fingerprint())
            .param("alertName", signal.alertName())
            .param("severity", signal.severity())
            .param("component", signal.component())
            .param("summary", signal.summary())
            .param("description", signal.description())
            .param("startedAt", signal.startedAt())
            .param("receivedAt", receivedAt)
            .param("gitSha", gitSha)
            .query(Long.class)
            .single();
    }

    /** 여러 서버가 순서 없이 보내므로 더 늦은 시각만 남긴다. */
    public void touch(long id, OffsetDateTime receivedAt) {
        jdbcClient.sql("""
            UPDATE incidents
            SET last_received_at = GREATEST(last_received_at, :receivedAt)
            WHERE id = :id
            """)
            .param("receivedAt", receivedAt)
            .param("id", id)
            .update();
    }

    public void reopen(
        long id, OffsetDateTime startedAt, OffsetDateTime receivedAt, String gitSha
    ) {
        jdbcClient.sql("""
            UPDATE incidents
            SET status = 'OPEN', resolved_at = NULL, occurrence = occurrence + 1,
                started_at = :startedAt, last_received_at = :receivedAt,
                last_git_sha = CAST(:gitSha AS CHAR(40))
            WHERE id = :id
            """)
            .param("startedAt", startedAt)
            .param("receivedAt", receivedAt)
            .param("gitSha", gitSha)
            .param("id", id)
            .update();
    }

    public void resolve(long id, OffsetDateTime resolvedAt, OffsetDateTime receivedAt) {
        jdbcClient.sql("""
            UPDATE incidents
            SET status = 'RESOLVED', resolved_at = :resolvedAt, last_received_at = :receivedAt
            WHERE id = :id
            """)
            .param("resolvedAt", resolvedAt)
            .param("receivedAt", receivedAt)
            .param("id", id)
            .update();
    }

    public void saveIssue(long id, long issueNumber, String issueUrl) {
        jdbcClient.sql("""
            UPDATE incidents SET issue_number = :issueNumber, issue_url = :issueUrl WHERE id = :id
            """)
            .param("issueNumber", issueNumber)
            .param("issueUrl", issueUrl)
            .param("id", id)
            .update();
    }

    public void saveChanges(long id, String changes) {
        jdbcClient.sql("UPDATE incidents SET changes = :changes WHERE id = :id")
            .param("changes", changes)
            .param("id", id)
            .update();
    }

    public Optional<String> findChanges(long id) {
        return jdbcClient.sql(
                "SELECT changes FROM incidents WHERE id = :id AND changes IS NOT NULL")
            .param("id", id)
            .query(String.class)
            .optional();
    }

    private static Incident map(ResultSet row, int rowNumber) throws SQLException {
        return new Incident(
            row.getLong("id"),
            row.getObject("incident_key", UUID.class),
            row.getString("fingerprint"),
            row.getString("alert_name"),
            row.getString("severity"),
            row.getString("component"),
            row.getString("summary"),
            row.getString("description"),
            IncidentStatus.valueOf(row.getString("status")),
            row.getInt("occurrence"),
            row.getObject("started_at", OffsetDateTime.class),
            row.getObject("resolved_at", OffsetDateTime.class),
            row.getObject("last_received_at", OffsetDateTime.class),
            row.getObject("issue_number", Long.class),
            row.getString("issue_url"),
            row.getString("git_sha"),
            row.getString("last_git_sha"),
            row.getObject("deployment_id", Long.class)
        );
    }
}
