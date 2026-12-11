package com.epam.aidial.evaluation.configuration.datasource.migration;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * Applies {@code V1.41__Add_metric_sets.sql} on top of a database seeded at V1.40 with suites that own metric
 * definitions the old way ({@code test_suite_metric_definitions.test_suite_id}). A normal application boot cannot
 * exercise the backfill: Flyway runs during bean construction, before any fixture exists.
 */
@DisplayName("V1.41__Add_metric_sets backfill")
class AddMetricSetsMigrationTest {

    private static final String MIGRATIONS = "classpath:db/migration/meta/POSTGRES";

    private static PostgreSQLContainer postgres;

    @BeforeAll
    static void startContainer() {
        postgres = new PostgreSQLContainer("postgres:17.4");
        postgres.start();
    }

    @AfterAll
    static void stopContainer() {
        if (postgres != null) {
            postgres.stop();
        }
    }

    @Test
    @DisplayName("every suite with metrics ends with one PRIVATE set holding exactly its metrics; suites without"
            + " metrics get none; stored validity survives")
    void shouldBackfillOnePrivateSetPerSuiteWithMetrics() throws SQLException {
        DataSource dataSource = freshDataSource();
        migrate(dataSource, "1.40");

        String suiteWithTwo = UUID.randomUUID().toString();
        String suiteWithOne = UUID.randomUUID().toString();
        String suiteWithNone = UUID.randomUUID().toString();
        try (Connection connection = dataSource.getConnection();
                Statement statement = connection.createStatement()) {
            // Declarations and versions are irrelevant to this migration; skip their FKs instead of seeding them.
            statement.execute("SET session_replication_role = replica");
            insertSuite(connection, statement, suiteWithTwo, "alice");
            insertSuite(connection, statement, suiteWithOne, "bob");
            insertSuite(connection, statement, suiteWithNone, "carol");
            insertMetric(statement, suiteWithTwo, "Accuracy", true, "[]");
            insertMetric(statement, suiteWithTwo, "Faithfulness", false, "[{\"code\":\"REQUIRED\"}]");
            insertMetric(statement, suiteWithOne, "accuracy", true, "[]");
        }

        migrate(dataSource, "1.41");

        try (Connection connection = dataSource.getConnection();
                Statement statement = connection.createStatement()) {
            assertThat(strings(
                            statement,
                            "SELECT id || '|' || visibility || '|' || name || '|' || created_by"
                                    + " FROM metric_sets ORDER BY id"))
                    .containsExactlyInAnyOrder(
                            privateSetRow(suiteWithTwo, "alice"), privateSetRow(suiteWithOne, "bob"));
            assertThat(strings(statement, "SELECT test_suite_id || '>' || metric_set_id FROM test_suite_metric_sets"))
                    .containsExactlyInAnyOrder(suiteWithTwo + ">" + suiteWithTwo, suiteWithOne + ">" + suiteWithOne);
            assertThat(metricNamesOfSuite(statement, suiteWithTwo))
                    .containsExactlyInAnyOrder("Accuracy", "Faithfulness");
            assertThat(metricNamesOfSuite(statement, suiteWithOne)).containsExactly("accuracy");
            assertThat(metricNamesOfSuite(statement, suiteWithNone)).isEmpty();
            assertThat(strings(
                            statement,
                            "SELECT name || '|' || is_valid || '|' || validation_warnings::text"
                                    + " FROM test_suite_metric_definitions WHERE name = 'Faithfulness'"))
                    .containsExactly("Faithfulness|false|[{\"code\": \"REQUIRED\"}]");
        }
    }

    @Test
    @DisplayName("the old ownership column and unique index are gone and names are unique per set, ignoring case")
    void shouldReplaceSuiteOwnershipWithSetOwnership() throws SQLException {
        DataSource dataSource = freshDataSource();
        migrate(dataSource, "1.41");

        try (Connection connection = dataSource.getConnection();
                Statement statement = connection.createStatement()) {
            assertThat(strings(
                            statement,
                            "SELECT column_name FROM information_schema.columns"
                                    + " WHERE table_name = 'test_suite_metric_definitions'"
                                    + " AND column_name IN ('test_suite_id', 'metric_set_id')"))
                    .containsExactly("metric_set_id");
            assertThat(strings(
                            statement,
                            "SELECT indexname FROM pg_indexes WHERE tablename = 'test_suite_metric_definitions'"
                                    + " AND indexname IN ('uq_tsmd_suite_name', 'uq_tsmd_set_name')"))
                    .containsExactly("uq_tsmd_set_name");
        }
    }

