## Why

Metric definitions (TSMDs) belong to exactly one suite today, so a metrics configuration cannot be shared. Comparing several applications on the same metrics, or adding a metric to all suites of a comparison, means editing every suite by hand and verifying none was missed, which can invalidate the comparison.

This is the second of three changes making suite components reusable entities modelled on `Dataset` (independent of `add-request-config-entity`, either can go first; `reusable-entities-hardening` needs both). It introduces the **Metric Set**: a named, shareable group of metric definitions that a suite can attach alongside others.

## What Changes

- Introduce a **Metric Set** entity with `PUBLIC`/`PRIVATE` visibility, an optimistic-lock `version` (no immutable history, as for datasets), CRUD under `/api/v1/metric-sets`, and a dependents listing.
- Metric definitions become owned by a Metric Set: `test_suite_metric_definitions.test_suite_id` is replaced by `metric_set_id`. The TSMD CRUD moves under `/api/v1/metric-sets/{setId}/metric-definitions`.
- A suite attaches **zero, one or many** Metric Sets through a link table `test_suite_metric_sets (test_suite_id, metric_set_id)`. Metrics of all attached sets run together; metric names must be unique (case-insensitive) across the sets attached to one suite.
- **Two ways to add metrics, one model.** A user either attaches existing PUBLIC sets, or adds a metric exactly as before. The first inline add (`POST /api/v1/test-suites/{suiteId}/metric-definitions`) silently creates the suite's private Metric Set and puts the metric into it; every later inline add appends to that same private set. No set name or visibility has to be supplied. If the private set was published or deleted, the next inline add creates a new one.
- Attach/detach of PUBLIC sets through `PUT /api/v1/test-suites/{id}/metric-sets` (replaces the suite's attached PUBLIC sets; the private set is left untouched) and `TestSuiteResponseDto.metricSetIds` (all attached sets). **A suite has at most one PRIVATE set** (its own metrics) and a PRIVATE set is attached to exactly one suite (trigger plus app pre-check, `PRIVATE_METRIC_SET_ALREADY_ATTACHED`, `SUITE_ALREADY_HAS_PRIVATE_METRIC_SET`). The private set can later be published and named through `/api/v1/metric-sets/{id}` to become a shared set, after which the suite may get a new private set.
- `/api/v1/test-suites/{suiteId}/metric-definitions` stays as a compatibility alias: reads return the union of the suite's attached sets; create appends to the suite's private set (creating it when missing); update and delete work on any metric of the union, **including metrics of an attached PUBLIC set** (this edits the shared set and revalidates all suites that use it, with the same destructive-edit guards); deleting the last metric of a private set deletes the set.
- The overall-score settings stay on the suite; their `metric::<name>::<field>` references resolve against the union of attached sets and are refreshed (`ScoreReferenceValidator`, `SuiteScoreWarningsRefresher`) whenever a set's metrics or the suite's attachments change.
- Editing a PUBLIC set revalidates every dependent suite synchronously (per-suite resilient). Destructive edits are rejected with 409: removing or renaming a metric that a dependent suite's score references (`METRIC_SET_METRIC_IN_USE`), or adding/renaming a metric into a name collision with another set attached to any dependent suite (`METRIC_NAME_COLLISION`).
- Suite clone: PRIVATE set is cloned and attached to the clone, PUBLIC sets are re-attached by reference; a `metricSetIds` override replaces only the PUBLIC sets (the PRIVATE set is still cloned), like `datasetId` for datasets.
- `detach-metric-set`: `POST /api/v1/test-suites/{id}/metric-sets/{setId}/detach` makes the suite's own copy of an attached PUBLIC set: it becomes the suite's private set, or its metrics are merged into the existing private set, and the PUBLIC set is unattached.
- Run execution reads enabled and valid TSMDs across all attached sets; run metric snapshots (`run_metric_snapshots`) already freeze the per-computation catalog, so past runs are unaffected by set edits.
- A Flyway migration creates `metric_sets` and `test_suite_metric_sets`, backfills one PRIVATE set per suite that has TSMDs, grouping that suite's existing metrics (copying set id into `test_suite_metric_definitions.metric_set_id`), and drops `test_suite_metric_definitions.test_suite_id`. **BREAKING (internal only):** repository and model signatures keyed by suite id change; the REST contract of the alias endpoints is unchanged apart from additive fields.

Implemented vs Planned: everything is **Planned**. Out of scope: moving the overall score to the set, immutable versions, per-suite overrides of shared metrics (combined validation is in `reusable-entities-hardening`; bulk operations are not planned).

## Capabilities

### New Capabilities
- `metric-sets`: the Metric Set entity, its CRUD, visibility, publish, clone, dependents, PRIVATE-attachment guard, attach/detach on suites, cross-set name uniqueness, revalidation and destructive-edit guards.

### Modified Capabilities
- `test-suite-metric-definitions`: TSMDs are owned by a Metric Set; compatibility alias semantics; new endpoints under metric sets.
- `tsmd-validation`: binding validation runs per (suite, set) in the context of each attached suite; cross-set name uniqueness.
- `test-suites`: `metricSetIds`, attach/detach rules, overall-score reference resolution over the union of attached sets, run reads metrics across attached sets.
- `test-suite-clone`: metric-set handling in clone.

## Impact

- **Database:** `V1.41__Add_metric_sets.sql` (new tables, trigger `tg_test_suite_metric_sets_private_guard`, backfill, ownership change, drop of `test_suite_id`, partial unique index on `LOWER(name)` for PUBLIC sets, a deferred or application-level check for cross-set name uniqueness). Update `docs/database-schema.md`, run `./gradlew generateJooq`, register in `JooqSchemaDriftTest`.
- **New code:** `MetricSet` model, repository, `MetricSetRecordMapper`, `MetricSetService`, `MetricSetQueryService`, `MetricSetCloneService`, `MetricSetController`, DTOs and mapper, `MetricNameCollisionChecker`, `MetricSetUsageChecker`.
- **Changed code:** `TestSuiteMetricDefinitionService` and repository, `TestSuiteMetricDefinitionController` (alias), `TestSuiteService`, `TestSuiteCloneService`, `SuiteValidationService`, `ScoreReferenceValidator`, `SuiteScoreWarningsRefresher`, `TestSuiteEvaluationJob` (TSMD read), `MetricDefinitionValidationService`.
- **APIs:** new `/api/v1/metric-sets/**`, `PUT /api/v1/test-suites/{id}/metric-sets`, `POST /api/v1/test-suites/{id}/metric-sets/{setId}/detach`; additive `metricSetIds` on suite DTOs.
- **Dependencies:** none. This change can be implemented before `add-request-config-entity`; response columns are read from the suite until that change moves them into the Request Config. Lock order is metric-set rows first, then suite rows.
- **Risks:** name-collision races across sets attached to the same suite; lock ordering (set rows, then suites in id order); backfill breadth; score references resolving over a changing union.
- **Test plan:** unit tests, `MetricSetFunctionalTests` nested in `PostgresFunctionalTests`, a backfill test, `LayeredArchitectureTest`, run regression on metric computation.
