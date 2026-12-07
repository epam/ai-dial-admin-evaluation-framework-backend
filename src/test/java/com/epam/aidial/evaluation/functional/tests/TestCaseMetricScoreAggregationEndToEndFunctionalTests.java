package com.epam.aidial.evaluation.functional.tests;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

import com.epam.aidial.evaluation.client.metricprovider.MetricProviderClient;
import com.epam.aidial.evaluation.client.metricprovider.dto.EvaluationRequestDto;
import com.epam.aidial.evaluation.client.metricprovider.dto.EvaluationResponseDto;
import com.epam.aidial.evaluation.client.metricprovider.dto.MetricOutputFieldDto;
import com.epam.aidial.evaluation.data.db.analytics.model.EvalSummary;
import com.epam.aidial.evaluation.data.db.analytics.model.MetricScoreResult;
import com.epam.aidial.evaluation.data.db.analytics.repository.EvalSummaryRepository;
import com.epam.aidial.evaluation.data.db.analytics.repository.MetricScoreResultRepository;
import com.epam.aidial.evaluation.data.db.model.RunStatus;
import com.epam.aidial.evaluation.functional.helper.MetricDeclarationTestDataProvider;
import com.epam.aidial.evaluation.query.model.ComparisonNode;
import com.epam.aidial.evaluation.query.model.ComparisonOp;
import com.epam.aidial.evaluation.query.model.FieldExpr;
import com.epam.aidial.evaluation.query.model.OffsetPage;
import com.epam.aidial.evaluation.query.model.OutputColumn;
import com.epam.aidial.evaluation.query.model.QueryMode;
import com.epam.aidial.evaluation.query.model.StructuredQuery;
import com.epam.aidial.evaluation.query.model.ValueExpr;
import com.epam.aidial.evaluation.query.model.ValueType;
import com.epam.aidial.evaluation.query.service.repository.QueryResultPage;
import com.epam.aidial.evaluation.query.service.repository.StructuredQueryExecutor;
import com.epam.aidial.evaluation.runner.dto.DeploymentReferenceDto;
import com.epam.aidial.evaluation.runner.dto.EndpointContractDto;
import com.epam.aidial.evaluation.runner.dto.FieldDefinitionDto;
import com.epam.aidial.evaluation.runner.dto.InputBindingDto;
import com.epam.aidial.evaluation.runner.dto.JsonRequestBodyDto;
import com.epam.aidial.evaluation.runner.dto.JsonRequestBodySchemaDto;
import com.epam.aidial.evaluation.runner.dto.RequestTemplateDto;
import com.epam.aidial.evaluation.runner.dto.ResponseColumnDefinitionDto;
import com.epam.aidial.evaluation.runner.dto.SchemaFieldType;
import com.epam.aidial.evaluation.runner.dto.TestSuiteResponseDto;
import com.epam.aidial.evaluation.runner.dto.TestSuiteRunResponseDto;
import com.epam.aidial.evaluation.runner.dto.overallscore.Mean;
import com.epam.aidial.evaluation.runner.dto.overallscore.OverallScoreDefinition;
import com.epam.aidial.evaluation.runner.dto.overallscore.WeightedMean;
import com.epam.aidial.evaluation.runner.dto.overallscore.WeightedMetric;
import com.epam.aidial.evaluation.runner.model.ExecutionStatus;
import com.epam.aidial.evaluation.service.domain.dto.TestSuiteRequestDto;
import java.math.BigDecimal;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

/**
 * End-to-end repro of the reported bug, driven through a real suite run (not synthetically seeded
 * fixtures): one test case with 2 turns (uneven row count vs. a second, single-turn test case) where a
 * metric's {@code condition} fires on only one of its rows, combined with {@code overallScore: mean}.
 * Exercises the full pipeline — Phase 1 execution, Phase 2's aggregation
 * ({@code test_case_metric_scores_aggregated}) and per-test-case scoring
 * ({@code eval_summaries.score}/{@code .passed}), and Phase 3's run-level {@code overall} — rather than
 * any single layer in isolation (see {@code TestCaseMetricScoreAggregatorFunctionalTests} and
 * {@code MetricScoreComputationFunctionalTests} for the layer-level coverage this complements).
 */
@DisplayName("Test Case Metric Score Aggregation — End-to-End Functional Tests")
public abstract class TestCaseMetricScoreAggregationEndToEndFunctionalTests extends AbstractMultiTurnFunctionalTest {

    @Autowired
    private MetricProviderClient metricProviderClient;

    @Autowired
    private MetricDeclarationTestDataProvider metricDeclarationTestDataProvider;

