# Metric Sets (shared metric definitions)

A **Metric Set** is a named group of metric definitions (TSMDs) that suites attach. Modelled on
[Dataset](dataset-entity.md) (`PUBLIC`/`PRIVATE`, optimistic `version`, `If-Match`/`ETag`, publish, clone, dependents),
with one difference: a suite attaches **many** sets, not one.

## Model

- `metric_sets` (visibility, `version`, partial unique index on `LOWER(name)` for PUBLIC only).
- `test_suite_metric_definitions.metric_set_id` owns each metric (the old `test_suite_id` is gone). Unique per set on
  `(metric_set_id, LOWER(name))`. A metric has no suite of its own: the `testSuiteId` on suite-scoped responses is the
  suite the metric was read through, filled in by the mapper, not a model field.
- `test_suite_metric_sets (test_suite_id, metric_set_id)` is the many-to-many link. `ON DELETE CASCADE` to suites,
  `ON DELETE RESTRICT` to sets, so a set with dependents cannot be deleted.
- **A suite has at most one PRIVATE set ("the private set") and a PRIVATE set belongs to exactly one suite.**
  `tg_test_suite_metric_sets_private_guard` raises `P0001` `PRIVATE_METRIC_SET_ALREADY_ATTACHED` /
  `SUITE_ALREADY_HAS_PRIVATE_METRIC_SET`; the app pre-checks mirror it and `DefaultExceptionHandler` maps both the
  `MetricSetRuleException` and the raw trigger error to the same fixed 409 messages.
- Migration V1.41 backfills one PRIVATE set per suite with metrics (set id = suite id, name `METRIC_SET_<id>`).

## Concurrency

Row locks, all held until the transaction ends:

- **Set row, by the trigger:** `tg_test_suite_metric_sets_private_guard` takes `SELECT ... FOR UPDATE` on the
  `metric_sets` row on **every** attach (PUBLIC sets included; it locks before it checks the visibility, like the
  dataset binding trigger) and, for a PRIVATE set, then on the `test_suites` row.
- **Suite row, by the application:** `MetricSetService.findOrCreatePrivateSet` takes `SELECT ... FOR UPDATE` on the
  `test_suites` row, only when the suite has no private set yet.
- **Implicit:** every `UPDATE metric_sets` (version bump, name/description, publish) locks the set row until commit,
  so two writers of one set queue; foreign-key checks take `FOR KEY SHARE` on the referenced set row, which only
  blocks a concurrent delete of the set.

The Java code never takes `SELECT ... FOR UPDATE` on a set row. What decides each race:

| Race | Guard |
|------|-------|
| Two edits of one set's name/description | optimistic `version` (`If-Match` required on `PUT /metric-sets/{id}`; `publish` writes with a `version` predicate) -> 409 `VERSION_CONFLICT` |
| Two metric writes in one set | optional `If-Match` on `/metric-sets/{id}/metric-definitions` writes; every write bumps the set `version` (guarded by it when given) and returns it as `ETag`. Without `If-Match` the write is unconditional (the legacy suite endpoint never sends one) |
| Two replaces of a suite's PUBLIC sets | an attachment change bumps the suite `version`, **always** guarded by the version the replace read at its start (the collision check and the cap ran against that state), so the second of two overlapping replaces gets 409 `VERSION_CONFLICT` instead of leaving their union behind. The optional `If-Match` additionally covers changes between the client's read and its PUT |
| Two first metric adds through the legacy suite endpoint | `MetricSetService.findOrCreatePrivateSet` re-checks under the suite-row lock before creating the private set, so both adds share one set |
| PRIVATE-set invariants otherwise (explicit create-and-bind, attach) | DB trigger `tg_test_suite_metric_sets_private_guard`; the loser gets the fixed 409 |
| Delete a set while it is attached | FK `ON DELETE RESTRICT` (`deletePublicSet` maps it to the same 409) |
| Same metric name added to two sets of one suite concurrently | pre-checks are best-effort; a leftover duplicate is flagged on read, refused at run creation and skipped by the run's metric read (below) |
| Metric removed from a PUBLIC set while a suite's score is saved referencing it | `METRIC_SET_METRIC_IN_USE` is a best-effort pre-check; a dangling reference shows as a score-reference warning (`ScoreReferenceValidator`, refreshed after every write) |

