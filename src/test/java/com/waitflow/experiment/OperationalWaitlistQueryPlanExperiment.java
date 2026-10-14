package com.waitflow.experiment;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.LinkedHashSet;
import java.util.Set;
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
    "DELETE FROM reservation_idempotency_keys",
    "DELETE FROM waitlists",
    "DELETE FROM reservations"
})
class OperationalWaitlistQueryPlanExperiment {

    private static final long FIRST_USER_ID = 30_001L;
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
            SELECT ? + sequence_number, 'Operational Query User ' || sequence_number
            FROM generate_series(0, ? - 1) AS generated(sequence_number)
            ON CONFLICT (id) DO NOTHING
            """, FIRST_USER_ID, DATA_SCALES[DATA_SCALES.length - 1]);
    }

    @Test
    void comparesCombinedOrQueryWithBoundedSplitQueries() throws Exception {
        int insertedRows = 0;

        for (int targetRows : DATA_SCALES) {
            insertMixedWaitlists(insertedRows, targetRows);
            insertedRows = targetRows;
            jdbcTemplate.execute("ANALYZE waitlists");

            explainCombinedQuery();
            explainSlotQuery();
            explainConditionQuery();

            QueryPlanResult combined = explainCombinedQuery();
            QueryPlanResult slot = explainSlotQuery();
            QueryPlanResult condition = explainConditionQuery();

            System.out.printf(
                "OPERATIONAL_WAITLIST_QUERY rows=%d "
                    + "combinedMs=%.3f combinedScans=%s combinedIndexes=%s combinedSort=%s "
                    + "slotMs=%.3f slotScans=%s slotIndexes=%s slotSort=%s "
                    + "conditionMs=%.3f conditionScans=%s conditionIndexes=%s "
                    + "conditionSort=%s splitTotalMs=%.3f%n",
                targetRows,
                combined.executionTimeMs(),
                combined.scanTypes(),
                combined.indexNames(),
                combined.hasSort(),
                slot.executionTimeMs(),
                slot.scanTypes(),
                slot.indexNames(),
                slot.hasSort(),
                condition.executionTimeMs(),
                condition.scanTypes(),
                condition.indexNames(),
                condition.hasSort(),
                slot.executionTimeMs() + condition.executionTimeMs()
            );

            assertThat(combined.actualRows()).isEqualTo(100);
            assertThat(slot.actualRows()).isEqualTo(100);
            assertThat(condition.actualRows()).isEqualTo(100);
        }
    }

    private void insertMixedWaitlists(int currentRows, int targetRows) {
        jdbcTemplate.update("""
            INSERT INTO waitlists (
                user_id,
                waitlist_type,
                slot_id,
                service_name,
                available_from,
                available_until,
                status,
                created_at
            )
            SELECT ? + sequence_number,
                   CASE WHEN sequence_number % 2 = 0 THEN 'SLOT' ELSE 'CONDITION' END,
                   CASE WHEN sequence_number % 2 = 0 THEN 1 ELSE NULL END,
                   CASE WHEN sequence_number % 2 = 1 THEN 'Premium Wash' ELSE NULL END,
                   CASE WHEN sequence_number % 2 = 1
                       THEN TIMESTAMPTZ '2026-10-25 08:00:00+00' ELSE NULL END,
                   CASE WHEN sequence_number % 2 = 1
                       THEN TIMESTAMPTZ '2026-10-25 12:00:00+00' ELSE NULL END,
                   'WAITING',
                   TIMESTAMPTZ '2026-10-01 00:00:00+00'
                       + sequence_number * INTERVAL '1 millisecond'
            FROM generate_series(?, ?) AS generated(sequence_number)
            """, FIRST_USER_ID, currentRows, targetRows - 1);
    }

    private QueryPlanResult explainCombinedQuery() throws Exception {
        return explain("""
            EXPLAIN (ANALYZE, BUFFERS, FORMAT JSON)
            SELECT *
            FROM waitlists
            WHERE status = 'WAITING'
              AND (
                slot_id = 1
                OR (
                  waitlist_type = 'CONDITION'
                  AND lower(service_name) = lower('Premium Wash')
                  AND available_from <= TIMESTAMPTZ '2026-10-25 10:00:00+00'
                  AND available_until >= TIMESTAMPTZ '2026-10-25 11:00:00+00'
                )
              )
            ORDER BY created_at
            LIMIT 100
            """);
    }

    private QueryPlanResult explainSlotQuery() throws Exception {
        return explain("""
            EXPLAIN (ANALYZE, BUFFERS, FORMAT JSON)
            SELECT *
            FROM waitlists
            WHERE slot_id = 1
              AND status = 'WAITING'
            ORDER BY created_at
            LIMIT 100
            """);
    }

    private QueryPlanResult explainConditionQuery() throws Exception {
        return explain("""
            EXPLAIN (ANALYZE, BUFFERS, FORMAT JSON)
            SELECT *
            FROM waitlists
            WHERE waitlist_type = 'CONDITION'
              AND status = 'WAITING'
              AND lower(service_name) = lower('Premium Wash')
              AND available_from <= TIMESTAMPTZ '2026-10-25 10:00:00+00'
              AND available_until >= TIMESTAMPTZ '2026-10-25 11:00:00+00'
            ORDER BY created_at
            LIMIT 100
            """);
    }

    private QueryPlanResult explain(String sql) throws Exception {
        String json = jdbcTemplate.queryForObject(sql, String.class);
        JsonNode statement = objectMapper.readTree(json).get(0);
        JsonNode plan = statement.get("Plan");
        Set<String> scanTypes = new LinkedHashSet<>();
        Set<String> indexNames = new LinkedHashSet<>();
        collectPlanDetails(plan, scanTypes, indexNames);
        return new QueryPlanResult(
            statement.get("Execution Time").asDouble(),
            plan.get("Actual Rows").asLong(),
            scanTypes,
            indexNames,
            containsNodeType(plan, "Sort")
        );
    }

    private void collectPlanDetails(
        JsonNode plan,
        Set<String> scanTypes,
        Set<String> indexNames
    ) {
        String nodeType = plan.path("Node Type").asText();
        if (nodeType.endsWith("Scan")) {
            scanTypes.add(nodeType);
        }
        String indexName = plan.path("Index Name").asText();
        if (!indexName.isBlank()) {
            indexNames.add(indexName);
        }
        for (JsonNode child : plan.path("Plans")) {
            collectPlanDetails(child, scanTypes, indexNames);
        }
    }

    private boolean containsNodeType(JsonNode plan, String expected) {
        if (expected.equals(plan.path("Node Type").asText())) {
            return true;
        }
        for (JsonNode child : plan.path("Plans")) {
            if (containsNodeType(child, expected)) {
                return true;
            }
        }
        return false;
    }

    private record QueryPlanResult(
        double executionTimeMs,
        long actualRows,
        Set<String> scanTypes,
        Set<String> indexNames,
        boolean hasSort
    ) {
    }
}