    @Autowired
    private MetricScoreResultRepository metricScoreResultRepository;

    @Autowired
    private EvalSummaryRepository evalSummaryRepository;

    @Autowired
    private StructuredQueryExecutor queryRepository;

    @Test
    @DisplayName("A conditionally-skipped metric no longer poisons the row it's absent from, and a "
            + "multi-turn test case no longer outweighs a single-turn one in the run-level mean")
    void endToEndUnevenRowCountsWithConditionallySkippedMetric() {
        // MetricMain always fires; its value is the turn's own "category" field, read back verbatim by the
        // mocked metric provider. MetricBonus only fires on turn 0 (condition "turn.index = 0") and always
        // reports a constant 0.6, so a test case's aggregated MetricBonus average is 0.6 regardless of its
        // turn count — it exists purely to exercise "absent on some rows" for a test case with >1 row.
        TestSuiteResponseDto suite = createChatSuiteWithMeanOverallScore("Suite For End-To-End Aggregation Repro");

        // caseA: 2 turns, MetricMain fires 0.8 on both -> aggregated avg = 0.8, count = 2.
        //        MetricBonus fires only on turn 0 (0.6) -> aggregated avg = 0.6, count = 1 (turn 1 absent,
        //        excluded rather than coalesced to 0 — this is the per-row-score bug fix under test).
        //        Per-row score (mean of the two metrics' per-test-case averages) = (0.8 + 0.6) / 2 = 0.7,
        //        identical for BOTH of caseA's rows (turn 0 and turn 1).
        UUID datasetId = suite.getDatasetId();
        createMultiTurnCase(
                datasetId,
                "case-a-multi-turn",
                List.of(
                        Map.of("prompt", "turn zero", "category", "0.8"),
                        Map.of("prompt", "turn one", "category", "0.8")));

        // caseB: 1 turn, MetricMain fires 0.2 -> aggregated avg = 0.2, count = 1.
        //        MetricBonus fires on turn 0 (its only turn) -> aggregated avg = 0.6, count = 1.
        //        Per-row score = (0.2 + 0.6) / 2 = 0.4.
        createSingleTurnCase(datasetId, "case-b-single-turn", Map.of("prompt", "only turn", "category", "0.2"));

        metricDeclarationTestDataProvider.insertSeedMetricDeclarations();
        String mainVersionId = UUID.randomUUID().toString();
        metricDeclarationTestDataProvider.insertVersionWithSchemas(
                mainVersionId,
                "00000000-0000-0000-0000-000000000001",
                1,
                "{}",
                "{}",
                "{\"properties\":{\"score\":{\"type\":\"number\"}}}");
        String bonusVersionId = UUID.randomUUID().toString();
        metricDeclarationTestDataProvider.insertVersionWithSchemas(
                bonusVersionId,
                "00000000-0000-0000-0000-000000000002",
                1,
                "{}",
                "{}",
                "{\"properties\":{\"score\":{\"type\":\"number\"}}}");

        metaTestDataHelper.createTestSuiteMetricDefinition(
                suite.getId(),
                UUID.fromString("00000000-0000-0000-0000-000000000001"),
                UUID.fromString(mainVersionId),
                "MetricMain",
                "[]",
                "[{\"property\": \"value\", \"source\": {\"$type\": \"TestCase\", \"columnName\": \"category\"}}]",
                null);
        metaTestDataHelper.createTestSuiteMetricDefinition(
                suite.getId(),
                UUID.fromString("00000000-0000-0000-0000-000000000002"),
                UUID.fromString(bonusVersionId),
                "MetricBonus",
                "[]",
                "[{\"property\": \"value\", \"source\": {\"$type\": \"TestCase\", \"columnName\": \"category\"}}]",
                "turn.index = 0");

        // EvaluationRequestDto.getMetricName() is the metric DECLARATION's name (Accuracy/Latency, from the
        // seed catalog — see MetricEvaluationWorker.buildRequest), not the TSMD's own configured name
        // (MetricMain/MetricBonus) — MetricBonus is attached to the "Latency" declaration (id ...0002).
        when(deploymentInvoker.invokeWithStreaming(any(), any(), any(), any(), any()))
                .thenReturn(chatReply("ok"));
        when(metricProviderClient.evaluate(anyString(), any(EvaluationRequestDto.class)))
                .thenAnswer(invocation -> {
                    EvaluationRequestDto request = invocation.getArgument(1);
                    BigDecimal value = "Latency".equals(request.getMetricName())
                            ? new BigDecimal("0.6")
                            : new BigDecimal(request.getInput().get("value").toString());
                    return EvaluationResponseDto.builder()
                            .metricName(request.getMetricName())
                            .output(Map.of(
                                    "score",
                                    MetricOutputFieldDto.builder()
                                            .type("value")
                                            .value(value)
                                            .build()))
                            .build();
                });

        TestSuiteRunResponseDto run = createRunAndAwaitTerminal(suite.getId(), 15);
        assertThat(run.getStatus()).isEqualTo(RunStatus.COMPLETED.name());

        Map<String, EvalSummary> summariesByTestCaseName = fetchEvalSummariesByTestCaseName(run.getId());
        assertThat(summariesByTestCaseName).hasSize(2);

        // caseA has 2 raw eval-summary rows (one per turn), but exactly one test_case_eval_scores row per
        // test case (post-Decision-10 re-key) — the fix under test. Before this change, turn 1's row
        // (where MetricBonus never fired) would have had its own independently-computed score with
        // MetricBonus coalesced to 0: (0.8 + 0) / 2 = 0.4, wrong.
        List<Map<String, Object>> multiTurnCaseRows = fetchEvalSummariesForTestCase(run.getId(), "case-a-multi-turn");
        assertThat(multiTurnCaseRows).hasSize(2);

        Map<String, Map<String, Object>> scoresByTestCaseName = fetchTestCaseEvalScoresByTestCaseName(run.getId());
        assertThat((Double) scoresByTestCaseName.get("case-a-multi-turn").get("score"))
                .isCloseTo(0.7, within(1e-9));
        assertThat((Double) scoresByTestCaseName.get("case-b-single-turn").get("score"))
                .isCloseTo(0.4, within(1e-9));

        // Run-level overall (mean): averaged per metric across test cases (each test case contributes
        // exactly one sample per metric, regardless of row count), then averaged across metrics.
        // MetricMain's run-level average is (0.8 + 0.2) / 2 = 0.5 — NOT the row-weighted
        // (0.8 + 0.8 + 0.2) / 3 = 0.6 that a raw-row aggregate would have produced, since caseA's 2 rows
        // would otherwise outweigh caseB's 1. MetricBonus's run-level average is (0.6 + 0.6) / 2 = 0.6.
        // overall = (0.5 + 0.6) / 2 = 0.55.
        assertThat(fetchRunOverall(run.getId())).isCloseTo(0.55, within(1e-9));
    }

