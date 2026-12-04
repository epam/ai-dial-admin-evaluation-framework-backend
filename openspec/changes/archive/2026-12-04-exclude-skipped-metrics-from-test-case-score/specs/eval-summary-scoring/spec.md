## MODIFIED Requirements

### Requirement: Per-row overall score computed from per-test-case aggregated metric scores
The system SHALL compute a per-row `score` (Double) for each `EvalSummary`, sourced from the suite's
effective per-row score definition (`Mean` or `WeightedMean` — `CustomFunction` is not a valid
`testCaseOverallScore`, see the dedicated requirement below). The effective per-row definition is
resolved once per run, before Phase 2 starts, by `TestSuiteEvaluationJob`: the suite's snapshotted
`testCaseOverallScore` when present, otherwise its snapshotted `overallScore` **unless `overallScore` is a
`CustomFunction`**, in which case there is no effective per-row definition (see `test-suites`,
`suite-run-snapshot`).

The system SHALL compute the score **per test case**, not per row: every `EvalSummary` row belonging to
the same test case (in the same computation) SHALL receive one, identical score. For `Mean` or
`WeightedMean`, the system SHALL build the query directly against the `test_case_metric_scores` entity
(see `test-case-metric-score-aggregation`) — `avg(metric_scores::<name>::avg)` per configured metric,
composed into the run-level `overall` formula (see `metric-score-statistics`) — then
graft `test_case_id IN (:ids)`/`GROUP BY test_case_id` onto it, but **only for the test cases whose
per-test-case `execution_status` aggregate (see the dedicated requirement above) is `SUCCESS`** —
turning it into one value per (non-failed) test case.

A metric **absent** from a test case's aggregated data entirely (never dispatched, or skipped because its
`condition` was `false` or errored on every row — see `conditional-metric-execution`) SHALL be excluded from
the per-test-case score: it SHALL contribute neither to the numerator nor to the denominator (for
`WeightedMean`, its weight is likewise excluded from the weight sum). A metric whose aggregated data exists
— including one whose only samples are explicit JSON `null` (failed, counted as `0` by
`test-case-metric-score-aggregation`) — SHALL count normally. A metric that fired on only some of the test
case's rows is not affected, since its aggregated `avg` is computed over just the rows it fired on. When no
configured metric has aggregated data for the test case, the score SHALL be `null` (never a division error).
The run-level `overall` follows the same rule (see
`metric-score-statistics`).

This SHALL be issued as one SQL query per chunk of test cases (not one query per row or per test case),
scoped only to that chunk's `SUCCESS`-aggregate test cases, after the last Phase-2 flush has written all
`EvalSummary` rows and once the chunk's `execution_status` aggregates are computed.

If there is no effective per-row definition (neither `testCaseOverallScore` nor a non-`CustomFunction`
`overallScore` is configured), `score` SHALL be `null` for every row. If a test case's `execution_status`
aggregate is `FAILED`, `score` SHALL be `null` for every row of that test case regardless of whether an
effective per-row definition is configured.
Status: **Implemented**

Implementation notes: `OverallScoreDefinitionResolver` (presence-based denominator, shared with the run-level
`overall`; invoked by `TestCaseScoreComputer`), `BuiltInQueryFunctions` (`nullif`).

#### Scenario: One query per chunk, not per row or per test case
- **WHEN** a run's `EvalSummary` rows span M distinct test cases (M no larger than the batch size), for a suite with an effective per-row `Mean`/`WeightedMean` definition, and all M test cases have a `SUCCESS` execution-status aggregate
- **THEN** exactly one additional SQL query SHALL be issued against `test_case_metric_scores` to compute scores for all M test cases

#### Scenario: Mean and WeightedMean produce one score per test case, shared by every row
- **WHEN** a suite's effective per-row definition is `Mean` or `WeightedMean`, and a test case has multiple `EvalSummary` rows (multiple turns/requests/reruns) in the same computation, and that test case's execution-status aggregate is `SUCCESS`
- **THEN** every one of that test case's rows SHALL receive the identical `score`, computed once from the test case's aggregated per-metric `avg` values in `test_case_metric_scores`

#### Scenario: A condition-skipped metric is excluded from the Mean score
- **WHEN** a suite's effective per-row definition is `Mean` with three metrics, and for a given test case one metric aggregates to `1.0`, one metric's only sample is an explicit `null` (failed), and one metric was skipped by its `condition` on every row (absent from `metric_scores`), and the test case's execution-status aggregate is `SUCCESS`
- **THEN** the test case's `score` SHALL be `0.5` (`(1.0 + 0) / 2`), not `0.333`

#### Scenario: A condition-skipped metric is excluded from the WeightedMean score
- **WHEN** a suite's effective per-row definition is `WeightedMean` with weights `1`, `1`, `1` over the same three metrics and data as the Mean scenario above
- **THEN** the test case's `score` SHALL be `0.5`, with the skipped metric's weight excluded from the weight sum

#### Scenario: A failed (null) metric still counts as zero
- **WHEN** a metric's only samples for a test case are explicit JSON `null` values and the test case is `SUCCESS`
- **THEN** that metric SHALL still be counted in numerator (as `0`) and denominator of the test case's score

#### Scenario: Every metric absent yields a null score
- **WHEN** a `SUCCESS` test case's `metric_scores` contains none of the configured metrics
- **THEN** its `score` and `passed` SHALL be `null` and the computation SHALL NOT fail

#### Scenario: No effective score definition configured
- **WHEN** the suite's snapshotted `testCaseOverallScore` and `overallScore` are both absent
- **THEN** every row's `score` and `passed` SHALL be `null`, and no additional SQL query SHALL be issued for that batch

#### Scenario: A CustomFunction overallScore with no testCaseOverallScore yields no per-row score
- **WHEN** the suite's snapshotted `overallScore` is a `CustomFunction` and `testCaseOverallScore` is absent
- **THEN** there is no effective per-row definition — every row's `score` and `passed` SHALL be `null`, and no additional SQL query SHALL be issued for that batch — regardless of whether the `CustomFunction` would have produced a real (row-safe) or degenerate (population-dependent) value if it had been evaluated

#### Scenario: A test case with a FAILED execution-status aggregate is excluded from the score query
- **WHEN** a Phase-2 flush batch contains test cases with a mix of `SUCCESS` and `FAILED` execution-status aggregates, for a suite with an effective per-row `Mean`/`WeightedMean` definition
- **THEN** the per-test-case score SQL query SHALL be scoped only to the `SUCCESS`-aggregate test case ids; the `FAILED`-aggregate test cases SHALL receive `score = null` without their ids appearing in that query
