## 1. Schema and data layer

- [x] 1.1 Add `src/main/resources/db/migration/meta/POSTGRES/V1.41__Add_metric_sets.sql` (the next free number after V1.40; if `add-request-config-entity` is implemented first, use the next free number instead): create `metric_sets` (header columns, visibility check, partial unique index on `LOWER(name)` for PUBLIC) and `test_suite_metric_sets` (composite PK, FK `ON DELETE CASCADE` to suites, FK `ON DELETE RESTRICT` to sets, `attached_at`).
- [x] 1.2 In the same migration add `tg_test_suite_metric_sets_private_guard` (lock set row; raise `P0001` `PRIVATE_METRIC_SET_ALREADY_ATTACHED` when a PRIVATE set is linked to another suite; lock the suite row and raise `P0001` `SUITE_ALREADY_HAS_PRIVATE_METRIC_SET` when the suite already has a different PRIVATE set).
- [x] 1.3 Backfill: one PRIVATE set per suite with TSMDs, grouping its existing metrics (name `'METRIC_SET_' || id`), link it, add nullable `metric_set_id` to `test_suite_metric_definitions`, populate it, set `NOT NULL`, replace `uq_tsmd_suite_name` with a unique index on `(metric_set_id, LOWER(name))`, assert counts, drop `test_suite_id`.
- [x] 1.4 Run `./gradlew generateJooq`, commit generated sources, register new tables in `JooqSchemaDriftTest`, update `docs/database-schema.md`.
- [x] 1.5 Add `MetricSet` model, `MetricSetRecordMapper`, `MetricSetRepository` + Postgres impl (CRUD, `findByIdForUpdate`, locked multi-id fetch in id order, list with whitelists, attach/detach link ops, dependents), and rework `PostgresTestSuiteMetricDefinitionRepository` and `AggregatedMetricDefinition` queries to key by set and to join the link table for suite-level reads.

## 2. Core services

- [x] 2.1 Implement `MetricSetService` (`@Transactional("metaTransactionManager")`): create (PUBLIC, or PRIVATE with atomic attach), get, update with `If-Match`, delete rules, `AuthorResolver` and `Clock`.
- [x] 2.2 Implement visibility transition and publish with row locks and binding-count rule; name-uniqueness handling.
- [x] 2.3 Move metric-definition CRUD into the set scope (`TestSuiteMetricDefinitionService` refactored or split with a set-scoped service), keeping hard validation (`MetricDefinitionValidationService`, `ConditionExpressionEvaluator`, `::` rule, version consistency).
- [x] 2.4 Implement `MetricNameCollisionChecker` and call it on attach, metric write/rename and clone; lock all affected sets in id order; unit-test concurrency ordering.
- [x] 2.5 Implement `MetricSetQueryService` (read facade) and `MetricSetUsageChecker` (score-reference lookup for `METRIC_SET_METRIC_IN_USE`), with a provider component to break the `TestSuiteService` cycle.

## 3. Suite integration