    /** The run-level {@code overall} metric score of the run's (single) computation. */
    private double fetchRunOverall(UUID runId) {
        List<Map<String, Object>> snapshots = metaTestDataHelper.findRunMetricSnapshotsByRunId(runId);
        assertThat(snapshots).isNotEmpty();
        UUID computationId = UUID.fromString((String) snapshots.get(0).get("computation_id"));
        List<MetricScoreResult> results = metricScoreResultRepository.findByRunAndComputation(runId, computationId);
        return results.stream()
                .filter(r -> "overall".equals(r.getMetricScoreName()) && "overall".equals(r.getMetricName()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("missing overall metric score result"))
                .getValue();
    }

    @Test
    @DisplayName("A test case whose only metric fails end-to-end gets execution_status=FAILED and score=null "
            + "in test_case_eval_scores, while an unaffected test case still gets SUCCESS and a computed score")
    void endToEndMetricFailureMarksTestCaseEvalScoreFailed() {
        TestSuiteResponseDto suite = createChatSuiteWithMeanOverallScore("Suite For Execution Status Repro");
        UUID datasetId = suite.getDatasetId();

        // "ERROR" is a marker read back by the mocked metric provider below to produce a provider-reported
        // per-field error for case-broken, while case-ok's metric fires normally.
        createSingleTurnCase(datasetId, "case-ok", Map.of("prompt", "hi", "category", "0.8"));
        createSingleTurnCase(datasetId, "case-broken", Map.of("prompt", "boom", "category", "ERROR"));

        metricDeclarationTestDataProvider.insertSeedMetricDeclarations();
        String versionId = UUID.randomUUID().toString();
        metricDeclarationTestDataProvider.insertVersionWithSchemas(
                versionId,
                "00000000-0000-0000-0000-000000000001",
                1,
                "{}",
                "{}",
                "{\"properties\":{\"score\":{\"type\":\"number\"}}}");
        metaTestDataHelper.createTestSuiteMetricDefinition(
                suite.getId(),
                UUID.fromString("00000000-0000-0000-0000-000000000001"),
                UUID.fromString(versionId),
                "MetricMain",
                "[]",
                "[{\"property\": \"value\", \"source\": {\"$type\": \"TestCase\", \"columnName\": \"category\"}}]",
                null);

        when(deploymentInvoker.invokeWithStreaming(any(), any(), any(), any(), any()))
                .thenReturn(chatReply("ok"));
        when(metricProviderClient.evaluate(anyString(), any(EvaluationRequestDto.class)))
                .thenAnswer(invocation -> {
                    EvaluationRequestDto request = invocation.getArgument(1);
                    String value = String.valueOf(request.getInput().get("value"));
                    MetricOutputFieldDto output = "ERROR".equals(value)
                            ? MetricOutputFieldDto.builder().type("error").build()
                            : MetricOutputFieldDto.builder()
                                    .type("value")
                                    .value(new BigDecimal(value))
                                    .build();
                    return EvaluationResponseDto.builder()
                            .metricName(request.getMetricName())
                            .output(Map.of("score", output))
                            .build();
                });

        TestSuiteRunResponseDto run = createRunAndAwaitTerminal(suite.getId(), 15);
        assertThat(run.getStatus()).isEqualTo(RunStatus.COMPLETED.name());

        Map<String, EvalSummary> summariesByTestCaseName = fetchEvalSummariesByTestCaseName(run.getId());
        assertThat(summariesByTestCaseName).hasSize(2);
        assertThat(summariesByTestCaseName.get("case-broken").getExecutionStatus())
                .as("a provider-reported per-field error already flips the raw eval-summary row's own status")
                .isEqualTo(ExecutionStatus.FAILED);
        assertThat(summariesByTestCaseName.get("case-ok").getExecutionStatus()).isEqualTo(ExecutionStatus.SUCCESS);

        Map<String, Map<String, Object>> scoresByTestCaseName = fetchTestCaseEvalScoresByTestCaseName(run.getId());
        assertThat(scoresByTestCaseName).containsOnlyKeys("case-ok", "case-broken");

        Map<String, Object> okScore = scoresByTestCaseName.get("case-ok");
        assertThat(okScore.get("execution_status")).isEqualTo("SUCCESS");
        assertThat(((Number) okScore.get("score")).doubleValue()).isCloseTo(0.8, within(1e-9));

        Map<String, Object> brokenScore = scoresByTestCaseName.get("case-broken");
        assertThat(brokenScore.get("execution_status"))
                .as("execution_status is aggregated per test case, independent of test_case_metric_scores_aggregated")
                .isEqualTo("FAILED");
        assertThat(brokenScore.get("score"))
                .as("score is not computed at all for a FAILED-aggregate test case")
                .isNull();
    }

    @Test
    @DisplayName("A multi-turn test case's execution_status is written once per test case in "
            + "test_case_eval_scores (post-Decision-10 re-key), aggregated across every raw row even "
            + "though only one turn actually failed")
    void multiTurnTestCaseBroadcastsExecutionStatusAndScoreToEveryRawRow() {
        TestSuiteResponseDto suite = createChatSuiteWithMeanOverallScore("Suite For Broadcast Repro");
        UUID datasetId = suite.getDatasetId();

        // Turn 0's metric fires normally; turn 1's reports a provider error — only turn 1's own eval-summary
        // row flips to FAILED, but the test case's aggregated execution_status (OR'd across both rows) must
        // still be FAILED and broadcast identically onto BOTH of this test case's test_case_eval_scores rows.
        createMultiTurnCase(
                datasetId,
                "case-multi-turn-broadcast",
                List.of(
                        Map.of("prompt", "turn zero", "category", "0.8"),
                        Map.of("prompt", "turn one", "category", "ERROR")));

        metricDeclarationTestDataProvider.insertSeedMetricDeclarations();
        String versionId = UUID.randomUUID().toString();
        metricDeclarationTestDataProvider.insertVersionWithSchemas(
                versionId,
                "00000000-0000-0000-0000-000000000001",
                1,
                "{}",
                "{}",
                "{\"properties\":{\"score\":{\"type\":\"number\"}}}");
        metaTestDataHelper.createTestSuiteMetricDefinition(
                suite.getId(),
                UUID.fromString("00000000-0000-0000-0000-000000000001"),
                UUID.fromString(versionId),
                "MetricMain",
                "[]",
                "[{\"property\": \"value\", \"source\": {\"$type\": \"TestCase\", \"columnName\": \"category\"}}]",
                null);

        when(deploymentInvoker.invokeWithStreaming(any(), any(), any(), any(), any()))
                .thenReturn(chatReply("ok"));
        when(metricProviderClient.evaluate(anyString(), any(EvaluationRequestDto.class)))
                .thenAnswer(invocation -> {
                    EvaluationRequestDto request = invocation.getArgument(1);
                    String value = String.valueOf(request.getInput().get("value"));
                    MetricOutputFieldDto output = "ERROR".equals(value)
                            ? MetricOutputFieldDto.builder().type("error").build()
                            : MetricOutputFieldDto.builder()
                                    .type("value")
                                    .value(new BigDecimal(value))
                                    .build();
                    return EvaluationResponseDto.builder()
                            .metricName(request.getMetricName())
                            .output(Map.of("score", output))
                            .build();
                });

        TestSuiteRunResponseDto run = createRunAndAwaitTerminal(suite.getId(), 15);
        assertThat(run.getStatus()).isEqualTo(RunStatus.COMPLETED.name());

        List<Map<String, Object>> rawSummaryRows =
                fetchEvalSummariesForTestCase(run.getId(), "case-multi-turn-broadcast");
        assertThat(rawSummaryRows)
                .as("one raw test_case_eval_summaries row per turn")
                .hasSize(2);

        List<Map<String, Object>> rawScoreRows =
                analyticsTestDataHelper.findTestCaseEvalScoresByRunId(run.getId()).stream()
                        .filter(row -> "case-multi-turn-broadcast".equals(row.get("test_case_name")))
                        .toList();
        assertThat(rawScoreRows)
                .as("one test_case_eval_scores row per test case — not one per raw eval-summary row")
                .hasSize(1);
        assertThat(rawScoreRows).allSatisfy(row -> {
            assertThat(row.get("execution_status"))
                    .as("the aggregate is computed across all of this test case's rows, not just the failed turn")
                    .isEqualTo("FAILED");
            assertThat(row.get("score")).isNull();
            assertThat(row.get("passed")).isNull();
        });
    }

    private static final double ALL_THREE_SCORED = 1.9 / 3;
    private static final double OK_AND_FAILED_ONLY = 0.5;

    @Test
    @DisplayName("Mean: a metric skipped by its condition for a whole test case is excluded from that test case's "
            + "score, while a metric with an explicit null value still counts as zero; the run overall averages "
            + "each metric over the test cases that have it")
    void meanExcludesMetricSkippedByConditionForWholeTestCase() {
        TestSuiteResponseDto suite = createChatSuiteWithOverallScore("Suite Skipped Metric Mean", new Mean());

        SkippedMetricRun result = runSingleTurnSkippedMetricScenario(suite, "skip", "run");

        // Q01: MetricOk = 1.0, MetricNull = null (failed -> 0), MetricCond skipped -> (1.0 + 0) / 2
        assertThat(result.score("Q01")).isCloseTo(OK_AND_FAILED_ONLY, within(1e-9));
        // Q02: all three metrics present -> (1.0 + 0 + 0.9) / 3
        assertThat(result.score("Q02")).isCloseTo(ALL_THREE_SCORED, within(1e-9));
        // MetricCond exists for Q02 only, so its run-level average is 0.9: (1.0 + 0 + 0.9) / 3
        assertThat(result.overall()).isCloseTo(ALL_THREE_SCORED, within(1e-9));
    }

    @Test
    @DisplayName("WeightedMean: a metric skipped by its condition for a whole test case is excluded from that "
            + "test case's score (numerator and weight sum), while an explicit null value still counts as zero; "
            + "the run overall averages each metric over the test cases that have it")
    void weightedMeanExcludesMetricSkippedByConditionForWholeTestCase() {
        TestSuiteResponseDto suite =
                createChatSuiteWithOverallScore("Suite Skipped Metric Weighted Mean", threeEqualWeights());

        SkippedMetricRun result = runSingleTurnSkippedMetricScenario(suite, "skip", "run");

        assertThat(result.score("Q01")).isCloseTo(OK_AND_FAILED_ONLY, within(1e-9));
        assertThat(result.score("Q02")).isCloseTo(ALL_THREE_SCORED, within(1e-9));
        assertThat(result.overall()).isCloseTo(ALL_THREE_SCORED, within(1e-9));
    }

    @Test
    @DisplayName("Mean: when a metric's condition skips it for every test case, neither the test case scores nor the "
            + "run overall count it as zero (failed metric still counts as zero)")
    void meanExcludesMetricSkippedForEveryTestCase() {
        TestSuiteResponseDto suite = createChatSuiteWithOverallScore("Suite All Skipped Mean", new Mean());

        SkippedMetricRun result = runSingleTurnSkippedMetricScenario(suite, "skip", "skip");

        assertThat(result.score("Q01")).isCloseTo(OK_AND_FAILED_ONLY, within(1e-9));
        assertThat(result.score("Q02")).isCloseTo(OK_AND_FAILED_ONLY, within(1e-9));
        // MetricOk = 1.0, MetricNull = 0 (failed), MetricCond has no data anywhere -> (1.0 + 0) / 2
        assertThat(result.overall()).isCloseTo(OK_AND_FAILED_ONLY, within(1e-9));
    }

    @Test
    @DisplayName("WeightedMean: when a metric's condition skips it for every test case, neither the test case scores "
            + "nor the run overall count it as zero (failed metric still counts as zero)")
    void weightedMeanExcludesMetricSkippedForEveryTestCase() {
        TestSuiteResponseDto suite =
                createChatSuiteWithOverallScore("Suite All Skipped Weighted Mean", threeEqualWeights());

        SkippedMetricRun result = runSingleTurnSkippedMetricScenario(suite, "skip", "skip");

        assertThat(result.score("Q01")).isCloseTo(OK_AND_FAILED_ONLY, within(1e-9));
        assertThat(result.score("Q02")).isCloseTo(OK_AND_FAILED_ONLY, within(1e-9));
        assertThat(result.overall()).isCloseTo(OK_AND_FAILED_ONLY, within(1e-9));
    }

    @Test
    @DisplayName(
            "Mean: when all three metrics (ok, failed with null, conditional) produce a value for every test case, "
                    + "all of them count in both the test case scores and the run overall")
    void meanCountsAllMetricsWhenNoneIsSkipped() {
        TestSuiteResponseDto suite = createChatSuiteWithOverallScore("Suite None Skipped Mean", new Mean());

        SkippedMetricRun result = runSingleTurnSkippedMetricScenario(suite, "run", "run");

        assertThat(result.score("Q01")).isCloseTo(ALL_THREE_SCORED, within(1e-9));
        assertThat(result.score("Q02")).isCloseTo(ALL_THREE_SCORED, within(1e-9));
        assertThat(result.overall()).isCloseTo(ALL_THREE_SCORED, within(1e-9));
    }

    @Test
    @DisplayName("WeightedMean: when all three metrics (ok, failed with null, conditional) produce a value for every "
            + "test case, all of them count in both the test case scores and the run overall")
    void weightedMeanCountsAllMetricsWhenNoneIsSkipped() {
        TestSuiteResponseDto suite =
                createChatSuiteWithOverallScore("Suite None Skipped Weighted Mean", threeEqualWeights());

        SkippedMetricRun result = runSingleTurnSkippedMetricScenario(suite, "run", "run");

        assertThat(result.score("Q01")).isCloseTo(ALL_THREE_SCORED, within(1e-9));
        assertThat(result.score("Q02")).isCloseTo(ALL_THREE_SCORED, within(1e-9));
        assertThat(result.overall()).isCloseTo(ALL_THREE_SCORED, within(1e-9));
    }

    @Test
    @DisplayName("Mean, multi-turn: a metric whose condition is false on every turn of the test case is excluded from "
            + "the test case score and the run overall, while a failed (null) metric still counts as zero")
    void meanExcludesMetricSkippedOnEveryTurnOfMultiTurnTestCase() {
        TestSuiteResponseDto suite = createChatSuiteWithOverallScore("Suite Multi-Turn Skipped Mean", new Mean());

        SkippedMetricRun result = runMultiTurnSkippedMetricScenario(suite, "skip");

        assertThat(result.score("multi")).isCloseTo(OK_AND_FAILED_ONLY, within(1e-9));
        assertThat(result.overall()).isCloseTo(OK_AND_FAILED_ONLY, within(1e-9));
    }

    @Test
    @DisplayName("Mean, multi-turn: when all three metrics produce a value on every turn, all of them count in the "
            + "test case score and the run overall")
    void meanCountsAllMetricsOnEveryTurnOfMultiTurnTestCase() {
        TestSuiteResponseDto suite = createChatSuiteWithOverallScore("Suite Multi-Turn Scored Mean", new Mean());

        SkippedMetricRun result = runMultiTurnSkippedMetricScenario(suite, "run");

        assertThat(result.score("multi")).isCloseTo(ALL_THREE_SCORED, within(1e-9));
        assertThat(result.overall()).isCloseTo(ALL_THREE_SCORED, within(1e-9));
    }

    private static OverallScoreDefinition threeEqualWeights() {
        return new WeightedMean(List.of(
                new WeightedMetric("MetricOk", "score", BigDecimal.ONE),
                new WeightedMetric("MetricNull", "score", BigDecimal.ONE),
                new WeightedMetric("MetricCond", "score", BigDecimal.ONE)));
    }

    /** Per-test-case scores keyed by test case name, plus the run-level overall. */
    private record SkippedMetricRun(Map<String, Map<String, Object>> scoresByCase, double overall) {

        double score(String testCaseName) {
            return ((Number) scoresByCase.get(testCaseName).get("score")).doubleValue();
        }
    }

    /** Two single-turn test cases, {@code Q01} and {@code Q02}, whose {@code category} gates {@code MetricCond}. */
    private SkippedMetricRun runSingleTurnSkippedMetricScenario(
            TestSuiteResponseDto suite, String q01Category, String q02Category) {
        createSingleTurnCase(suite.getDatasetId(), "Q01", Map.of("prompt", "q one", "category", q01Category));
        createSingleTurnCase(suite.getDatasetId(), "Q02", Map.of("prompt", "q two", "category", q02Category));
        return runSkippedMetricScenario(suite, "Q01", "Q02");
    }

    /** One two-turn test case, {@code multi}, whose every turn has the given {@code category}. */
    private SkippedMetricRun runMultiTurnSkippedMetricScenario(TestSuiteResponseDto suite, String category) {
        createMultiTurnCase(
                suite.getDatasetId(),
                "multi",
                List.of(
                        Map.of("prompt", "turn zero", "category", category),
                        Map.of("prompt", "turn one", "category", category)));
        return runSkippedMetricScenario(suite, "multi");
    }

    /**
     * Attaches three metrics to the suite, runs it, and returns the {@code test_case_eval_scores} rows and run
     * overall. The metric provider is mocked by metric declaration: Accuracy ({@code MetricOk}) always scores
     * 1.0; Latency ({@code MetricNull}) always returns an explicit null value (row stays SUCCESS; stored as a
     * JSON null leaf, i.e. a failing zero sample); Relevance ({@code MetricCond}) scores 0.9 but its condition
     * is only true for rows whose {@code category} is {@code run}, so otherwise its key is absent from the
     * aggregated {@code metric_scores}.
     */
    private SkippedMetricRun runSkippedMetricScenario(TestSuiteResponseDto suite, String... testCaseNames) {
        metricDeclarationTestDataProvider.insertSeedMetricDeclarations();
        attachScoreMetric(suite, "00000000-0000-0000-0000-000000000001", "MetricOk", null);
        attachScoreMetric(suite, "00000000-0000-0000-0000-000000000002", "MetricNull", null);
        attachScoreMetric(suite, "00000000-0000-0000-0000-000000000003", "MetricCond", "data.category = 'run'");
        // WeightedMean references metrics by name; re-validate now that the suite's metrics are attached.
        metaTestDataHelper.refreshSuiteScoreWarnings(suite.getId());

        when(deploymentInvoker.invokeWithStreaming(any(), any(), any(), any(), any()))
                .thenReturn(chatReply("ok"));
        when(metricProviderClient.evaluate(anyString(), any(EvaluationRequestDto.class)))
                .thenAnswer(invocation -> {
                    EvaluationRequestDto request = invocation.getArgument(1);
                    BigDecimal value = switch (request.getMetricName()) {
                        case "Accuracy" -> BigDecimal.ONE;
                        case "Latency" -> null;
                        default -> new BigDecimal("0.9");
                    };
                    return EvaluationResponseDto.builder()
                            .metricName(request.getMetricName())
                            .output(Map.of(
                                    "score",
                                    MetricOutputFieldDto.builder()
                                            .type("value")
                                            .value(value)
                                            .build()))
                            .build();
                });

        TestSuiteRunResponseDto run = createRunAndAwaitTerminal(suite.getId(), 15);
        assertThat(run.getStatus()).isEqualTo(RunStatus.COMPLETED.name());

        Map<String, Map<String, Object>> scores = fetchTestCaseEvalScoresByTestCaseName(run.getId());
        assertThat(scores).containsOnlyKeys(testCaseNames);
        assertThat(scores.values())
                .allSatisfy(row -> assertThat(row.get("execution_status")).isEqualTo("SUCCESS"));
        return new SkippedMetricRun(scores, fetchRunOverall(run.getId()));
    }

    private void attachScoreMetric(
            TestSuiteResponseDto suite, String metricDeclarationId, String tsmdName, String condition) {
        String versionId = UUID.randomUUID().toString();
        metricDeclarationTestDataProvider.insertVersionWithSchemas(
                versionId, metricDeclarationId, 1, "{}", "{}", "{\"properties\":{\"score\":{\"type\":\"number\"}}}");
        metaTestDataHelper.createTestSuiteMetricDefinition(
                suite.getId(),
                UUID.fromString(metricDeclarationId),
                UUID.fromString(versionId),
                tsmdName,
                "[]",
                "[{\"property\": \"value\", \"source\": {\"$type\": \"TestCase\", \"columnName\": \"category\"}}]",
                condition);
    }

    private Map<String, Map<String, Object>> fetchTestCaseEvalScoresByTestCaseName(UUID runId) {
        StructuredQuery query = new StructuredQuery(
                "test_case_eval_scores",
                new ComparisonNode(
                        ComparisonOp.EQ,
                        List.of(new FieldExpr("test_suite_run_id"), new ValueExpr(ValueType.UUID, runId.toString()))),
                QueryMode.ROW,
                false,
                List.of(
                        new OutputColumn(new FieldExpr("test_case_name"), null),
                        new OutputColumn(new FieldExpr("execution_status"), null),
                        new OutputColumn(new FieldExpr("score"), null)),
                null,
                null,
                null,
                new OffsetPage(0, 100, false));
        QueryResultPage page = queryRepository.execute(query);
        Map<String, Map<String, Object>> byName = new HashMap<>();
        for (Map<String, Object> row : page.rows()) {
            byName.put((String) row.get("test_case_name"), row);
        }
        return byName;
    }

    /**
     * Same shape as {@link AbstractMultiTurnFunctionalTest#createChatSuite(String)}, plus
     * {@code overallScore: mean} — the base helper leaves {@code overallScore} unset (system default),
     * which this test needs configured so both Phase 2's per-row score and Phase 3's run-level overall are
     * actually computed.
     */
    private TestSuiteResponseDto createChatSuiteWithMeanOverallScore(String name) {
        return createChatSuiteWithOverallScore(name, new Mean());
    }

    private TestSuiteResponseDto createChatSuiteWithOverallScore(String name, OverallScoreDefinition overallScore) {
        TestSuiteRequestDto request = TestSuiteRequestDto.builder()
                .name(name + " " + UUID.randomUUID())
                .deploymentRef(DeploymentReferenceDto.builder()
                        .id("deployment-1")
                        .name("Deployment One")
                        .version("v1")
                        .build())
                .endpointRef(EndpointContractDto.builder()
                        .method(HttpMethod.POST)
                        .relativeUrlPattern("/v1/chat")
                        .requestBodySchema(JsonRequestBodySchemaDto.builder()
                                .schema(Map.of("type", "object", "properties", Map.of()))
                                .build())
                        .build())
                .datasetId(newDatasetWithSchema(List.of(
                        FieldDefinitionDto.builder()
                                .name("prompt")
                                .type(SchemaFieldType.STRING)
                                .required(true)
                                .perTurn(true)
                                .build(),
                        FieldDefinitionDto.builder()
                                .name("category")
                                .type(SchemaFieldType.STRING)
                                .required(false)
                                .perTurn(true)
                                .build())))
                .requestTemplate(RequestTemplateDto.builder()
                        .urlTemplate("/v1/chat")
                        .body(JsonRequestBodyDto.builder()
                                .content(Map.of("messages", List.of(Map.of("role", "user", "content", "${{prompt}}"))))
                                .build())
                        .build())
                .inputBindings(List.of(InputBindingDto.builder()
                        .templateVariable("prompt")
                        .dataField("prompt")
                        .build()))
                .responseColumns(List.of(ResponseColumnDefinitionDto.builder()
                        .name("answer")
                        .expression("choices[0].message.content")
                        .type(SchemaFieldType.STRING)
                        .build()))
                .overallScore(overallScore)
                .build();

        ResponseEntity<TestSuiteResponseDto> response =
                restTemplate.postForEntity(apiUrl("/test-suites"), jsonEntity(request), TestSuiteResponseDto.class);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        return response.getBody();
    }

    private Map<String, EvalSummary> fetchEvalSummariesByTestCaseName(UUID runId) {
        List<Map<String, Object>> rows = analyticsTestDataHelper.findEvalSummariesByRunId(runId);
        Map<String, EvalSummary> byName = new HashMap<>();
        for (Map<String, Object> row : rows) {
            UUID id = UUID.fromString((String) row.get("id"));
            EvalSummary summary = evalSummaryRepository.findById(id).orElseThrow();
            byName.put((String) row.get("test_case_name"), summary);
        }
        return byName;
    }

    private List<Map<String, Object>> fetchEvalSummariesForTestCase(UUID runId, String testCaseName) {
        return analyticsTestDataHelper.findEvalSummariesByRunId(runId).stream()
                .filter(row -> testCaseName.equals(row.get("test_case_name")))
                .toList();
    }
}
