# Metric Sets

## Purpose
This spec describes the Metric Set entity: a named, shareable group of test suite metric definitions (TSMDs) that suites attach many-to-many, with `PUBLIC`/`PRIVATE` visibility modelled on datasets. It covers the set lifecycle and endpoints, attaching sets to suites, the one-private-set-per-suite rule, cross-set metric name uniqueness, dependent-suite refresh and the guards on shared edits. Metric definition behavior inside a set is in `test-suite-metric-definitions`, validation in `tsmd-validation`, and suite-side effects in `test-suites` and `test-suite-clone`.

Status: **Implemented**

## Requirements

### Requirement: Metric Set entity
The system SHALL provide a `MetricSet` entity: a named group of test suite metric definitions. Identity is `id` (UUID, `VARCHAR(36)`); each set carries `name`, `description`, `visibility` (`PUBLIC` | `PRIVATE`), an optimistic-lock `version`, `createdBy`, `createdAt` and `updatedAt` (epoch milliseconds). A set owns its metric definitions. The overall-score settings SHALL NOT be part of a Metric Set.
Status: **Implemented**

#### Scenario: Response shape
- **WHEN** a client receives a `MetricSetResponseDto`
- **THEN** it SHALL contain `id`, `name`, `description`, `visibility`, `version`, `createdBy`, `createdAt`, `updatedAt` and SHALL NOT contain overall-score fields

### Requirement: Metric Set CRUD endpoints
The system SHALL provide CRUD endpoints under `/api/v1/metric-sets`. `visibility` is required on create, ignored on `PUT`, and changed only via `POST /{id}/publish`. `PUT` SHALL require `If-Match: <version>`; `GET /{id}` SHALL return an `ETag`.
Status: **Implemented**

#### Scenario: Contract cases
- **WHEN** an input or operation matches a case below
- **THEN** its expected result SHALL hold, including the stated failure and rollback behavior

| Case | When | Expected |
|---|---|---|
| List (paginated) | `GET /api/v1/metric-sets` | paginated, hard-filtered to `PUBLIC`; default sort `createdAt,desc`; `filter`/`sort`/`includeTotalCount` supported |
| Visibility filter rejected | `GET /api/v1/metric-sets?filter=visibility:eq:PRIVATE` | HTTP 400 `VALIDATION_ERROR` |
| Get by id | `GET /{id}` for PUBLIC or PRIVATE | HTTP 200 with `ETag` |
| Not found | `GET /{id}` unknown | HTTP 404 `NOT_FOUND` |
| Create PUBLIC | `POST` `visibility: "PUBLIC"` without `bindToSuiteId` | HTTP 201, `version = 0` |
| Create PRIVATE with attach | `POST` `visibility: "PRIVATE"` with `bindToSuiteId` | in one transaction the set is created and attached to the suite; HTTP 201; HTTP 409 `SUITE_ALREADY_HAS_PRIVATE_METRIC_SET` when the suite already has a private set |
| PRIVATE without suite | `POST` `visibility: "PRIVATE"` without `bindToSuiteId` | HTTP 400 `PRIVATE_METRIC_SET_REQUIRES_SUITE_BINDING` |
| PUBLIC with suite | `POST` `visibility: "PUBLIC"` with `bindToSuiteId` | HTTP 400 `PUBLIC_METRIC_SET_FORBIDS_SUITE_BINDING` |
| Update | `PUT /{id}` with matching `If-Match` | HTTP 200, `version` bumped; name and description do not affect any suite, so no suite is refreshed |
| Version conflict | `PUT` with stale `If-Match` | HTTP 409 `VERSION_CONFLICT` |
| Missing If-Match | `PUT` without it | HTTP 400 `VALIDATION_ERROR` |
| Delete without dependents | `DELETE /{id}` on a set attached to no suite | HTTP 204; its metric definitions are deleted |
| Delete PUBLIC with dependents | `DELETE /{id}` on a PUBLIC set attached to suites | HTTP 409 `INVALID_OPERATION` naming the dependents |
| Delete PRIVATE | `DELETE /{id}` on a PRIVATE set | the link is removed and the set with its metrics deleted in one transaction; the suite's score warnings are refreshed and its `version` bumped; HTTP 204 |

