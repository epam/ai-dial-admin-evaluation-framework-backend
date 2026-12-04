## MODIFIED Requirements

### Requirement: Statistics and overall score recomputed over matched test cases
The system SHALL recompute, per run, each built-in per-metric statistic for every numeric metric field discovered from the run's metric snapshots, plus the run-level `overall` score. The population SHALL be scoped to **test cases that have no unmatched row** — i.e. every one of the test case's rows for that run and computation matched. A test case whose row count differs between the two runs (some rows matched, some unmatched) SHALL be excluded from its own run's statistics entirely, not partially included via its matched rows alone; this is the same `unmatchedEvalTestCaseIds` population excluded via `NOT (test_case_id IN …)`.

`overall` SHALL follow the same inclusion rule as the persisted computation: a non-null definition is always computed; a null definition is computed only when the run has exactly one discovered numeric metric field. The definition SHALL be resolved against the run's **full** discovered field list; fields with no matched values are excluded by the presence rule (the mean's presence-based denominator), not by narrowing the list.

An entry whose aggregate evaluates to SQL NULL SHALL be omitted from `scores`, so a returned `value` is never null.

Each entry's `metricScoreName` SHALL be the built-in statistic name (`AVG`, `P10`, `P90`, `MIN`, `MAX`) or `overall`, and `metricName` SHALL use the persisted `<tsmdName>.<outputField>` form — byte-identical to the corresponding `metric_score_results.metric_name`, with dots inside a tsmd name preserved. `metricName` SHALL NOT be derived by splitting a persisted value on `.`.

Recomputed values SHALL NOT be persisted; the endpoint SHALL NOT write to or read from stored metric-score results.
Status: **Implemented**

#### Scenario: Full overlap reproduces the persisted values
- **WHEN** two runs have identical test-case populations, so every row matches
- **THEN** each returned score equals the corresponding persisted metric-score result for that run and computation

#### Scenario: A null aggregate is omitted
- **WHEN** a discovered metric field has no numeric values among the matched rows
- **THEN** that field's entries are absent from `scores` rather than present with a null `value`

#### Scenario: Default overall is computed for a single metric field
- **WHEN** a run's suite snapshot has no `overallScore` definition and the run discovered exactly one numeric metric field
- **THEN** `overall` is returned as that field's average over the matched rows

#### Scenario: Default overall is skipped for multiple metric fields
- **WHEN** a run's suite snapshot has no `overallScore` definition and the run discovered more than one numeric metric field
- **THEN** no `overall` entry is returned for that run

#### Scenario: A mean definition leaves a discovered field with no values out of the average
- **WHEN** a run's `overallScore` is a mean and one of its discovered metric fields has no values among the matched rows
- **THEN** `overall` is computed over the remaining fields only (that field is excluded from numerator and denominator, as for the persisted run-level `overall`), not divided by the full discovered field count

#### Scenario: Nothing is persisted
- **WHEN** a comparison is requested
- **THEN** no metric-score result row is created, updated or deleted, and the persisted full-population values remain unchanged

