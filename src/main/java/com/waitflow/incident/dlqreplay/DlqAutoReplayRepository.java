package com.waitflow.incident.dlqreplay;

import com.waitflow.incident.dlqreplay.DlqAutoReplayProperties.Mode;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
@ConditionalOnDlqAutoReplay
public class DlqAutoReplayRepository {

    private static final long RUN_LOCK_KEY = 0x646C715F7265706CL;

    private final JdbcClient jdbcClient;

    public DlqAutoReplayRepository(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    void ping() {
        jdbcClient.sql("SELECT 1").query(Integer.class).single();
    }

    /** 실행 전체를 한 번에 하나로 제한한다. Transaction이 끝나면 풀린다. */
    boolean tryLockRun() {
        return jdbcClient.sql("SELECT pg_try_advisory_xact_lock(:key)")
            .param("key", RUN_LOCK_KEY)
            .query(Boolean.class)
            .single();
    }

    DlqAutoReplayControl findControl() {
        return jdbcClient.sql("""
            SELECT stopped, reason, changed_by, changed_at
            FROM dlq_auto_replay_control WHERE id = 1
            """).query(DlqAutoReplayRepository::control).single();
    }

    /** 끄기 요청과 메시지 1건의 재처리가 겹치지 않게 한다. */
    DlqAutoReplayControl lockControl() {
        return jdbcClient.sql("""
            SELECT stopped, reason, changed_by, changed_at
            FROM dlq_auto_replay_control WHERE id = 1 FOR UPDATE
            """).query(DlqAutoReplayRepository::control).single();
    }

    void updateControl(boolean stopped, String reason, String changedBy) {
        jdbcClient.sql("""
            UPDATE dlq_auto_replay_control
            SET stopped = :stopped, reason = :reason, changed_by = :changedBy,
                changed_at = CURRENT_TIMESTAMP
            WHERE id = 1
            """)
            .param("stopped", stopped)
            .param("reason", reason)
            .param("changedBy", changedBy)
            .update();
    }

    long startRun(Mode mode, long depth, int batchLimit, Instant healthySince) {
        return jdbcClient.sql("""
            INSERT INTO dlq_auto_replay_runs (mode, dlq_depth, batch_limit, healthy_since)
            VALUES (:mode, :depth, :batchLimit, :healthySince)
            RETURNING id
            """)
            .param("mode", mode.name())
            .param("depth", depth)
            .param("batchLimit", batchLimit)
            .param("healthySince", healthySince.atOffset(ZoneOffset.UTC))
            .query(Long.class)
            .single();
    }

    void finishRun(long runId, DlqAutoReplayOutcome outcome) {
        jdbcClient.sql("""
            UPDATE dlq_auto_replay_runs
            SET outcome = :outcome, finished_at = CURRENT_TIMESTAMP
            WHERE id = :id
            """)
            .param("outcome", outcome.name())
            .param("id", runId)
            .update();
    }

    long insertAttempt(long runId, String messageKey, String outcome, String reason) {
        return jdbcClient.sql("""
            INSERT INTO dlq_auto_replay_attempts (run_id, message_key, outcome, reason)
            VALUES (:runId, :messageKey, :outcome, :reason)
            RETURNING id
            """)
            .param("runId", runId)
            .param("messageKey", messageKey)
            .param("outcome", outcome)
            .param("reason", reason)
            .query(Long.class)
            .single();
    }

    void finishAttempt(long attemptId, String outcome) {
        jdbcClient.sql("""
            UPDATE dlq_auto_replay_attempts
            SET outcome = :outcome, finished_at = CURRENT_TIMESTAMP
            WHERE id = :id
            """)
            .param("outcome", outcome)
            .param("id", attemptId)
            .update();
    }

    /** 끝을 기록하지 못한 {@code STARTED}도 재처리한 것으로 센다. */
    AttemptCount countAttempts(String messageKey) {
        return jdbcClient.sql("""
            SELECT COUNT(*) FILTER (WHERE outcome IN ('STARTED', 'REPLAYED')) AS replays,
                   COUNT(*) FILTER (WHERE outcome = 'INTERRUPTED') AS interruptions
            FROM dlq_auto_replay_attempts
            WHERE message_key = :messageKey
            """)
            .param("messageKey", messageKey)
            .query((row, rowNumber) -> new AttemptCount(
                row.getInt("replays"), row.getInt("interruptions")
            ))
            .single();
    }

    boolean isRecorded(String messageKey, String reason) {
        return jdbcClient.sql("""
            SELECT EXISTS (
                SELECT 1 FROM dlq_auto_replay_attempts
                WHERE message_key = :messageKey AND outcome = 'RECORDED' AND reason = :reason
            )
            """)
            .param("messageKey", messageKey)
            .param("reason", reason)
            .query(Boolean.class)
            .single();
    }

    List<DlqAutoReplayStatus.Attempt> findRecentAttempts(int limit) {
        return jdbcClient.sql("""
            SELECT a.run_id, r.mode, r.healthy_since, a.message_key, a.outcome, a.reason,
                   a.created_at
            FROM dlq_auto_replay_attempts a
            JOIN dlq_auto_replay_runs r ON r.id = a.run_id
            ORDER BY a.id DESC
            LIMIT :limit
            """)
            .param("limit", limit)
            .query((row, rowNumber) -> new DlqAutoReplayStatus.Attempt(
                row.getLong("run_id"),
                Mode.valueOf(row.getString("mode")),
                row.getObject("healthy_since", OffsetDateTime.class),
                row.getString("message_key"),
                row.getString("outcome"),
                row.getString("reason"),
                row.getObject("created_at", OffsetDateTime.class)
            ))
            .list();
    }

    private static DlqAutoReplayControl control(ResultSet row, int rowNumber)
        throws SQLException {
        return new DlqAutoReplayControl(
            row.getBoolean("stopped"),
            row.getString("reason"),
            row.getString("changed_by"),
            row.getObject("changed_at", OffsetDateTime.class)
        );
    }

    record AttemptCount(int replays, int interruptions) {
    }
}