### Requirement: Metric Set name uniqueness
`name` SHALL be unique case-insensitively among `PUBLIC` sets only (partial unique index). PRIVATE sets MAY share names. Uniqueness SHALL be enforced when a set is created PUBLIC and when a PRIVATE set becomes PUBLIC.
Status: **Implemented**

#### Scenario: Duplicate PUBLIC name
- **WHEN** a client creates or publishes a PUBLIC set whose name equals another PUBLIC set's name ignoring case
- **THEN** the system SHALL respond with HTTP 409 `UNIQUE_CONSTRAINT_VIOLATION`

#### Scenario: PRIVATE names may collide
- **WHEN** two PRIVATE sets share a name
- **THEN** both SHALL be accepted

### Requirement: Metric definitions under a Metric Set
The system SHALL provide `/api/v1/metric-sets/{setId}/metric-definitions` with the create, get, list, update and delete behaviour of the existing test suite metric definition endpoints, scoped to the set. It SHALL NOT offer `/aggregated` variants: the metric declaration and version schemas that an aggregated response bundles are read from the Metric Declarations endpoints (`/api/v1/metric-declarations`). A metric name SHALL be unique case-insensitively within a set, SHALL NOT contain `::`, and SHALL pin an explicit `metricDeclarationVersionId` belonging to its declaration. Hard validation (declaration/version consistency, JSONata `condition` syntax, binding shape) SHALL run on write. Every create, update and delete SHALL bump the set's `version` and return it as `ETag`; an optional `If-Match: <set version>` SHALL guard the write (HTTP 409 `VERSION_CONFLICT` when stale, nothing written). A metric of a PUBLIC set SHALL NOT reference EF-managed files (`@ef/suites/...` or `@ef/datasets/...`): HTTP 409 `FILE_REFERENCE_IN_SHARED_METRIC_SET`. Get and list SHALL report each metric's suite-independent validity recomputed from its current state, not the stored flag (rows migrated from before metric sets carry an old suite-context verdict).
Status: **Implemented**

#### Scenario: Create metric in a set
- **WHEN** a client POSTs a valid metric definition to `/api/v1/metric-sets/{setId}/metric-definitions`
- **THEN** the system SHALL create it with HTTP 201, return the bumped set version as `ETag` and refresh the score warnings of the dependent suites

#### Scenario: Stale If-Match on a metric write
- **WHEN** a client writes a metric with `If-Match` older than the set's current version
- **THEN** the system SHALL respond with HTTP 409 `VERSION_CONFLICT` and write nothing

#### Scenario: EF-managed file reference in a PUBLIC set
- **WHEN** a client writes a metric whose constant binding is `@ef/suites/{suiteId}/doc.pdf` or `@ef/datasets/{datasetId}/doc.pdf` into a PUBLIC set
- **THEN** the system SHALL respond with HTTP 409 `FILE_REFERENCE_IN_SHARED_METRIC_SET`; a `public/...` reference SHALL be accepted

#### Scenario: Duplicate name within a set
- **WHEN** a metric with the same name (ignoring case) already exists in the set
- **THEN** the system SHALL respond with HTTP 409 `UNIQUE_CONSTRAINT_VIOLATION`

#### Scenario: Invalid condition
- **WHEN** the `condition` is not valid JSONata
- **THEN** the system SHALL respond with HTTP 400 `VALIDATION_ERROR`

