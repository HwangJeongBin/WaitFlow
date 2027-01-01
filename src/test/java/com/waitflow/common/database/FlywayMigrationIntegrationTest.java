package com.waitflow.common.database;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.configuration.FluentConfiguration;
import org.flywaydb.core.api.output.MigrateResult;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
class FlywayMigrationIntegrationTest {

    private static final String FRESH_SCHEMA = "fresh_migration";
    private static final String LEGACY_SCHEMA = "legacy_migration";
    private static final String RECONCILIATION_SCHEMA = "reconciliation_migration";

    @Container
    static final PostgreSQLContainer<?> POSTGRES =
        new PostgreSQLContainer<>("postgres:17-alpine");

    @Test
    void appliesEveryVersionToAnEmptySchema() throws SQLException {
        Flyway flyway = configuration(FRESH_SCHEMA, false).load();

        MigrateResult result = flyway.migrate();

        assertThat(result.migrationsExecuted).isEqualTo(19);
        assertThat(flyway.info().current().getVersion().getVersion()).isEqualTo("19");
        assertThat(count(FRESH_SCHEMA, "users")).isEqualTo(10);
        assertThat(count(FRESH_SCHEMA, "slots")).isEqualTo(66);
        assertThat(count(FRESH_SCHEMA, "admin_audit_logs")).isZero();
        assertThat(reservationCountMismatch(FRESH_SCHEMA)).isZero();
    }

    @Test
    void baselinesAPreFlywaySchemaAndRunsOnlyLaterVersions() throws SQLException {
        Flyway legacySchema = configuration(LEGACY_SCHEMA, false)
            .target("5")
            .load();
        legacySchema.migrate();
        execute("DROP TABLE " + LEGACY_SCHEMA + ".flyway_schema_history");

        Flyway upgraded = configuration(LEGACY_SCHEMA, true).load();
        MigrateResult result = upgraded.migrate();

        assertThat(result.migrationsExecuted).isEqualTo(14);
        assertThat(upgraded.info().current().getVersion().getVersion()).isEqualTo("19");
        assertThat(historyCount(LEGACY_SCHEMA, "BASELINE", "5")).isEqualTo(1);
        assertThat(count(LEGACY_SCHEMA, "users")).isEqualTo(10);
        assertThat(count(LEGACY_SCHEMA, "slots")).isEqualTo(66);
        assertThat(count(LEGACY_SCHEMA, "admin_audit_logs")).isZero();
        assertThat(reservationCountMismatch(LEGACY_SCHEMA)).isZero();
    }

    @Test
    void reconcilesSeededCountsWithActiveReservations() throws SQLException {
        Flyway beforeReconciliation = configuration(RECONCILIATION_SCHEMA, false)
            .target("11")
            .load();
        beforeReconciliation.migrate();

        assertThat(reservationCountMismatch(RECONCILIATION_SCHEMA)).isPositive();
        execute("""
            INSERT INTO reconciliation_migration.reservations (user_id, slot_id, status)
            VALUES (1, 1, 'RESERVED')
            """);

        Flyway reconciled = configuration(RECONCILIATION_SCHEMA, false)
            .target("12")
            .load();
        MigrateResult result = reconciled.migrate();

        assertThat(result.migrationsExecuted).isEqualTo(1);
        assertThat(reconciled.info().current().getVersion().getVersion()).isEqualTo("12");
        assertThat(reservationCountMismatch(RECONCILIATION_SCHEMA)).isZero();
        assertThat(queryLong("""
            SELECT reserved_count
            FROM reconciliation_migration.slots
            WHERE id = 1
            """)).isEqualTo(1);
    }

    private FluentConfiguration configuration(String schema, boolean baselineOnMigrate) {
        return Flyway.configure()
            .dataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())
            .schemas(schema)
            .defaultSchema(schema)
            .locations("classpath:db/migration")
            .baselineOnMigrate(baselineOnMigrate)
            .baselineVersion("5")
            .baselineDescription("Pre-Flyway schema")
            .validateOnMigrate(true);
    }

    private long count(String schema, String table) throws SQLException {
        return queryLong("SELECT COUNT(*) FROM " + schema + "." + table);
    }

    private long historyCount(String schema, String type, String version) throws SQLException {
        return queryLong(
            "SELECT COUNT(*) FROM " + schema + ".flyway_schema_history "
                + "WHERE type = '" + type + "' AND version = '" + version + "'"
        );
    }

    private long reservationCountMismatch(String schema) throws SQLException {
        return queryLong(
            "SELECT COUNT(*) FROM " + schema + ".slots AS slot "
                + "WHERE slot.reserved_count <> ("
                + "SELECT COUNT(*) FROM " + schema + ".reservations AS reservation "
                + "WHERE reservation.slot_id = slot.id "
                + "AND reservation.status = 'RESERVED')"
        );
    }

    private long queryLong(String sql) throws SQLException {
        try (
            Connection connection = connection();
            Statement statement = connection.createStatement();
            ResultSet resultSet = statement.executeQuery(sql)
        ) {
            resultSet.next();
            return resultSet.getLong(1);
        }
    }

    private void execute(String sql) throws SQLException {
        try (
            Connection connection = connection();
            Statement statement = connection.createStatement()
        ) {
            statement.execute(sql);
        }
    }

    private Connection connection() throws SQLException {
        return DriverManager.getConnection(
            POSTGRES.getJdbcUrl(),
            POSTGRES.getUsername(),
            POSTGRES.getPassword()
        );
    }
}
