package com.epam.aidial.evaluation.functional.helper;

import static com.epam.aidial.evaluation.data.db.jooq.meta.Tables.DATASETS;
import static com.epam.aidial.evaluation.data.db.jooq.meta.Tables.METRIC_SETS;
import static com.epam.aidial.evaluation.data.db.jooq.meta.Tables.RUN_METRIC_SNAPSHOTS;
import static com.epam.aidial.evaluation.data.db.jooq.meta.Tables.TEST_CASES;
import static com.epam.aidial.evaluation.data.db.jooq.meta.Tables.TEST_SUITES;
import static com.epam.aidial.evaluation.data.db.jooq.meta.Tables.TEST_SUITE_METRIC_DEFINITIONS;
import static com.epam.aidial.evaluation.data.db.jooq.meta.Tables.TEST_SUITE_METRIC_SETS;
import static com.epam.aidial.evaluation.data.db.jooq.meta.Tables.TEST_SUITE_RUNS;
import static com.epam.aidial.evaluation.data.db.jooq.meta.Tables.TEST_SUITE_SCHEDULES;

import com.epam.aidial.evaluation.data.db.model.Dataset;
import com.epam.aidial.evaluation.data.db.model.DatasetVisibility;
import com.epam.aidial.evaluation.data.db.model.MetricSet;
import com.epam.aidial.evaluation.data.db.model.MetricSetVisibility;
import com.epam.aidial.evaluation.data.db.model.RunStatus;
import com.epam.aidial.evaluation.data.db.model.TestCase;
import com.epam.aidial.evaluation.data.db.model.TestSuite;
import com.epam.aidial.evaluation.data.db.model.TestSuiteMetricDefinition;
import com.epam.aidial.evaluation.data.db.model.TestSuiteRun;
import com.epam.aidial.evaluation.data.db.repository.DatasetRepository;
import com.epam.aidial.evaluation.data.db.repository.MetricSetRepository;
import com.epam.aidial.evaluation.data.db.repository.TestCaseRepository;
import com.epam.aidial.evaluation.data.db.repository.TestSuiteMetricDefinitionRepository;
import com.epam.aidial.evaluation.data.db.repository.TestSuiteRepository;
import com.epam.aidial.evaluation.data.db.repository.TestSuiteRunRepository;
import com.epam.aidial.evaluation.runner.model.SuiteType;
import com.epam.aidial.evaluation.service.domain.SuiteScoreWarningsRefresher;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.jooq.DSLContext;
import org.jooq.JSONB;
import org.jooq.Record;
import org.springframework.transaction.annotation.Transactional;

@RequiredArgsConstructor
public class MetaTestDataHelper {

    private final TestSuiteRepository testSuiteRepository;
    private final TestSuiteRunRepository testSuiteRunRepository;
    private final TestSuiteMetricDefinitionRepository tsmdRepository;
    private final TestCaseRepository testCaseRepository;
    private final DatasetRepository datasetRepository;
    private final MetricSetRepository metricSetRepository;
    private final DSLContext metaDsl;
    private final SuiteScoreWarningsRefresher suiteScoreWarningsRefresher;

    /**
     * Creates a fresh {@link Dataset} with an empty schema. Convenience for tests that don't care
     * about dataset semantics but need a non-null {@code datasetId} to bind a suite to.
     */
    @Transactional("metaTransactionManager")
    public Dataset createDataset(String name) {
        return createDataset(name, "[]");
    }

    @Transactional("metaTransactionManager")
    public Dataset createDataset(String name, String schemaJson) {
        return createDataset(name, schemaJson, DatasetVisibility.PUBLIC);
    }

    @Transactional("metaTransactionManager")
    public Dataset createDataset(String name, String schemaJson, DatasetVisibility visibility) {
        return createDataset(name, schemaJson, visibility, null);
    }

    @Transactional("metaTransactionManager")
    public Dataset createDataset(String name, String schemaJson, DatasetVisibility visibility, String description) {
        Dataset dataset = Dataset.builder()
                .name(name)
                .description(description)
                .testCaseSchema(schemaJson != null ? schemaJson : "[]")
                .validationWarnings("[]")
                .valid(true)
                .visibility(visibility)
                .createdBy("test-user")
                .build();
        return datasetRepository.save(dataset);
    }

    /**
     * Sets {@code test_case_schema} on a dataset, bumping {@code version} via the repository's
     * dedicated method. Used by tests that need to drive a schema change without going through the
     * full update API.
     */
    public void updateDatasetSchema(UUID datasetId, String schemaJson) {
        datasetRepository.updateTestCaseSchema(datasetId, schemaJson != null ? schemaJson : "[]");
    }