### Requirement: Attach Metric Sets to a suite
`PUT /api/v1/test-suites/{id}/metric-sets` with `{ "metricSetIds": [...] }` SHALL replace the suite's attached PUBLIC sets (idempotent, at most 20 PUBLIC sets). PRIVATE sets attached to the suite SHALL NOT be detached by omission and SHALL NOT be required in the list; listing a PRIVATE set already attached to this suite SHALL be a no-op. The system SHALL respond 404 `NOT_FOUND` for an unknown suite or set; 409 `PRIVATE_METRIC_SET_ALREADY_ATTACHED` for a PRIVATE set attached to another suite; 400 `VALIDATION_ERROR` for a PRIVATE set attached to no suite, more than 20 PUBLIC ids or duplicates; 409 `METRIC_NAME_COLLISION` when metric names collide across the resulting attached sets (ignoring case). An optional `If-Match: <suite version>` SHALL guard the replace (HTTP 409 `VERSION_CONFLICT` when stale, nothing changed). Independently of `If-Match`, a replace that changes the attachments SHALL bump the suite version guarded by the version it read at its start, so of two overlapping replaces the second SHALL fail with HTTP 409 `VERSION_CONFLICT` rather than leave the union of both lists (which would bypass the collision check and the cap). A `null` id SHALL be HTTP 400. `TestSuiteResponseDto.metricSetIds` SHALL list all attached sets. After a successful change the suite's score-reference warnings SHALL be recomputed and, when the attachments changed, the suite's `version` (and `ETag`) SHALL be bumped. Explicit attachment changes elsewhere (create PRIVATE with `bindToSuiteId`, clone with `bindToSuiteId` creating the private set, detach, delete of a PRIVATE set) SHALL bump it too; the private set created or dropped implicitly by the legacy `/test-suites/{id}/metric-definitions` endpoints SHALL NOT.
Status: **Implemented**

#### Scenario: Attach two PUBLIC sets
- **WHEN** a client attaches two PUBLIC sets with disjoint metric names
- **THEN** the suite SHALL report both ids in `metricSetIds` and run the metrics of both

#### Scenario: Name collision across sets
- **WHEN** both sets contain a metric named `Faithfulness`
- **THEN** the system SHALL respond with HTTP 409 `METRIC_NAME_COLLISION` and the attachment SHALL be unchanged

#### Scenario: Detach by omission
- **WHEN** a client replaces the list with a subset that omits a PUBLIC set
- **THEN** that set SHALL be detached and remain unchanged

#### Scenario: PRIVATE sets survive a replace
- **WHEN** a suite has a PRIVATE set and a client replaces its PUBLIC sets with a list that does not mention it
- **THEN** the PRIVATE set SHALL stay attached and `metricSetIds` SHALL still contain it

#### Scenario: Add one more PUBLIC set next to existing metrics
- **WHEN** a suite with a private set holding two metrics gets a PUBLIC set attached
- **THEN** the suite SHALL have both sets attached and all metrics of both SHALL run together

#### Scenario: More than 20 PUBLIC sets
- **WHEN** the list holds 21 PUBLIC set ids
- **THEN** the system SHALL respond with HTTP 400 `VALIDATION_ERROR`

#### Scenario: Replace bumps the suite version
- **WHEN** a replace attaches or detaches at least one set
- **THEN** the response's `version` and `ETag` SHALL be one higher than before; a replace that changes nothing SHALL keep the version

#### Scenario: Overlapping replaces without If-Match
- **WHEN** two replaces of one suite without `If-Match` run concurrently with sets that share a metric name
- **THEN** exactly one SHALL commit and the other SHALL fail with HTTP 409 `VERSION_CONFLICT`; the colliding sets SHALL never both be attached

#### Scenario: Stale If-Match on replace
- **WHEN** the replace carries `If-Match` with a version other than the suite's current one
- **THEN** the system SHALL respond with HTTP 409 `VERSION_CONFLICT` and the attachments SHALL be unchanged

### Requirement: Concurrent PRIVATE Metric Set attachment prevention
A suite SHALL have at most one attached PRIVATE set. A trigger on `test_suite_metric_sets` SHALL lock the referenced `metric_sets` row and, when the set is PRIVATE and already attached to another suite, raise `P0001` with message `PRIVATE_METRIC_SET_ALREADY_ATTACHED`; when the set is PRIVATE and the suite already has a different attached PRIVATE set, it SHALL raise `P0001` with message `SUITE_ALREADY_HAS_PRIVATE_METRIC_SET`. Attach SHALL apply application pre-checks with the same predicates. The global exception handler SHALL map both messages to HTTP 409 with fixed messages that do not expose database internals.
Status: **Implemented**

