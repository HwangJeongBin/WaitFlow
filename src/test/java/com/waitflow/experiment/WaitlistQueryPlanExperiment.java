package com.waitflow.experiment;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.jdbc.Sql;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
@SpringBootTest
@Sql(statements = {
    "DELETE FROM waitlists",
    "DELETE FROM reservations"
})
class WaitlistQueryPlanExperiment {

    private static final long FIRST_USER_ID = 10_001L;
    private static final long SLOT_ID = 1L;
    private static final int[] DATA_SCALES = {1_000, 100_000, 1_000_000};

    @Container
    @ServiceConnection
    static final PostgreSQLContainer<?> POSTGRES =
        new PostgreSQLContainer<>("postgres:17-alpine");

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private ObjectMapper objectMapper;

    @BeforeEach
    void createExperimentUsers() {
        jdbcTemplate.update("""
            INSERT INTO users (id, name)
            SELECT ? + sequence_number, 'Query Plan User ' || sequence_number
            FROM generate_series(0, ? - 1) AS generated(sequence_number)
            ON CONFLICT (id) DO NOTHING
            """, FIRST_USER_ID, DATA_SCALES[DATA_SCALES.length - 1]);
    }

    @Test
    void measuresWaitingListQueryWithCompositeIndex() throws Exception {
        int insertedRows = 0;
        List<QueryPlanResult> results = new ArrayList<>();

        for (int targetRows : DATA_SCALES) {
            insertWaitlists(insertedRows, targetRows);
            insertedRows = targetRows;
            jdbcTemplate.execute("ANALYZE waitlists");

            explainAnalyze();
            QueryPlanResult result = explainAnalyze();
            results.add(result);

            System.out.printf(
                "WAITLIST_QUERY_RESULT rows=%d scan=%s index=%s planningMs=%.3f "
                    + "executionMs=%.3f totalCost=%.2f actualRows=%d "
                    + "rowsRemoved=%d sharedHit=%d sharedRead=%d%n",
                targetRows,
                result.scanType(),
                result.indexName(),
                result.planningTimeMs(),
                result.executionTimeMs(),
                result.totalCost(),
                result.actualRows(),
                result.rowsRemovedByFilter(),
                result.sharedHitBlocks(),
                result.sharedReadBlocks()
            );
        }

        assertThat(results).hasSize(DATA_SCALES.length);
        assertThat(results).allSatisfy(result -> {
            assertThat(result.scanType()).isEqualTo("Index Scan");
            assertThat(result.indexName())
                .isEqualTo("idx_waitlists_slot_status_created_at");
            assertThat(result.actualRows()).isEqualTo(100);
        });
    }

    private void insertWaitlists(int currentRows, int targetRows) {
        jdbcTemplate.update("""
            INSERT INTO waitlists (user_id, slot_id, status, created_at)
            SELECT ? + sequence_number,
                   ?,
                   'WAITING',
                   TIMESTAMPTZ '2026-10-25 00:00:00+00'
                       + sequence_number * INTERVAL '1 millisecond'
            FROM generate_series(?, ?) AS generated(sequence_number)
            """, FIRST_USER_ID, SLOT_ID, currentRows, targetRows - 1);
    }

    private QueryPlanResult explainAnalyze() throws Exception {
        String json = jdbcTemplate.queryForObject("""
            EXPLAIN (ANALYZE, BUFFERS, FORMAT JSON)
            SELECT *
            FROM waitlists
            WHERE slot_id = ?
              AND status = 'WAITING'
            ORDER BY created_at
            LIMIT 100
            """, String.class, SLOT_ID);

        JsonNode statement = objectMapper.readTree(json).get(0);
        JsonNode plan = statement.get("Plan");
        JsonNode scan = findScan(plan);
        return new QueryPlanResult(
            scan.path("Node Type").asText(),
            scan.path("Index Name").asText(),
            statement.get("Planning Time").asDouble(),
            statement.get("Execution Time").asDouble(),
            plan.get("Total Cost").asDouble(),
            plan.get("Actual Rows").asLong(),
            scan.path("Rows Removed by Filter").asLong(),
            plan.path("Shared Hit Blocks").asLong(),
            plan.path("Shared Read Blocks").asLong()
        );
    }

    private JsonNode findScan(JsonNode plan) {
        String nodeType = plan.path("Node Type").asText();
        if (nodeType.endsWith("Scan")) {
            return plan;
        }
        for (JsonNode child : plan.path("Plans")) {
            JsonNode scan = findScan(child);
            if (!scan.isMissingNode()) {
                return scan;
            }
        }
        return plan.path("_missing");
    }

    private record QueryPlanResult(
        String scanType,
        String indexName,
        double planningTimeMs,
        double executionTimeMs,
        double totalCost,
        long actualRows,
        long rowsRemovedByFilter,
        long sharedHitBlocks,
        long sharedReadBlocks
    ) {
    }
}
