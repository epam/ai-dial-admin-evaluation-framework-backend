## ADDED Requirements

### Requirement: Skipped metrics are excluded from the test-case score and the run-level overall
A metric omitted from results because its `condition` evaluated to `false` (or errored) SHALL NOT count as `0` in a `Mean`/`WeightedMean` score: it SHALL be excluded from both numerator and denominator, both in the per-test-case score (a metric skipped on every row of a test case, see `eval-summary-scoring`) and in the run-level `overall` (a metric skipped for every test case of the run, see `metric-score-statistics`). This is distinct from a metric that ran and failed (explicit null value), which still counts as `0`.
Status: **Implemented**

#### Scenario: Condition-skipped metric does not lower the test case score
- **WHEN** a suite has three metrics, one scoring `1.0`, one failing with a null value, and one whose `condition` is `false` for a test case
- **THEN** that test case's `Mean` score is `0.5`, not `0.333`

#### Scenario: Condition-skipped metric does not lower the run overall
- **WHEN** the same three metrics run on a suite whose third metric's `condition` is `false` for every test case (single-turn or multi-turn)
- **THEN** the run's `Mean`/`WeightedMean` `overall` is `0.5`, not `0.333`

Implementation notes: `OverallScoreDefinitionResolver` (presence-based denominator), used by `TestCaseScoreComputer` and `MetricScoreComputationExecutor`.