#### Scenario: Second attachment rejected
- **WHEN** a PRIVATE set attached to suite A is attached to suite B
- **THEN** the system SHALL respond with HTTP 409 `PRIVATE_METRIC_SET_ALREADY_ATTACHED`

#### Scenario: Concurrent attachments
- **WHEN** two transactions concurrently attach the same PRIVATE set to two suites
- **THEN** exactly one SHALL commit

#### Scenario: Concurrent first adds share one private set
- **WHEN** two metric adds through `/test-suites/{id}/metric-definitions` run concurrently on a suite without a private set
- **THEN** the system SHALL serialize the private-set creation on the suite row (`SELECT ... FOR UPDATE`, re-checked after the lock) so both adds use one private set and neither fails with `SUITE_ALREADY_HAS_PRIVATE_METRIC_SET`

### Requirement: Metric Set publish
`POST /api/v1/metric-sets/{id}/publish` SHALL promote the set to PUBLIC (subject to name uniqueness), writing under the set's optimistic `version` (a concurrent edit yields HTTP 409 `VersionConflictException`; no explicit `SELECT ... FOR UPDATE` is taken). It accepts optional `name`/`description` and is a no-op without a `version` bump when the set is already PUBLIC and nothing changes. Publishing a PRIVATE set SHALL be refused with HTTP 409 `FILE_REFERENCE_IN_SHARED_METRIC_SET` when any of its metrics references EF-managed files (suite files are deleted with their suite, dataset files with their dataset), and with HTTP 400 `VALIDATION_ERROR` when the owning suite already has 20 PUBLIC sets. There is no endpoint to move a PUBLIC set back to PRIVATE; use detach (`POST /api/v1/test-suites/{id}/metric-sets/{setId}/detach`) to give a suite its own private copy.
Status: **Implemented**

#### Scenario: Publish with EF-managed file references
- **WHEN** a PRIVATE set holds a metric with a constant binding `@ef/suites/{suiteId}/doc.pdf`
- **THEN** publishing it SHALL respond with HTTP 409 `FILE_REFERENCE_IN_SHARED_METRIC_SET` and the set SHALL stay PRIVATE

#### Scenario: Publish with name
- **WHEN** a client publishes a PRIVATE set with `{ "name": "RAG quality" }`
- **THEN** the set SHALL become PUBLIC with that name and HTTP 200 SHALL be returned

#### Scenario: Publish duplicate name
- **WHEN** the name equals another PUBLIC set's name ignoring case
- **THEN** the system SHALL respond with HTTP 409 `UNIQUE_CONSTRAINT_VIOLATION`

### Requirement: Metric Set dependents listing, clone and detach
`GET /api/v1/metric-sets/{id}/test-suites` SHALL return a plain array of `id`, `name`, `description` for every suite the set is attached to. `POST /api/v1/metric-sets/{id}/clone` SHALL copy the set and its metrics with fresh ids as a PUBLIC copy; when `bindToSuiteId` is given the metrics SHALL instead be copied into that suite's private set (created when missing), and a collision in the target suite yields 409 `METRIC_NAME_COLLISION`. `POST /api/v1/test-suites/{id}/metric-sets/{setId}/detach` SHALL turn an attached PUBLIC set into the suite's own copy: when the suite has no private set a PRIVATE clone becomes its private set, otherwise the metrics are copied into the existing private set; the PUBLIC set SHALL then be removed from the suite's attachments and otherwise remain unchanged; 409 when the set is PRIVATE or not attached, 409 `METRIC_NAME_COLLISION` on a collision. Copies SHALL NOT carry EF-managed file references outside their owner's lifecycle: a PUBLIC copy SHALL hold none, and a copy into a suite (clone with `bindToSuiteId`, detach) SHALL reference only that suite's own files and no dataset files, else HTTP 409 `FILE_REFERENCE_IN_SHARED_METRIC_SET` and nothing is changed.
Status: **Implemented**

#### Scenario: Dependents
- **WHEN** a set is attached to two suites
- **THEN** the listing SHALL contain those two suites with only `id`, `name`, `description`

