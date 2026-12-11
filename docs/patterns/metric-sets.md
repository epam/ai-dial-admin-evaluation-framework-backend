# Metric Sets (shared metric definitions)

A **Metric Set** is a named group of metric definitions (TSMDs) that suites attach. Modelled on
[Dataset](dataset-entity.md) (`PUBLIC`/`PRIVATE`, optimistic `version`, `If-Match`/`ETag`, publish, clone, dependents,
`FOR UPDATE` row locks), with one difference: a suite attaches **many** sets, not one.

## Model

- `metric_sets` (visibility, `version`, partial unique index on `LOWER(name)` for PUBLIC only).
- `test_suite_metric_definitions.metric_set_id` owns each metric (the old `test_suite_id` is gone). Unique per set on
  `(metric_set_id, LOWER(name))`.
- `test_suite_metric_sets (test_suite_id, metric_set_id)` is the many-to-many link. `ON DELETE CASCADE` to suites,
  `ON DELETE RESTRICT` to sets, so a set with dependents cannot be deleted.
- **A suite has at most one PRIVATE set ("the private set") and a PRIVATE set belongs to exactly one suite.**
  `tg_test_suite_metric_sets_private_guard` raises `P0001` `PRIVATE_METRIC_SET_ALREADY_ATTACHED` /
  `SUITE_ALREADY_HAS_PRIVATE_METRIC_SET`; the app pre-checks mirror it and `DefaultExceptionHandler` maps both the
  `MetricSetRuleException` and the raw trigger error to the same fixed 409 messages.
- Migration V1.41 backfills one PRIVATE set per suite with metrics (set id = suite id, name `METRIC_SET_<id>`).

## Lock order (everywhere)

Set rows first, **all affected sets in ascending id in one statement** (`MetricSetRepository.findAllByIdsForUpdate`),
then suite rows in ascending id. Two writers that could put the same metric name into one suite then always serialize
on a common set row. Use `MetricNameCollisionChecker.lockSets` / `lockAffectedSets`; never lock sets one by one.

## Name collision rule

A metric name is unique, ignoring case, across the sets attached to one suite. Within a set the unique index is the
constraint; across sets only the application can check, in `MetricNameCollisionChecker`:

| Check | When |
|-------|------|
| `assertNoCollisionAcross` | attaching sets to a suite (`PUT /test-suites/{id}/metric-sets`), suite clone |
| `assertNameFreeForWrite` | create or rename of a metric, against every suite the set is attached to |
| `assertNamesFreeInSuite` | copying metrics into a suite: set clone with `bindToSuiteId`, detach |

All throw `MetricSetRuleException(METRIC_NAME_COLLISION)` (409). Destructive edits of a PUBLIC set that a dependent
suite's `overallScore`/`testCaseOverallScore` references (`metric::<name>::<field>`) are refused with
`METRIC_SET_METRIC_IN_USE` (`MetricSetUsageChecker`).

## Alias: `/test-suites/{id}/metric-definitions`

Kept for compatibility (`TestSuiteMetricDefinitionService`). Reads return the **union** of the attached sets, each
metric with `metricSetId`. `POST` appends to the suite's private set, created silently when missing (so after the
private set is published or deleted the next add creates a new one), after the collision check, in one transaction.
`PUT`/`DELETE` work on any metric of the union, **including metrics of an attached PUBLIC set**: that is an edit of the
shared set (row lock, guards, `version` bump, every dependent suite refreshed). Deleting the last metric of a PRIVATE
set deletes the set; an empty PUBLIC set is kept.

## Validation

- Stored `is_valid`/`validation_warnings` on a TSMD are the **suite-independent** result (declaration/version
  consistency, `condition` syntax, binding shape), computed on write.
- Binding validity against the dataset schema and the suite's response-column union is **per suite**, computed on read
  by `SuiteMetricContextValidator` (alias reads report it; `findAllEnabledAndValidAggregatedByTestSuiteId` filters on
  it). One shared metric can be valid for one suite and invalid for another.
- **Suite `valid`/warnings stay configuration-only** and are not affected by metric context validity (see
  [suite-validity-and-run-guards](suite-validity-and-run-guards.md)). Score-reference warnings resolve over the union
  of attached sets and are refreshed by `MetricSetSuiteProvider.refreshScoreWarnings`; `MetricSetDependents` fans a
  set edit out to every dependent suite, one suite's failure logged and isolated.

## Clone, detach, run

- **Suite clone** (`TestSuiteCloneService` + `MetricSetCloneService`): the PRIVATE set is always copied (fresh ids,
  `@ef/suites/{old}/` → `@ef/suites/{new}/` rewrite), PUBLIC sets are shared by reference. `metricSetIds` replaces only
  the PUBLIC sets, like `datasetId`; a PRIVATE id there is a 409.
- **Set clone** (`POST /metric-sets/{id}/clone`): PUBLIC copy, or with `bindToSuiteId` merged into that suite's private
  set. **Detach** (`POST /test-suites/{id}/metric-sets/{setId}/detach`) does the same merge and unattaches the PUBLIC
  set. Standalone clone and detach copy bindings verbatim (no file rewrite: a PUBLIC set has no single source suite).
- **Run**: `TestSuiteEvaluationJob` reads enabled, valid metrics across all attached sets through the link-table join.
  `run_metric_snapshots` content is unchanged, so past runs are stable.

## Gotchas

- `MetricSetSuiteProvider`, `MetricSetDependents` and `MetricSetQueryService` depend only on repositories (and each
  other) so `TestSuiteService` ↔ `MetricSetService` has no cycle; keep it that way, never inject `TestSuiteService`
  into the metric-set services.
- Functional tests that attach through `MetricSetRepository` directly need a transaction **and**
  `TransactionTimestampContext.initializeIfAbsent()` when using a `TransactionTemplate`; otherwise use
  `MetaTestDataHelper.attachMetricSet`.