Lock order is set row, then suite row, on every path that takes both: the trigger, replacing a suite's sets (attach,
then refresh and bump the suite), and an edit of a set (bump its version, then refresh its suites). The one path that
locks the suite first, `findOrCreatePrivateSet`, then locks only the set row it has just created, which no other
transaction can hold, so the order cannot invert and these paths cannot deadlock each other.

A duplicate name across a suite's sets is detected by `MetricNameCollisionChecker.findDuplicateNames` (used by the
`createRun` guard and by `TestSuiteMetricDefinitionService.findAllEnabledAndValidAggregatedByTestSuiteId`, which skips
the duplicated name so its `metric::<name>::...` columns cannot collide) and by
`SuiteMetricContextValidator.validateAll`, which marks every metric of the duplicated name invalid (`INVALID_INPUT` on
`$.name`) in alias reads. Suite `valid` stays config-only.

## Suite version and ETag

The attached sets are part of the suite's representation (`metricSetIds`), so **explicit** attachment changes bump the
suite `version`: `PUT /test-suites/{id}/metric-sets` (when something changed), detach, `POST /metric-sets` with
`bindToSuiteId`, set clone with `bindToSuiteId` when it creates the private set, and `DELETE` of a PRIVATE set. The
private set created or dropped **implicitly** by the legacy `/test-suites/{id}/metric-definitions` endpoints does not
bump it, so those clients' suite `ETag`s stay valid. The bump goes through `MetricSetSuiteProvider.bumpVersion`, which
delegates to the suite domain's `TestSuiteConcurrencyControl` (it also owns the suite row lock).

## Name collision rule

A metric name is unique, ignoring case, across the sets attached to one suite. Within a set the unique index is the
constraint; across sets only the application can check, in `MetricNameCollisionChecker`:

| Check | When |
|-------|------|
| `assertNoCollisionAcross` | attaching sets to a suite (`PUT /test-suites/{id}/metric-sets`), suite clone |
| `assertNameFreeForWrite` | create or rename of a metric in **any** set: one query (`MetricSetRepository.findSuiteNamesWithMetricNameInOtherSets`, indexed by `uq_tsmd_set_name`) over every suite the set is attached to |
| `assertNamesFreeInSuite` | copying metrics into a suite: set clone with `bindToSuiteId`, detach |

All throw `MetricSetRuleException(METRIC_NAME_COLLISION)` (409), naming the affected suites. Destructive edits of a
PUBLIC set that a dependent suite's `overallScore`/`testCaseOverallScore` references (`metric::<name>::<field>`) are
refused with `METRIC_SET_METRIC_IN_USE` (`MetricSetUsageChecker`, which reads the references through
`ScoreReferenceValidator.referencedMetricNames`).

## EF-managed file references

Metric constant bindings may hold EF-managed file references: suite files (`@ef/suites/{suiteId}/...`, deleted with
their suite) and dataset files (`@ef/datasets/{datasetId}/...`, deleted with their dataset; a PRIVATE dataset goes with
its suite, and a PUBLIC dataset is protected only by the suites bound to it, not by metrics referencing its files).
`MetricSetFileRefGuard` keeps them out of places their owner's lifecycle does not cover (409
`FILE_REFERENCE_IN_SHARED_METRIC_SET`, naming the metrics):

| Operation | Rule |
|-----------|------|
| create/update a metric in a PUBLIC set | no EF-managed reference at all |
| publish a PRIVATE set | none of its metrics may hold one |
| set clone as a new PUBLIC set | same |
| set clone with `bindToSuiteId`, detach | only references to the target suite's own files; no dataset references |

`public/...` references are not managed by EF and stay allowed everywhere. Suite clone is unaffected: it copies the
suite's files and rewrites `@ef/suites/{old}/` to `@ef/suites/{new}/` in the private set's copy. The prefixes come from
`FileRefValidator` (`efRefPrefix`, `suiteRefPrefix`, `datasetRefPrefix`; configurable bucket alias).