#### Scenario: Detach a shared set
- **WHEN** a client detaches PUBLIC set S from suite A
- **THEN** when A had no private set it SHALL now have a private set with identical metrics; S SHALL be unchanged and other suites SHALL still use S

#### Scenario: Detach merges into the existing private set
- **WHEN** suite A already has a private set with metric `M1` and a client detaches PUBLIC set S containing `M2`
- **THEN** A's private set SHALL contain `M1` and a copy of `M2`, S SHALL no longer be attached to A and S SHALL be unchanged

#### Scenario: Detach collides with the private set
- **WHEN** S contains a metric whose name equals a metric already in A's private set
- **THEN** the system SHALL respond with HTTP 409 `METRIC_NAME_COLLISION` and change nothing

#### Scenario: Second private set rejected
- **WHEN** a client creates a PRIVATE set with `bindToSuiteId` of a suite that already has a private set
- **THEN** the system SHALL respond with HTTP 409 `SUITE_ALREADY_HAS_PRIVATE_METRIC_SET`

#### Scenario: Concurrent private sets for one suite
- **WHEN** two transactions concurrently attach two different PRIVATE sets to the same suite
- **THEN** exactly one SHALL commit and the other SHALL yield HTTP 409 `SUITE_ALREADY_HAS_PRIVATE_METRIC_SET`

#### Scenario: Detach PRIVATE set
- **WHEN** the set is PRIVATE
- **THEN** the system SHALL respond with HTTP 409

#### Scenario: Copy into a suite referencing another suite's files
- **WHEN** suite A's private set holds a metric referencing `@ef/suites/{A}/doc.pdf` and a client clones it with `bindToSuiteId` of suite B
- **THEN** the system SHALL respond with HTTP 409 `FILE_REFERENCE_IN_SHARED_METRIC_SET` and B SHALL not gain a private set

### Requirement: Dependent suites are refreshed on Metric Set change
When the metrics of a set are created, updated or deleted, the system SHALL refresh the overall-score reference warnings of every suite the set is attached to, synchronously, in ascending suite id order, in the edit's transaction. A refresh failure SHALL fail the edit: the refresh writes to the suite rows, and a failed statement aborts the PostgreSQL transaction, so a failing suite cannot be isolated from the edit or from the other suites. A change of the set's name or description affects no suite and SHALL NOT refresh any. Binding validity against each suite's dataset schema and response-column union is evaluated per suite when the metrics are read (see `tsmd-validation`), so no stored per-suite state needs rewriting.
Status: **Implemented**

#### Scenario: Shared edit refreshes dependents
- **WHEN** a metric in a PUBLIC set attached to suites A and B is renamed (no score references it)
- **THEN** the score-reference warnings of A and B SHALL be recomputed over their own unions of attached sets

#### Scenario: One dependent fails
- **WHEN** refreshing suite A throws
- **THEN** the edit SHALL fail and be rolled back as a whole

### Requirement: Destructive edits restricted on shared Metric Sets
For a PUBLIC set with dependents, the system SHALL reject with HTTP 409 `METRIC_SET_METRIC_IN_USE` removing or renaming a metric whose name is referenced as `metric::<name>::<field>` by a dependent suite's `overallScore` or `testCaseOverallScore`, and SHALL reject with HTTP 409 `METRIC_NAME_COLLISION` adding or renaming a metric to a name used by another set attached to any dependent suite. The message SHALL name the metric and the affected suites. Other edits SHALL succeed. The name-collision check SHALL apply to PRIVATE sets as well and SHALL be one query regardless of the number of dependent suites; the `METRIC_SET_METRIC_IN_USE` guard SHALL apply to PUBLIC sets only (the PRIVATE set's one suite gets a score-reference warning instead). The checks are best-effort: a duplicate left behind by concurrent writes SHALL be flagged invalid on suite-scoped metric reads, refused by `createRun`, and skipped (every occurrence) when a run reads its metrics.
Status: **Implemented**

