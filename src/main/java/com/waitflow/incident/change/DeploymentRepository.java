package com.waitflow.incident.change;

import com.waitflow.incident.config.ConditionalOnIncidentEnabled;
import com.waitflow.incident.config.IncidentDatabaseConfiguration;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
@ConditionalOnIncidentEnabled
public class DeploymentRepository {

    private final JdbcClient jdbcClient;

    public DeploymentRepository(
        @Qualifier(IncidentDatabaseConfiguration.JDBC_CLIENT) JdbcClient jdbcClient
    ) {
        this.jdbcClient = jdbcClient;
    }

    /** 직전 기록과 버전이 같으면 단순 재시작이므로 추가하지 않는다. */
    public void record(String gitSha, OffsetDateTime startedAt) {
        jdbcClient.sql("""
            INSERT INTO app_deployments (git_sha, started_at)
            SELECT CAST(:gitSha AS CHAR(40)), :startedAt
            WHERE NOT EXISTS (
                SELECT 1 FROM (
                    SELECT git_sha FROM app_deployments ORDER BY id DESC LIMIT 1
                ) AS latest
                WHERE latest.git_sha IS NOT DISTINCT FROM CAST(:gitSha AS CHAR(40))
            )
            """)
            .param("gitSha", gitSha)
            .param("startedAt", startedAt)
            .update();
    }

    public Optional<Deployment> findById(long id) {
        return jdbcClient.sql("SELECT id, git_sha FROM app_deployments WHERE id = :id")
            .param("id", id)
            .query((row, number) -> new Deployment(row.getLong("id"), row.getString("git_sha")))
            .optional();
    }

    /** 최신순 */
    public List<Deployment> findBefore(long id, int limit) {
        return jdbcClient.sql("""
            SELECT id, git_sha FROM app_deployments WHERE id < :id ORDER BY id DESC LIMIT :limit
            """)
            .param("id", id)
            .param("limit", limit)
            .query((row, number) -> new Deployment(row.getLong("id"), row.getString("git_sha")))
            .list();
    }
}
