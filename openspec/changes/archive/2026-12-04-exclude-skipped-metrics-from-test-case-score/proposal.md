## Why

GitHub issue #342: for a test case where one metric is skipped by its `condition`, the per-test-case overall score
counts the skipped metric as `0` in the average. A suite with three metrics (one scoring 1.0, one failed, one
condition-skipped) shows `0.333` instead of the expected `0.5`. A skipped metric did not run, so it must not drag the
score down; a *failed* metric (explicit JSON `null` leaf) still must. The same defect affects the run-level `overall`
whenever a metric is skipped for every test case of the run.

Root cause: `OverallScoreDefinitionResolver.meanExpr`/`weightedMeanExpr` coalesce an absent metric's `avg` to `0` in the
numerator **and** keep it in the denominator (`n = metricKeys.size()`, or the full weight sum). The existing
`eval-summary-scoring` and `metric-score-statistics` specs codify this ("absent metric is coalesced to zero"), which
contradicts the intent of `conditional-metric-execution` (a `false` condition omits the metric).

## What Changes

- **Goals**: `Mean` and `WeightedMean` scores — per-test-case `score`/`passed` **and** run-level `overall` — exclude
  metrics that are *absent* from the grouped scope's aggregated `metric_scores` from both the numerator and the
  denominator. Explicit-null (failed) metrics keep counting as `0`. One rule at both scopes, same as multi-turn already
  gets within a single metric (its `avg` only covers rows where the metric fired).
- **Non-goals**: `CustomFunction` is untouched. No DB schema, configuration, or API contract change; the only DTO touch is description text (no schema or contract change; description text only).
- The earlier reason for keeping run-level at coalesce-to-0 (a metric with no data anywhere signals a misconfigured,
  e.g. unresolved `WeightedMean` name) no longer holds: unresolved names make the suite `isValid=false` and run creation
  rejects invalid suites.
- Add a generic `nullif(a, b)` function to the Query DSL catalog (needed for a presence-based denominator and to avoid
  division by zero).
- `OverallScoreDefinitionResolver` builds a presence-based denominator (`nullif(add(present(k)...), 0)`); the previous
  constant-`n` / weight-sum form and the `AbsentMetricPolicy` switch are removed.
- If no metric has data in the scope the result is `NULL` (no divide-by-zero): a `NULL` per-test-case score, and no
  run-level `overall` row.
- Risk: previously stored scores are not recomputed; only new runs/computations are affected. Run comparison
  (`FilteredMetricScoreAggregator`) also resolves `overall` through the resolver and picks up the same rule.
- Test plan: failing end-to-end functional tests first (Mean + WeightedMean + multi-turn, condition-skipped metric,
  asserting per-test-case score and run overall), then resolver/DSL unit tests.
- Status: **Implemented**

## Capabilities

### New Capabilities
<!-- none -->

### Modified Capabilities
- `eval-summary-scoring`: per-test-case score — a metric absent from a test case's aggregated data is excluded from
  numerator and denominator instead of being coalesced to zero; failed (null) metrics still count as zero.
- `metric-score-statistics`: run-level `Mean`/`WeightedMean` `overall` follows the same exclusion rule.
- `run-comparison-metric-scores`: the recomputed `overall` follows the same rule (a field with no values among the matched rows is excluded, not counted as zero), keeping it consistent with the persisted run-level `overall`.
- `conditional-metric-execution`: states that a condition-skipped metric is excluded from the test-case score and the
  run overall.
- `structured-query-model`: function catalog gains `nullif(a, b)`.

## Impact

- Code: `OverallScoreDefinitionResolver`, `TestCaseScoreComputer` (back to the 3-argument `resolve`),
  `BuiltInQueryFunctions` (new `nullif` bean) under `com.epam.aidial.evaluation.query.service`.
- DTO: `TestSuiteMetricDefinitionResponseDto` (`condition` `@Schema` description text only; no schema or contract change).
- Tests: `TestCaseMetricScoreAggregationEndToEndFunctionalTests`, `MetricScoreComputationFunctionalTests`,
  `OverallScoreDefinitionResolverTest`, `TestCaseScoreComputerTest`, DSL function tests.
- Docs: `docs/patterns/overall-score-definition.md`, `docs/patterns/query-dsl-function-catalog.md`, the specs above.