- [x] 3.1 Add `PUT /api/v1/test-suites/{id}/metric-sets` in `TestSuiteController`/`TestSuiteService` replacing only the attached PUBLIC sets (404, PRIVATE-attached-elsewhere guard, collision, cap `MAX_ATTACHED_PUBLIC_METRIC_SETS` in `ValidationConstants`; PRIVATE sets untouched) and add `metricSetIds` (all attached sets) to suite DTOs and `TestSuiteMapper`.
- [x] 3.2 Rework the alias `TestSuiteMetricDefinitionController` endpoints: union reads with `metricSetId`; create appends to the suite's private set (at most one; created silently when missing) after the collision check, in one transaction; update/delete work on any metric of the union, delegating to the set-scoped path (row lock, guards, version bump, dependents revalidation) for PUBLIC-set metrics; delete of the last metric of a PRIVATE set deletes the set; aggregated endpoints. Unit tests: first add creates the set, second add reuses it, add after publish creates a new one, add with only a PUBLIC set attached creates a private set, collision creates nothing, last delete removes the set.
- [x] 3.3 Implement per-suite context validation (dataset schema plus the suite's response-column union: suite columns today, bound Request Config after `add-request-config-entity`); suite validity stays configuration-only as before (not affected by metric context validity); update `SuiteValidationService`, `MetricDefinitionValidationService` usage and `findAllEnabledAndValidAggregatedByTestSuiteId` to the union.
- [x] 3.4 Update `ScoreReferenceValidator`, `OverallScoreDefinitionResolver` inputs and `SuiteScoreWarningsRefresher` to use the union and refresh all dependents on set mutations and attachment changes.
- [x] 3.5 Implement dependent revalidation and destructive guards (`METRIC_SET_METRIC_IN_USE`, `METRIC_NAME_COLLISION`) on PUBLIC set edits, per-suite resilient, locks set then suites by id; suite delete removes link rows and PRIVATE sets.

## 4. Controllers, clone, detach

- [x] 4.1 Add `MetricSetController` (`/api/v1/metric-sets`: list, get with `ETag`, create, `PUT`, delete, `PATCH /visibility`, `POST /publish`, `GET /{id}/test-suites`, `POST /{id}/clone`) and the set-scoped metric-definition controller; add the list entry to `OpenApiQueryParamCustomizer`.
- [x] 4.2 Add `MetricSetCloneService` (copy set and metrics, file-ref rewrite; "create or merge into the suite's private set" used by `POST /metric-sets/{id}/clone` with `bindToSuiteId` and by `POST /test-suites/{id}/metric-sets/{setId}/detach`) with collision checks and tests for: detach with no private set, detach merging into an existing private set, collision, PUBLIC set untouched.
- [x] 4.3 Update `TestSuiteCloneService` per spec (PRIVATE cloned, PUBLIC shared, `metricSetIds` override, collision and revalidation rules).
- [x] 4.4 Map `P0001` `PRIVATE_METRIC_SET_ALREADY_ATTACHED` and `SUITE_ALREADY_HAS_PRIVATE_METRIC_SET` and the new rule exceptions in the global exception handler with fixed messages.

## 5. Execution and other readers

- [x] 5.1 Update `TestSuiteEvaluationJob` TSMD read to span attached sets; confirm `run_metric_snapshots` content is unchanged.
- [x] 5.2 Inventory every reader of `test_suite_metric_definitions.test_suite_id` (Query DSL entities, run guards, `AggregatedMetricDefinition` consumers, CLI, docs) via grep and switch each to the join; verify with their existing tests.
- [x] 5.3 Run `./gradlew :eval-cli:test :evaluation-runner-core:test` to confirm the REST contract used by the CLI is unchanged.

## 6. Tests

- [x] 6.1 Unit tests: `MetricSetService`, `MetricNameCollisionChecker`, `MetricSetUsageChecker`, alias controller logic, clone rules, validation aggregation.
- [x] 6.2 Functional tests `MetricSetFunctionalTests` nested in `PostgresFunctionalTests` with `MetaTestDataHelper` helpers: CRUD, visibility, publish, attach/detach, collision 409, in-use 409, PRIVATE race, alias behaviour, dependent revalidation, clone, run with two sets.
- [x] 6.3 Backfill/migration test (pre-migration suites with TSMDs end with one PRIVATE set each and unchanged alias output); update existing TSMD, clone, score and run functional tests.
- [x] 6.4 Add OpenAPI example files (minimal + full) and a `/v3/api-docs` assertion; run `LayeredArchitectureTest`, `LoggingConventionTest`.
- [x] 6.5 Run `./gradlew spotlessApply checkstyleMain checkstyleTest`, the new unit tests and the targeted functional suites; a task is complete only after execution.

## 7. Documentation and specs

- [x] 7.1 Add `docs/patterns/metric-sets.md` (many-to-many attachment, lock order, name collision rule, alias semantics) with an AGENTS.md Unique Patterns row; update `docs/key-packages.md`.
- [x] 7.2 Update `docs/design/entity-relationship-model.md` and `docs/database-schema.md`.
- [x] 7.3 Sync delta specs into `openspec/specs/` (new `metric-sets` folder, additions to four existing specs) and update `openspec/specs/README.md` per the Spec Index Maintenance Policy.
- [x] 7.4 Update AGENTS.md per AGENTS.md Maintenance guidelines (done: Unique Patterns table reflects Metric Sets).