    private static String privateSetRow(String suiteId, String createdBy) {
        return suiteId + "|PRIVATE|METRIC_SET_" + suiteId + "|" + createdBy;
    }

    private static List<String> metricNamesOfSuite(Statement statement, String suiteId) throws SQLException {
        return strings(
                statement,
                "SELECT d.name FROM test_suite_metric_sets l JOIN test_suite_metric_definitions d"
                        + " ON d.metric_set_id = l.metric_set_id WHERE l.test_suite_id = '" + suiteId + "'");
    }

    /**
     * Inserts a suite filling every NOT NULL column that has no default with a neutral value, so the fixture does
     * not break when unrelated suite columns are added to earlier migrations.
     */
    private static void insertSuite(Connection connection, Statement statement, String id, String createdBy)
            throws SQLException {
        List<String> columns = new ArrayList<>();
        List<String> values = new ArrayList<>();
        try (ResultSet columnsOfSuites = connection
                .createStatement()
                .executeQuery("SELECT column_name, data_type FROM information_schema.columns"
                        + " WHERE table_name = 'test_suites' AND is_nullable = 'NO' AND column_default IS NULL")) {
            while (columnsOfSuites.next()) {
                String column = columnsOfSuites.getString(1);
                columns.add(column);
                values.add(neutralValue(column, columnsOfSuites.getString(2), id, createdBy));
            }
        }
        statement.execute("INSERT INTO test_suites (" + String.join(", ", columns) + ") VALUES ("
                + String.join(", ", values) + ")");
    }

    private static String neutralValue(String column, String dataType, String id, String createdBy) {
        if ("id".equals(column)) {
            return "'" + id + "'";
        }
        if ("created_by".equals(column)) {
            return "'" + createdBy + "'";
        }
        return switch (dataType) {
            case "bigint", "integer", "smallint" -> "1";
            case "boolean" -> "false";
            case "jsonb", "json" -> "'[]'::jsonb";
            default -> "'" + column + "-" + id + "'";
        };
    }

    private static void insertMetric(Statement statement, String suiteId, String name, boolean valid, String warnings)
            throws SQLException {
        statement.execute("INSERT INTO test_suite_metric_definitions (id, test_suite_id, metric_declaration_id,"
                + " metric_declaration_version_id, name, is_valid, validation_warnings, created_at_ms, updated_at_ms)"
                + " VALUES ('" + UUID.randomUUID() + "', '" + suiteId + "', '" + UUID.randomUUID() + "', '"
                + UUID.randomUUID() + "', '" + name + "', " + valid + ", '" + warnings + "'::jsonb, 1, 1)");
    }

    private static List<String> strings(Statement statement, String sql) throws SQLException {
        List<String> result = new ArrayList<>();
        try (ResultSet resultSet = statement.executeQuery(sql)) {
            while (resultSet.next()) {
                result.add(resultSet.getString(1));
            }
        }
        return result;
    }

    private static void migrate(DataSource dataSource, String targetVersion) {
        Flyway.configure()
                .dataSource(dataSource)
                .locations(MIGRATIONS)
                .target(targetVersion)
                .load()
                .migrate();
    }

    /** A new empty database per test, so the order of the tests cannot matter. */
    private static DataSource freshDataSource() throws SQLException {
        String database = "metric_sets_" + UUID.randomUUID().toString().replace("-", "");
        try (Connection connection = dataSource(postgres.getJdbcUrl()).getConnection();
                Statement statement = connection.createStatement()) {
            statement.execute("CREATE DATABASE " + database);
        }
        return dataSource(postgres.getJdbcUrl().replaceFirst("/[^/?]+(\\?|$)", "/" + database + "$1"));
    }

    private static DataSource dataSource(String jdbcUrl) {
        PGSimpleDataSource dataSource = new PGSimpleDataSource();
        dataSource.setUrl(jdbcUrl);
        dataSource.setUser(postgres.getUsername());
        dataSource.setPassword(postgres.getPassword());
        return dataSource;
    }
}