#### Scenario: Removing a referenced metric
- **WHEN** a dependent suite's overall score references `metric::Faithfulness::score` and a client deletes `Faithfulness` from the PUBLIC set
- **THEN** the system SHALL respond with HTTP 409 `METRIC_SET_METRIC_IN_USE` and delete nothing

#### Scenario: Collision created by edit
- **WHEN** a client renames a metric in PUBLIC set S to a name that exists in set T attached to a suite that also has S
- **THEN** the system SHALL respond with HTTP 409 `METRIC_NAME_COLLISION`

#### Scenario: Removing an unreferenced metric
- **WHEN** no dependent suite references the metric
- **THEN** the deletion SHALL succeed

### Requirement: OpenAPI documentation for Metric Set endpoints
All `/api/v1/metric-sets/**`, `PUT /api/v1/test-suites/{id}/metric-sets` and the detach endpoint SHALL carry OpenAPI annotations, `@Schema` examples and minimal plus full example files whose names match the registered path. `OpenApiQueryParamCustomizer` SHALL register the list endpoint's `filter`, `sort`, `page` and `size`.
Status: **Implemented**

#### Scenario: Examples appear in the generated spec
- **WHEN** `/v3/api-docs` is fetched
- **THEN** the metric-set operations SHALL include their examples and the list `filter`/`sort` descriptions SHALL enumerate the whitelisted fields

## Implementation Notes

- Entity and persistence: `MetricSet`, `MetricSetRecordMapper`, `MetricSetRepository` / `PostgresMetricSetRepository` (CRUD, the `test_suite_metric_sets` link, multi-id fetch in ascending id order); migration `V1.41__Add_metric_sets.sql` (tables, partial unique index, `tg_test_suite_metric_sets_private_guard`, backfill of one PRIVATE set per suite that had metrics).
- Services: `MetricSetService` (CRUD, visibility, publish, attach/replace, private-set helpers), `MetricSetMetricDefinitionService` (set-scoped metric CRUD), `MetricSetCloneService` (set clone, detach, suite-clone planning), `MetricNameCollisionChecker`, `MetricSetUsageChecker`, `MetricSetDependents`, `MetricSetSuiteProvider`, `MetricSetQueryService` (see `docs/patterns/metric-sets.md`).
- Web: `MetricSetController` (`/api/v1/metric-sets`), `MetricSetMetricDefinitionController`, `TestSuiteController.replaceMetricSets` / `detachMetricSet`; rule violations are `MetricSetRuleException` mapped by `DefaultExceptionHandler`, which also maps the trigger's `P0001` messages.
- OpenAPI: example files `api-v1-metric-sets-*` and `api-v1-test-suites-id-metric-sets-*` under `src/main/resources/openapi/examples/`; list parameters registered in `OpenApiQueryParamCustomizer`.
- EF-managed file references: `MetricSetFileRefGuard` (scan via `TestSuiteMetricDefinitionRepository.findBindingsContaining`, owners parsed by `FileRefValidator.findReferencedSuiteIds` / `findReferencedDatasetIds`).
- Set-scoped validity on read: `SuiteMetricContextValidator.validateSuiteIndependent` over `TestSuiteMetricDefinitionRepository.findAggregatedByIds`.
- Concurrency: `MetricSetService.findOrCreatePrivateSet` locks the suite row via `MetricSetSuiteProvider.lockSuite`; suite row lock and `version` bumps via `MetricSetSuiteProvider` delegating to the suite domain's `TestSuiteConcurrencyControl` (`TestSuiteRepository.lockById` / `bumpVersion`); set-scoped metric writes return `MetricDefinitionWriteResult` (definition + set version for the `ETag`); `If-Match` parsing in `EntityVersionHeaders`.
- Tests: `MetricSetApiFunctionalTests`, `MetricSetRepositoryFunctionalTests` (including the concurrent-attach and concurrent first-add races), `TestSuiteMetricSetsFunctionalTests`, `AddMetricSetsMigrationTest`, `MetricSetCloneServiceTest`, `MetricSetServiceTest`, `MetricNameCollisionCheckerTest`, `MetricSetFileRefGuardTest`.