    /**
     * Seeds {@code count} test cases into the dataset and returns their generated ids in
     * insertion order.
     */
    @Transactional("metaTransactionManager")
    public List<UUID> seedManyTestCasesInDataset(UUID datasetId, int count, boolean valid) {
        List<UUID> ids = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            TestCase tc = TestCase.builder()
                    .datasetId(datasetId)
                    .testCaseName("Seeded " + UUID.randomUUID())
                    .data("{}")
                    .valid(valid)
                    .validationWarnings("[]")
                    .build();
            testCaseRepository.save(tc);
            ids.add(tc.getId());
        }
        return ids;
    }

    /**
     * Seeds a single test case with caller-supplied {@code name} and {@code data} JSON into the
     * dataset and returns its generated id. Lets tests embed file references in {@code data} to
     * exercise ref rewriting.
     */
    @Transactional("metaTransactionManager")
    public UUID seedTestCaseInDataset(UUID datasetId, String name, String dataJson) {
        TestCase tc = TestCase.builder()
                .datasetId(datasetId)
                .testCaseName(name)
                .data(dataJson)
                .valid(true)
                .validationWarnings("[]")
                .build();
        testCaseRepository.save(tc);
        return tc.getId();
    }

    /** Seeds a test case carrying both a shared {@code data} map and per-turn {@code multi_turn_data}. */
    @Transactional("metaTransactionManager")
    public UUID seedTestCaseInDataset(UUID datasetId, String name, String dataJson, String multiTurnDataJson) {
        TestCase tc = TestCase.builder()
                .datasetId(datasetId)
                .testCaseName(name)
                .data(dataJson)
                .multiTurnData(multiTurnDataJson)
                .valid(true)
                .validationWarnings("[]")
                .build();
        testCaseRepository.save(tc);
        return tc.getId();
    }

    /**
     * Seeds a single multi-turn test case with caller-supplied {@code name} and {@code multiTurnDataJson}
     * (a JSON array of per-turn data maps) into the dataset, and returns its generated id. Mirrors
     * {@link #seedTestCaseInDataset}, but populates {@code multi_turn_data} instead of {@code data}.
     */
    @Transactional("metaTransactionManager")
    public UUID seedMultiTurnTestCaseInDataset(UUID datasetId, String name, String multiTurnDataJson) {
        TestCase tc = TestCase.builder()
                .datasetId(datasetId)
                .testCaseName(name)
                .data("{}")
                .multiTurnData(multiTurnDataJson)
                .valid(true)
                .validationWarnings("[]")
                .build();
        testCaseRepository.save(tc);
        return tc.getId();
    }

    /**
     * Creates a test suite bound to a freshly minted dataset. Convenience overload for tests that
     * don't care which dataset the suite uses.
     */
    @Transactional("metaTransactionManager")
    public TestSuite createTestSuite(String name) {
        Dataset dataset = createDataset("DATASET_" + name);
        return createTestSuite(name, dataset.getId());
    }

    @Transactional("metaTransactionManager")
    public TestSuite createTestSuite(String name, UUID datasetId) {
        TestSuite suite = TestSuite.builder()
                .name(name)
                .createdBy("test-user")
                .datasetId(datasetId)
                .responseColumns("[]")
                .inputBindings("[]")
                .additionalRequests("[]")
                .validationWarnings("[]")
                .valid(true)
                .build();
        return testSuiteRepository.save(suite);
    }

    /** Creates a suite whose request #0 declares the given response columns (JSON array of column definitions). */
    @Transactional("metaTransactionManager")
    public TestSuite createTestSuiteWithResponseColumns(String name, String responseColumnsJson) {
        Dataset dataset = createDataset("DATASET_" + name);
        return testSuiteRepository.save(TestSuite.builder()
                .name(name)
                .createdBy("test-user")
                .datasetId(dataset.getId())
                .responseColumns(responseColumnsJson)
                .inputBindings("[]")
                .additionalRequests("[]")
                .validationWarnings("[]")
                .valid(true)
                .build());
    }

    /**
     * Creates a test suite with the given deployment reference JSON string stored in the
     * {@code deployment_ref} column. Intended for tests that filter by {@code deployment_ref::name}
     * and similar sub-fields via the QueryDSL.
     */
    @Transactional("metaTransactionManager")
    public TestSuite createTestSuiteWithDeploymentRef(String name, String deploymentRefJson) {
        Dataset dataset = createDataset("DATASET_" + name);
        TestSuite suite = TestSuite.builder()
                .name(name)
                .createdBy("test-user")
                .datasetId(dataset.getId())
                .deploymentRef(deploymentRefJson)
                .responseColumns("[]")
                .inputBindings("[]")
                .additionalRequests("[]")
                .validationWarnings("[]")
                .valid(true)
                .build();
        return testSuiteRepository.save(suite);
    }

    /** Creates a suite with a global DIAL Core Route reference for Query DSL tests. */
    @Transactional("metaTransactionManager")
    public TestSuite createTestSuiteWithRoutesRef(String name, String routesRefJson) {
        Dataset dataset = createDataset("DATASET_" + name);
        TestSuite suite = TestSuite.builder()
                .name(name)
                .createdBy("test-user")
                .datasetId(dataset.getId())
                .routesRef(routesRefJson)
                .responseColumns("[]")
                .inputBindings("[]")
                .additionalRequests("[]")
                .validationWarnings("[]")
                .valid(true)
                .build();
        return testSuiteRepository.save(suite);
    }

    /** Creates a suite of the given type with raw JSON reference columns (any of them may be null). */
    @Transactional("metaTransactionManager")
    public TestSuite createTestSuiteOfType(
            String name,
            SuiteType suiteType,
            String deploymentRefJson,
            String routesRefJson,
            String mcpDeploymentRefJson,
            String toolRefJson) {
        Dataset dataset = createDataset("DATASET_" + name);
        TestSuite suite = TestSuite.builder()
                .name(name)
                .suiteType(suiteType)
                .createdBy("test-user")
                .datasetId(dataset.getId())
                .deploymentRef(deploymentRefJson)
                .routesRef(routesRefJson)
                .mcpDeploymentRef(mcpDeploymentRefJson)
                .toolRef(toolRefJson)
                .responseColumns("[]")
                .inputBindings("[]")
                .additionalRequests("[]")
                .validationWarnings("[]")
                .valid(true)
                .build();
        return testSuiteRepository.save(suite);
    }

    /** Renames a suite directly, bypassing the update API. */
    public void renameSuite(UUID suiteId, String newName) {
        metaDsl.update(TEST_SUITES)
                .set(TEST_SUITES.NAME, newName)
                .where(TEST_SUITES.ID.eq(suiteId.toString()))
                .execute();
    }

    @Transactional("metaTransactionManager")
    public TestSuiteRun createTestSuiteRun(UUID suiteId) {
        return createTestSuiteRun(suiteId, RunStatus.COMPLETED);
    }

    /**
     * Variant with an explicit terminal status, for callers asserting that a feature is (or is not) gated on
     * how a run ended — the run comparison, for one, deliberately accepts a CANCELLED run.
     */
    @Transactional("metaTransactionManager")
    public TestSuiteRun createTestSuiteRun(UUID suiteId, RunStatus status) {
        return createTestSuiteRun(suiteId, status, "{\"numberOfRuns\":1}");
    }

    /**
     * Variant with an explicit {@code run_config} JSON string, for tests exercising the
     * {@code number_of_runs} structured-query field (e.g. a run created with
     * {@code {"numberOfRuns":3}}, or one whose {@code run_config} omits the key entirely).
     */
    @Transactional("metaTransactionManager")
    public TestSuiteRun createTestSuiteRun(UUID suiteId, RunStatus status, String runConfigJson) {
        TestSuite suite = testSuiteRepository.findById(suiteId).orElseThrow();
        Dataset dataset = datasetRepository.findById(suite.getDatasetId()).orElseThrow();
        String snapshotJson = String.format(
                "{\"snapshotVersion\":\"2\","
                        + "\"datasetRef\":{\"id\":\"%s\",\"version\":%d,\"name\":\"%s\"},"
                        + "\"testCaseSchema\":%s,\"responseColumns\":%s}",
                dataset.getId(),
                dataset.getVersion() == null ? 1L : dataset.getVersion(),
                dataset.getName() == null ? "" : dataset.getName().replace("\"", "\\\""),
                dataset.getTestCaseSchema() == null ? "[]" : dataset.getTestCaseSchema(),
                suite.getResponseColumns() == null ? "[]" : suite.getResponseColumns());
        TestSuiteRun run = TestSuiteRun.builder()
                .testSuiteId(suiteId)
                .testRunName("run-" + UUID.randomUUID())
                .status(status.name())
                .runConfig(runConfigJson)
                .numberOfTestCases(0)
                .suiteSnapshot(snapshotJson)
                .build();
        return testSuiteRunRepository.save(run);
    }

    /**
     * Creates a completed run with {@code suite_snapshot = NULL} ("legacy run"). The export
     * endpoint rejects these with HTTP 422 SNAPSHOT_SUITE_MISSING; this helper exists solely to
     * exercise that rejection path.
     */
    @Transactional("metaTransactionManager")
    public TestSuiteRun createLegacyTestSuiteRun(UUID suiteId) {
        TestSuiteRun run = TestSuiteRun.builder()
                .testSuiteId(suiteId)
                .testRunName("run-" + UUID.randomUUID())
                .status(RunStatus.COMPLETED.name())
                .runConfig("{\"numberOfRuns\":1}")
                .numberOfTestCases(0)
                .build();
        return testSuiteRunRepository.save(run);
    }

    @Transactional("metaTransactionManager")
    public TestSuiteRun createPendingRun(UUID suiteId, String testRunName) {
        return createRunWithStatus(suiteId, RunStatus.PENDING, testRunName);
    }

    @Transactional("metaTransactionManager")
    public TestSuiteRun createRunningRun(UUID suiteId, String testRunName) {
        return createRunWithStatus(suiteId, RunStatus.RUNNING, testRunName);
    }

    /**
     * Inserts a run with an arbitrary {@link RunStatus} and a generated {@code testRunName}, without
     * requiring the suite to be bound to a dataset. Used by repository guard tests and reconciliation
     * tests that need a fixture row in a specific (including transient, e.g. CANCELLING) status.
     */
    @Transactional("metaTransactionManager")
    public TestSuiteRun createRunWithStatus(UUID suiteId, RunStatus status) {
        return createRunWithStatus(suiteId, status, "run-" + UUID.randomUUID());
    }

    @Transactional("metaTransactionManager")
    public TestSuiteRun createRunWithStatus(UUID suiteId, RunStatus status, String testRunName) {
        TestSuiteRun run = TestSuiteRun.builder()
                .testSuiteId(suiteId)
                .testRunName(testRunName)
                .status(status.name())
                .runConfig("{\"numberOfRuns\":1}")
                .numberOfTestCases(0)
                .build();
        return testSuiteRunRepository.save(run);
    }

    /** Inserts a RUNNING run with an explicit execution start, as {@code updateToRunning} would have written. */
    @Transactional("metaTransactionManager")
    public TestSuiteRun createRunningRunStartedAt(UUID suiteId, String testRunName, long startedAt) {
        TestSuiteRun run = TestSuiteRun.builder()
                .testSuiteId(suiteId)
                .testRunName(testRunName)
                .status(RunStatus.RUNNING.name())
                .runConfig("{\"numberOfRuns\":1}")
                .numberOfTestCases(0)
                .startedAt(startedAt)
                .build();
        return testSuiteRunRepository.save(run);
    }

    /**
     * Wraps {@link TestSuiteRunRepository#updateStatusOptimistic} in a {@code @Transactional} method so its
     * internal {@code TransactionTimestampContext.getTimestamp()} read has an initialized timestamp when called
     * directly from a repository test, rather than through {@code TestSuiteRunService.cancelRun}.
     */
    @Transactional("metaTransactionManager")
    public int updateStatusOptimistic(UUID runId, String newStatus, String expectedStatus) {
        return testSuiteRunRepository.updateStatusOptimistic(runId, newStatus, expectedStatus);
    }

    /**
     * Wraps {@link TestSuiteRunRepository#markCancelling} in a {@code @Transactional} method so its
     * internal {@code TransactionTimestampContext.getTimestamp()} read (see {@code design.md} decision D4)
     * has an initialized timestamp when called directly from a repository guard test, rather than through
     * {@code TestSuiteRunService.cancelRun}.
     */
    @Transactional("metaTransactionManager")
    public int markCancelling(UUID runId) {
        return testSuiteRunRepository.markCancelling(runId);
    }

    /**
     * Wraps {@link TestSuiteRunRepository#cancelOrphanedCancellingRuns} in a {@code @Transactional} method
     * for the same reason as {@link #markCancelling(UUID)}, when called directly from a repository guard
     * test rather than through {@code TestSuiteRunReconciliation}.
     */
    @Transactional("metaTransactionManager")
    public int cancelOrphanedCancellingRuns() {
        return testSuiteRunRepository.cancelOrphanedCancellingRuns();
    }

    @Transactional("metaTransactionManager")
    public TestSuiteRun createCompletedRunWithTimestamps(UUID suiteId) {
        long now = System.currentTimeMillis();
        TestSuiteRun run = TestSuiteRun.builder()
                .testSuiteId(suiteId)
                .testRunName("run-" + UUID.randomUUID())
                .status(RunStatus.COMPLETED.name())
                .runConfig("{\"numberOfRuns\":1}")
                .numberOfTestCases(1)
                .startedAt(now - 60_000)
                .completedAt(now)
                .build();
        return testSuiteRunRepository.save(run);
    }

    /**
     * Re-evaluates a suite's score-reference warnings after TSMDs were inserted via raw helper methods
     * (which, unlike the service/API path, do not refresh them).
     */
    @Transactional("metaTransactionManager")
    public void refreshSuiteScoreWarnings(UUID suiteId) {
        suiteScoreWarningsRefresher.refresh(
                testSuiteRepository.findById(suiteId).orElseThrow(), tsmdRepository.findNamesByTestSuiteId(suiteId));
    }

    @Transactional("metaTransactionManager")
    public TestSuiteMetricDefinition createTestSuiteMetricDefinition(
            UUID testSuiteId, UUID metricDeclarationId, UUID metricDeclarationVersionId, String name) {
        return createTestSuiteMetricDefinition(
                testSuiteId, metricDeclarationId, metricDeclarationVersionId, name, "[]", "[]");
    }

    @Transactional("metaTransactionManager")
    public TestSuiteMetricDefinition createTestSuiteMetricDefinition(
            UUID testSuiteId,
            UUID metricDeclarationId,
            UUID metricDeclarationVersionId,
            String name,
            String configBindings,
            String inputBindings) {
        return createTestSuiteMetricDefinition(
                testSuiteId,
                metricDeclarationId,
                metricDeclarationVersionId,
                name,
                configBindings,
                inputBindings,
                null);
    }

    /**
     * Same as the five-arg overload, plus an optional {@code condition} (JSONata gating whether the
     * metric runs per result row — e.g. {@code "request.last"}). Null/blank means the metric always runs.
     */
    @Transactional("metaTransactionManager")
    public TestSuiteMetricDefinition createTestSuiteMetricDefinition(
            UUID testSuiteId,
            UUID metricDeclarationId,
            UUID metricDeclarationVersionId,
            String name,
            String configBindings,
            String inputBindings,
            String condition) {
        TestSuiteMetricDefinition tsmd = TestSuiteMetricDefinition.builder()
                .metricSetId(findOrCreatePrivateMetricSet(testSuiteId).getId())
                .testSuiteId(testSuiteId)
                .metricDeclarationId(metricDeclarationId)
                .metricDeclarationVersionId(metricDeclarationVersionId)
                .name(name)
                .enabled(true)
                .valid(true)
                .validationWarnings("[]")
                .configBindings(configBindings)
                .inputBindings(inputBindings)
                .condition(condition)
                .build();
        return tsmdRepository.save(tsmd);
    }

    /** The suite's PRIVATE Metric Set, created and attached on first use (mirrors the inline-add behaviour). */
    @Transactional("metaTransactionManager")
    public MetricSet findOrCreatePrivateMetricSet(UUID testSuiteId) {
        return metricSetRepository.findAttachedPrivateSet(testSuiteId).orElseGet(() -> {
            MetricSet created = createMetricSet(null, MetricSetVisibility.PRIVATE);
            metricSetRepository.attach(testSuiteId, created.getId());
            return created;
        });
    }

    /** Creates a Metric Set; a null name derives {@code METRIC_SET_<id>} like application-created private sets. */
    @Transactional("metaTransactionManager")
    public MetricSet createMetricSet(String name, MetricSetVisibility visibility) {
        final UUID id = UUID.randomUUID();
        return metricSetRepository.create(MetricSet.builder()
                .id(id)
                .name(name != null ? name : "METRIC_SET_" + id)
                .visibility(visibility)
                .createdBy("test-user")
                .build());
    }

    /** Adds a valid, enabled metric definition straight into the given Metric Set (any visibility). */
    @Transactional("metaTransactionManager")
    public TestSuiteMetricDefinition createMetricDefinitionInSet(
            UUID metricSetId, UUID metricDeclarationId, UUID metricDeclarationVersionId, String name) {
        return tsmdRepository.save(TestSuiteMetricDefinition.builder()
                .metricSetId(metricSetId)
                .metricDeclarationId(metricDeclarationId)
                .metricDeclarationVersionId(metricDeclarationVersionId)
                .name(name)
                .enabled(true)
                .valid(true)
                .validationWarnings("[]")
                .configBindings("[]")
                .inputBindings("[]")
                .build());
    }

    /** Adds a valid, enabled metric with the given input bindings JSON straight into the given Metric Set. */
    @Transactional("metaTransactionManager")
    public TestSuiteMetricDefinition createMetricDefinitionInSet(
            UUID metricSetId,
            UUID metricDeclarationId,
            UUID metricDeclarationVersionId,
            String name,
            String inputBindings) {
        return tsmdRepository.save(TestSuiteMetricDefinition.builder()
                .metricSetId(metricSetId)
                .metricDeclarationId(metricDeclarationId)
                .metricDeclarationVersionId(metricDeclarationVersionId)
                .name(name)
                .enabled(true)
                .valid(true)
                .validationWarnings("[]")
                .configBindings("[]")
                .inputBindings(inputBindings)
                .build());
    }

    @Transactional("metaTransactionManager")
    public void attachMetricSet(UUID testSuiteId, UUID metricSetId) {
        metricSetRepository.attach(testSuiteId, metricSetId);
    }

    /** Stores the suite's overall score (its JSON form) and recomputes the score-reference warnings. */
    @Transactional("metaTransactionManager")
    public void setOverallScore(UUID suiteId, String overallScoreJson) {
        TestSuite existing = testSuiteRepository.findById(suiteId).orElseThrow();
        existing.setOverallScore(overallScoreJson);
        testSuiteRepository.save(existing);
        refreshSuiteScoreWarnings(suiteId);
    }

    @Transactional("metaTransactionManager")
    public void forceTsmdInvalid(UUID tsmdId, String warningsJson) {
        tsmdRepository.updateValidation(tsmdId, false, warningsJson);
    }

    /** Back-door switch of a metric definition's {@code enabled} flag. */
    @Transactional("metaTransactionManager")
    public void setMetricEnabled(UUID tsmdId, boolean enabled) {
        TestSuiteMetricDefinition existing = tsmdRepository.findById(tsmdId).orElseThrow();
        existing.setEnabled(enabled);
        tsmdRepository.update(existing);
    }

    @Transactional("metaTransactionManager")
    public void clearTestSuiteMetricDefinitions() {
        metaDsl.deleteFrom(TEST_SUITE_METRIC_DEFINITIONS).execute();
        metaDsl.deleteFrom(TEST_SUITE_METRIC_SETS).execute();
        metaDsl.deleteFrom(METRIC_SETS).execute();
    }

    public long countMetricDefinitions(UUID testSuiteId) {
        return tsmdRepository.count(testSuiteId);
    }

    public Optional<TestSuiteMetricDefinition> findMetricDefinition(UUID id) {
        return tsmdRepository.findById(id);
    }

    public Optional<TestSuiteRun> findRun(UUID id) {
        return testSuiteRunRepository.findById(id);
    }

    /**
     * Returns the {@code datasetId} a test suite is bound to. Functional-test helpers that build
     * URLs under {@code /datasets/{datasetId}/test-cases} use this when only the suite id is known
     * at the call site.
     */
    public UUID getDatasetId(UUID testSuiteId) {
        return testSuiteRepository
                .findById(testSuiteId)
                .orElseThrow(() -> new AssertionError("Suite not found: " + testSuiteId))
                .getDatasetId();
    }

    /**
     * Forces the supplied ids into the suite's legacy {@code disabled_test_case_ids} JSONB array via a
     * raw concatenation UPDATE. No production code writes this column any more — it was superseded by
     * {@code testCaseFilter} — so this back door exists solely to let GH #151 regression tests reproduce
     * a suite carrying stale exclusions frozen from before run conditions existed.
     */
    public void forceLegacyDisabledTestCaseIds(UUID suiteId, List<UUID> testCaseIds) {
        if (testCaseIds == null || testCaseIds.isEmpty()) {
            return;
        }
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < testCaseIds.size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append('"').append(testCaseIds.get(i)).append('"');
        }
        sb.append(']');
        metaDsl.execute(
                "UPDATE test_suites SET disabled_test_case_ids = "
                        + "COALESCE(disabled_test_case_ids, '[]'::jsonb) || ?::jsonb "
                        + "WHERE id = ?",
                sb.toString(),
                suiteId.toString());
    }

    @Transactional("metaTransactionManager")
    public void deleteRun(UUID id) {
        testSuiteRunRepository.deleteById(id);
    }

    @Transactional("metaTransactionManager")
    public void cleanupRunMetricSnapshots() {
        metaDsl.deleteFrom(RUN_METRIC_SNAPSHOTS).execute();
    }

    @Transactional("metaTransactionManager")
    public void cleanupTestSuiteSchedules() {
        metaDsl.deleteFrom(TEST_SUITE_SCHEDULES).execute();
    }

    /** Inserts a {@code test_suite_schedules} mapping row without going through the scheduler client. */
    @Transactional("metaTransactionManager")
    public void createTestSuiteSchedule(UUID suiteId, String scheduleId, String createdBy, long createdAt) {
        createTestSuiteSchedule(suiteId, scheduleId, createdBy, createdAt, null);
    }

    /** Variant carrying the callback reference, for tests that resolve a {@code scheduleRef}. */
    @Transactional("metaTransactionManager")
    public void createTestSuiteSchedule(
            UUID suiteId, String scheduleId, String createdBy, long createdAt, String scheduleRef) {
        metaDsl.insertInto(TEST_SUITE_SCHEDULES)
                .set(TEST_SUITE_SCHEDULES.SCHEDULE_ID, scheduleId)
                .set(TEST_SUITE_SCHEDULES.TEST_SUITE_ID, suiteId.toString())
                .set(TEST_SUITE_SCHEDULES.CREATED_BY, createdBy)
                .set(TEST_SUITE_SCHEDULES.CREATED_AT, createdAt)
                .set(TEST_SUITE_SCHEDULES.SCHEDULE_REF, scheduleRef)
                .execute();
    }

    /**
     * Saves a completed run tagged with the schedule that started it, without going through run creation. Needs no
     * dataset, unlike {@link #createTestSuiteRun(UUID)}.
     */
    @Transactional("metaTransactionManager")
    public TestSuiteRun createScheduledTestSuiteRun(UUID suiteId, String scheduleId) {
        return testSuiteRunRepository.save(TestSuiteRun.builder()
                .testSuiteId(suiteId)
                .testRunName("scheduled-run-" + UUID.randomUUID())
                .status(RunStatus.COMPLETED.name())
                .runConfig("{\"numberOfRuns\":1}")
                .numberOfTestCases(0)
                .scheduleId(scheduleId)
                .build());
    }

    public long countRunMetricSnapshots() {
        Long count = metaDsl.selectCount().from(RUN_METRIC_SNAPSHOTS).fetchOne(0, Long.class);
        return count != null ? count : 0L;
    }

    /**
     * Inserts a minimal {@code run_metric_snapshots} row for a run/computation. Identity columns not
     * exposed as parameters ({@code tsmd_id}, {@code metric_declaration_id},
     * {@code metric_declaration_version_id}) get random UUIDs; {@code config_bindings}/
     * {@code input_bindings} are left to their DB defaults.
     *
     * @return the inserted run metric snapshot ID
     */
    @Transactional("metaTransactionManager")
    public UUID createRunMetricSnapshot(
            UUID suiteRunId, UUID computationId, String tsmdName, String outputSchemaJson, long computedAtMs) {
        UUID id = UUID.randomUUID();
        metaDsl.insertInto(RUN_METRIC_SNAPSHOTS)
                .set(RUN_METRIC_SNAPSHOTS.ID, id.toString())
                .set(RUN_METRIC_SNAPSHOTS.COMPUTATION_ID, computationId.toString())
                .set(RUN_METRIC_SNAPSHOTS.TEST_SUITE_RUN_ID, suiteRunId.toString())
                .set(RUN_METRIC_SNAPSHOTS.TSMD_ID, UUID.randomUUID().toString())
                .set(RUN_METRIC_SNAPSHOTS.TSMD_NAME, tsmdName)
                .set(
                        RUN_METRIC_SNAPSHOTS.METRIC_DECLARATION_ID,
                        UUID.randomUUID().toString())
                .set(
                        RUN_METRIC_SNAPSHOTS.METRIC_DECLARATION_VERSION_ID,
                        UUID.randomUUID().toString())
                .set(RUN_METRIC_SNAPSHOTS.OUTPUT_SCHEMA, JSONB.valueOf(outputSchemaJson))
                .set(RUN_METRIC_SNAPSHOTS.COMPUTED_AT_MS, computedAtMs)
                .execute();
        return id;
    }

    public List<Map<String, Object>> findRunMetricSnapshotsByRunId(UUID runId) {
        return metaDsl.select(
                        RUN_METRIC_SNAPSHOTS.ID,
                        RUN_METRIC_SNAPSHOTS.COMPUTATION_ID,
                        RUN_METRIC_SNAPSHOTS.TEST_SUITE_RUN_ID,
                        RUN_METRIC_SNAPSHOTS.TSMD_ID,
                        RUN_METRIC_SNAPSHOTS.TSMD_NAME,
                        RUN_METRIC_SNAPSHOTS.METRIC_DECLARATION_ID,
                        RUN_METRIC_SNAPSHOTS.METRIC_DECLARATION_VERSION_ID,
                        RUN_METRIC_SNAPSHOTS.CONFIG_BINDINGS,
                        RUN_METRIC_SNAPSHOTS.INPUT_BINDINGS,
                        RUN_METRIC_SNAPSHOTS.OUTPUT_SCHEMA)
                .from(RUN_METRIC_SNAPSHOTS)
                .where(RUN_METRIC_SNAPSHOTS.TEST_SUITE_RUN_ID.eq(runId.toString()))
                .fetch(MetaTestDataHelper::recordToMap);
    }

    /**
     * Converts a jOOQ {@link Record} to a {@link Map}, unwrapping {@link JSONB} values to their
     * raw JSON strings so that test assertions can use plain {@code String} casts.
     */
    private static Map<String, Object> recordToMap(Record record) {
        Map<String, Object> map = new HashMap<>();
        for (int i = 0; i < record.size(); i++) {
            String fieldName = record.field(i).getName();
            Object value = record.get(i);
            map.put(fieldName, value instanceof JSONB jsonb ? jsonb.data() : value);
        }
        return map;
    }

    @Transactional("metaTransactionManager")
    public void forceSuiteInvalid(UUID suiteId) {
        testSuiteRepository.updateIsValid(suiteId, false);
    }

    /**
     * Sets the suite's {@code test_case_filter} JSONB directly, bypassing the write-time validation on
     * the suite API so tests can pin a filter on an already-configured runnable suite (whose dataset
     * and test cases must be preserved — the suite PUT path would rebind the dataset).
     */
    public void setSuiteTestCaseFilter(UUID suiteId, String filterJson) {
        metaDsl.update(TEST_SUITES)
                .set(TEST_SUITES.TEST_CASE_FILTER, filterJson != null ? toJsonb(filterJson) : null)
                .where(TEST_SUITES.ID.eq(suiteId.toString()))
                .execute();
    }

    /**
     * Sets the suite's {@code deployment_ref} JSONB directly, bypassing the write-time validation on
     * the suite API. {@link #createTestSuite(String)} / {@link #createTestSuite(String, UUID)} never
     * set one (they exist to seed TSMD/dataset fixtures, not to exercise create-suite validation), so a
     * caller that runs full DEPLOYMENT-suite hard validation against a fixture built that way (e.g.
     * {@code TestSuiteCloneService}) needs this to backfill a minimal non-null value first.
     */
    public void forceDeploymentRef(UUID suiteId, String deploymentRefJson) {
        metaDsl.update(TEST_SUITES)
                .set(TEST_SUITES.DEPLOYMENT_REF, toJsonb(deploymentRefJson))
                .where(TEST_SUITES.ID.eq(suiteId.toString()))
                .execute();
    }

    public void backdateRunUpdatedAt(UUID runId, long updatedAtMs) {
        metaDsl.update(TEST_SUITE_RUNS)
                .set(TEST_SUITE_RUNS.UPDATED_AT_MS, updatedAtMs)
                .where(TEST_SUITE_RUNS.ID.eq(runId.toString()))
                .execute();
    }

    /**
     * Forces a specific {@code created_at_ms} on a run, bypassing the normal write path. Used by
     * export tests that need to pin the run-scoping keyset value (e.g. two runs created in the
     * same millisecond) to reproduce the deduplication hazard the {@code runId} filter injection
     * is supposed to close.
     */
    public void forceRunCreatedAt(UUID runId, long createdAtMs) {
        metaDsl.update(TEST_SUITE_RUNS)
                .set(TEST_SUITE_RUNS.CREATED_AT_MS, createdAtMs)
                .where(TEST_SUITE_RUNS.ID.eq(runId.toString()))
                .execute();
    }

    /**
     * Directly updates the test-case schema on the dataset that the suite is bound to, plus the
     * suite's {@code response_columns} JSONB column. Test-case schema lives on the {@link Dataset}
     * since the {@code introduce-dataset-entity} change; this helper preserves the old call shape
     * while routing the schema write to the new owner.
     */
    public void updateSuiteSchema(UUID suiteId, String testCaseSchemaJson, String responseColumnsJson) {
        TestSuite suite = testSuiteRepository.findById(suiteId).orElseThrow();
        metaDsl.update(DATASETS)
                .set(DATASETS.TEST_CASE_SCHEMA, toJsonb(testCaseSchemaJson))
                .where(DATASETS.ID.eq(suite.getDatasetId().toString()))
                .execute();
        metaDsl.update(TEST_SUITES)
                .set(TEST_SUITES.RESPONSE_COLUMNS, toJsonb(responseColumnsJson))
                .where(TEST_SUITES.ID.eq(suiteId.toString()))
                .execute();
    }

    /**
     * Sets the {@code suite_snapshot} JSONB column on a run. Used by export tests that need to
     * exercise the snapshot-version mismatch path or assert the persisted snapshot wins over a
     * synthesized one.
     */
    public void setRunSuiteSnapshot(UUID runId, String snapshotJson) {
        metaDsl.update(TEST_SUITE_RUNS)
                .set(TEST_SUITE_RUNS.SUITE_SNAPSHOT, toJsonb(snapshotJson))
                .where(TEST_SUITE_RUNS.ID.eq(runId.toString()))
                .execute();
    }

    /**
     * Repoints a run at a non-existent suite id while bypassing the FK constraint. Used by
     * export tests that need to reproduce the {@code suite_snapshot IS NULL AND live suite
     * missing} corruption state — a state the FK normally prevents via {@code ON DELETE CASCADE}.
     * Triggers are toggled off and back on around the UPDATE so the constraint remains intact
     * for all other rows in the table.
     */
    public void forceRunTestSuiteIdBypassingFk(UUID runId, UUID newSuiteId) {
        metaDsl.execute("ALTER TABLE test_suite_runs DISABLE TRIGGER ALL");
        try {
            metaDsl.update(TEST_SUITE_RUNS)
                    .set(TEST_SUITE_RUNS.TEST_SUITE_ID, newSuiteId.toString())
                    .where(TEST_SUITE_RUNS.ID.eq(runId.toString()))
                    .execute();
        } finally {
            metaDsl.execute("ALTER TABLE test_suite_runs ENABLE TRIGGER ALL");
        }
    }

    /**
     * Forces a specific {@code updated_at_ms} on a test case, bypassing the normal write path.
     * Used by revalidation concurrency tests to simulate a concurrent edit between the
     * revalidation read and the guarded write.
     */
    public void forceTestCaseUpdatedAt(UUID testCaseId, long updatedAtMs) {
        metaDsl.update(TEST_CASES)
                .set(TEST_CASES.UPDATED_AT_MS, updatedAtMs)
                .where(TEST_CASES.ID.eq(testCaseId.toString()))
                .execute();
    }

    /**
     * Seeds {@code count} test cases into the suite's dataset and returns their ids in insertion
     * order.
     */
    @Transactional("metaTransactionManager")
    public List<UUID> seedManyTestCases(UUID testSuiteId, int count) {
        TestSuite suite = testSuiteRepository.findById(testSuiteId).orElseThrow();
        return seedManyTestCasesInDataset(suite.getDatasetId(), count, true);
    }

    /**
     * Forces a test case row to {@code is_valid = false} with the supplied warnings JSON, bypassing
     * the normal validation pipeline. Used by tests that need a row marked invalid without
     * constructing a schema mismatch.
     */
    public void forceTestCaseInvalid(UUID testCaseId, String warningsJson) {
        metaDsl.update(TEST_CASES)
                .set(TEST_CASES.IS_VALID, false)
                .set(TEST_CASES.VALIDATION_WARNINGS, toJsonb(warningsJson != null ? warningsJson : "[]"))
                .where(TEST_CASES.ID.eq(testCaseId.toString()))
                .execute();
    }

    /**
     * Forces a test case's {@code multi_turn_data} column to caller-supplied raw JSON, bypassing the
     * API's write path and its shared, {@code NON_NULL}-inclusion {@code ObjectMapper} (which always
     * serializes a well-formed turn-array shape and drops explicit JSON nulls). Lets tests plant JSON the
     * normal path could never produce: a shape {@code ValidationWarningsSerializer.deserializeTurnsStrict}
     * cannot parse into turn maps (e.g. a JSON array of scalars), to exercise the unreadable-turn-array
     * guard; or a turn map containing an explicit JSON {@code null} value, to pin the drop as a known
     * trade-off. The JSON must still be valid (the column is {@code jsonb}); only its shape is under the
     * caller's control.
     */
    public void forceRawMultiTurnData(UUID testCaseId, String rawJson) {
        metaDsl.update(TEST_CASES)
                .set(TEST_CASES.MULTI_TURN_DATA, rawJson != null ? toJsonb(rawJson) : null)
                .where(TEST_CASES.ID.eq(testCaseId.toString()))
                .execute();
    }

    private static JSONB toJsonb(String json) {
        return json != null ? JSONB.valueOf(json) : null;
    }

    private static final String V1_22_PATH = "/db/migration/meta/POSTGRES/V1.22__IntroduceDataset.sql";
    private static final String BACKFILL_BEGIN = "-- BEGIN backfill suite_snapshot v2 shape";
    private static final String BACKFILL_END = "-- END backfill suite_snapshot v2 shape";

    /**
     * Executes the {@code suite_snapshot} backfill UPDATE that lives as step 11 of
     * {@code V1.22__IntroduceDataset.sql}. The SQL is loaded from the classpath copy of the
     * migration and extracted between explicit {@code BEGIN}/{@code END} marker comments so that
     * tests exercise the exact production statement (the marker contract is documented in
     * {@code suite-snapshot-dataset-backward-compatibility/tasks.md} 1.1).
     */
    public void applyV1_22SnapshotBackfillBlock() {
        String migrationSql;
        try (InputStream is = getClass().getResourceAsStream(V1_22_PATH)) {
            if (is == null) {
                throw new IllegalStateException(V1_22_PATH + " not found on classpath");
            }
            migrationSql = new String(is.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException("Failed to read " + V1_22_PATH, e);
        }
        int beginIdx = migrationSql.indexOf(BACKFILL_BEGIN);
        int endIdx = migrationSql.indexOf(BACKFILL_END);
        if (beginIdx < 0 || endIdx < 0 || endIdx <= beginIdx) {
            throw new IllegalStateException("Could not locate BEGIN/END backfill markers in " + V1_22_PATH);
        }
        int sqlStart = migrationSql.indexOf('\n', beginIdx) + 1;
        String backfillSql = migrationSql.substring(sqlStart, endIdx).trim();
        metaDsl.execute(backfillSql);
    }

    /** Executes the V1.36 dataset-schema field-id backfill script from its classpath copy. */
    public void applyV1_36FieldIdBackfill() {
        final String path = "/db/migration/meta/POSTGRES/V1.36__AddIdsToDatasetSchemaFields.sql";
        try (InputStream is = getClass().getResourceAsStream(path)) {
            if (is == null) {
                throw new IllegalStateException(path + " not found on classpath");
            }
            metaDsl.execute(new String(is.readAllBytes(), StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new IllegalStateException("Failed to read " + path, e);
        }
    }

    /** Returns the raw stored {@code test_case_schema} JSON of a dataset. */
    public String findDatasetSchemaJson(UUID datasetId) {
        return datasetRepository.findById(datasetId).orElseThrow().getTestCaseSchema();
    }
}
