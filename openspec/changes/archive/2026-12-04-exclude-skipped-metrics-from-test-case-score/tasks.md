## 1. Failing functional tests (red first)

- [x] 1.1 Investigate how to produce a `SUCCESS` result row whose metric output is an explicit JSON `null` value (check `MetricOutputMapper`/`MetricEvaluationWorker`); record the finding as a comment in the test (done: approach decided, or null-metric dropped from the e2e test with unit coverage noted)
  - Finding: a `Success` response whose field is `type("value")` with a null value is stored as a JSON null leaf and the row stays SUCCESS (`MetricOutputMapper.mapResponseValues`); a provider `error` type flips the row to FAILED (`checkForErrors`).
- [x] 1.2 Add Mean/WeightedMean end-to-end tests to `TestCaseMetricScoreAggregationEndToEndFunctionalTests`: single-turn `Q01`/`Q02`, metrics ok=1.0, null/failed, condition-gated; assert per-test-case score via `test_case_eval_scores` (done: tests compile)
- [x] 1.3 Add run-level `overall` assertions and the scenarios "metric skipped for every test case" and "all three metrics scored" for Mean and WeightedMean, plus the same two scenarios for a multi-turn test case (Mean) (done: tests compile)
- [x] 1.4 Run `./gradlew test --tests "com.epam.aidial.evaluation.functional.PostgresFunctionalTests\$TestCaseMetricScoreAggregationEndToEndTests"` and confirm the "skipped for every test case" run-level tests FAIL with ~0.333 for the expected reason (done: red output captured; per-test-case assertions already green)

## 2. DSL `nullif` and resolver change

- [x] 2.1 Add `nullif(a, b)` `QueryFunction` bean to `BuiltInQueryFunctions` (exactly two args, `BigDecimal` cast, `ValidationException` otherwise) plus unit test alongside existing function tests (done: test passes)
- [x] 2.2 Make `OverallScoreDefinitionResolver` build presence-based `nullif` denominators for `Mean` and `WeightedMean` at every scope; remove `AbsentMetricPolicy` and the constant-denominator branches; update class javadoc (done: `OverallScoreDefinitionResolverTest` updated and passing)
- [x] 2.3 `TestCaseScoreComputer` uses the 3-argument `resolve` again; update `TestCaseScoreComputerTest` (done: tests pass)
- [x] 2.4 Verify `NULL` aggregate result handling in `TestCaseScoreComputer`/score writer and the run-level executor (done: all-absent case yields null score / no `overall` row without error)
  - Finding: no guard needed — `TestCaseScoreComputer` already maps a NULL aggregate to a null score (`meanWithNullAggregateYieldsNullScore`), and `MetricScoreComputationExecutor.computeOverall` omits a null result.
- [x] 2.5 Rename/update `MetricScoreComputationFunctionalTests.computesWeightedMeanWithMissingMetricAsZero` (now `excludesWeightedMeanMetricMissingFromRunData`, expects 0.5); run the red functional tests from group 1, `MetricScoreComputationFunctionalTests` and the `query.service.metricscore.*` unit tests; all green; run `./gradlew spotlessApply checkstyleMain checkstyleTest` (done: all pass)

## 3. Docs and specs

- [x] 3.1 Update `docs/patterns/overall-score-definition.md` (single exclusion rule at both scopes; failed null still 0) and `docs/patterns/query-dsl-function-catalog.md` (add `nullif`) (done: docs reflect behaviour)
- [x] 3.2 Delta specs under the change: `eval-summary-scoring`, `metric-score-statistics`, `run-comparison-metric-scores`, `conditional-metric-execution`, `structured-query-model` (`nullif`); main specs update on archive sync (done: specs updated)
- [x] 3.3 Check TSMD `condition` OpenAPI descriptions/examples for wording implying a skipped metric counts as 0 and fix if present (done: `condition` description updated in `TestSuiteMetricDefinitionResponseDto`; verify via `git diff src/main/java/com/epam/aidial/evaluation/service/domain/dto/TestSuiteMetricDefinitionResponseDto.java`)
- [x] 3.4 Review `openspec/specs/README.md` per Spec Index Maintenance Policy; update only if a summary became inaccurate (done: index reflects current specs)