Note: metric bindings are passed to the metric verbatim (`BindingResolver`), so an `@ef/...` reference is not resolved
to a DIAL file path at run time today. The guard prevents dangling references; making files usable by metrics (e.g.
set-owned files under `@ef/metric-sets/{setId}/` plus resolution in `MetricEvaluationWorker`) is a separate change.

## Alias: `/test-suites/{id}/metric-definitions`

Kept for compatibility (`TestSuiteMetricDefinitionService`). Reads return the **union** of the attached sets, each
metric with `metricSetId`. `POST` appends to the suite's private set, created silently when missing (so after the
private set is published or deleted the next add creates a new one), after the collision check, in one transaction.
`PUT`/`DELETE` work on any metric of the union, **including metrics of an attached PUBLIC set**: that is an edit of the
shared set (guards, unconditional `version` bump, every dependent suite refreshed). Deleting the last metric of a
PRIVATE set deletes the set; an empty PUBLIC set is kept.

## Validation

- Stored `is_valid`/`validation_warnings` on a TSMD are the **suite-independent** result (declaration/version
  consistency, `condition` syntax, binding shape), computed on write.
  **Never filter runs or suite reads on the stored value**: rows migrated from before metric sets still carry the
  old suite-context verdict, which nothing rewrites any more. The per-suite check covers the suite-independent
  checks too, so it alone decides (`findAllEnabledAggregatedByTestSuiteId` returns enabled metrics regardless of
  stored validity), and set-scoped reads (`/metric-sets/{id}/metric-definitions`) report the suite-independent
  validity recomputed from the metric's current state (`SuiteMetricContextValidator.validateSuiteIndependent`), not the
  stored flag.
- Binding validity against the dataset schema and the suite's response-column union is **per suite**, computed on read
  by `SuiteMetricContextValidator` (alias reads report it; `findAllEnabledAndValidAggregatedByTestSuiteId` filters on
  it). One shared metric can be valid for one suite and invalid for another.
- **Suite `valid`/warnings stay configuration-only** and are not affected by metric context validity (see
  [suite-validity-and-run-guards](suite-validity-and-run-guards.md)). Score-reference warnings resolve over the union
  of attached sets, are stored on the suite and are refreshed by `MetricSetSuiteProvider.refreshScoreWarnings`;
  `MetricSetDependents` fans a set edit out to every dependent suite in the edit's transaction. A refresh failure fails
  the edit: the refresh writes to the suite rows, and a failed statement aborts the PostgreSQL transaction anyway, so
  per-suite isolation is not possible there.

## Clone, detach, run

- **Suite clone** (`TestSuiteCloneService` + `MetricSetCloneService`): the PRIVATE set is always copied (fresh ids,
  `@ef/suites/{old}/` → `@ef/suites/{new}/` rewrite), PUBLIC sets are shared by reference. `metricSetIds` replaces only
  the PUBLIC sets, like `datasetId`; a PRIVATE id there is a 409.
- **Set clone** (`POST /metric-sets/{id}/clone`): PUBLIC copy, or with `bindToSuiteId` merged into that suite's private
  set. **Detach** (`POST /test-suites/{id}/metric-sets/{setId}/detach`) does the same merge and unattaches the PUBLIC
  set. Both copy bindings verbatim, which is safe because of the file-reference rules above.
- **Publish** additionally refuses when the owning suite already has `MAX_ATTACHED_PUBLIC_METRIC_SETS` PUBLIC sets.
- **Run**: `TestSuiteEvaluationJob` reads enabled, valid metrics across all attached sets through the link-table join.
  `run_metric_snapshots` content is unchanged, so past runs are stable.

## Gotchas

- `MetricSetSuiteProvider`, `MetricSetDependents` and `MetricSetQueryService` depend only on repositories (and each
  other) so `TestSuiteService` ↔ `MetricSetService` has no cycle; keep it that way, never inject `TestSuiteService`
  into the metric-set services. The provider writes no suite row itself: score-reference warnings go through `SuiteScoreWarningsRefresher`, the
  row lock and `version` bump through `TestSuiteConcurrencyControl` (both suite-domain components).
- Functional tests that attach through `MetricSetRepository` directly need a transaction **and**
  `TransactionTimestampContext.initializeIfAbsent()` when using a `TransactionTemplate`; otherwise use
  `MetaTestDataHelper.attachMetricSet`.
