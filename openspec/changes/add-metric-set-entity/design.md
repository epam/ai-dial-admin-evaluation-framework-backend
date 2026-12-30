## Context

TSMDs live in `test_suite_metric_definitions` with `test_suite_id` (FK, `ON DELETE CASCADE`), pin a `metric_declaration_version_id`, bind inputs/config to test-case columns, response columns or constants, optionally carry a JSONata `condition`, and are validated against the suite's dataset schema and response-column union. Names are unique per suite (`uq_tsmd_suite_name`, case-insensitive). The overall score on the suite references TSMD names. Per-computation metric configuration is already frozen in `run_metric_snapshots`, and `TestSuiteEvaluationJob` reads enabled and valid TSMDs live at run time.

`add-request-config-entity` makes request config shareable using the dataset mechanics. This change applies the same mechanics to metrics, with one difference requested by the user: a suite attaches **many** sets, not one. **This change is independent of `add-request-config-entity` and can be implemented first**: until Request Configs exist, the response-column union comes from the suite's own `responseColumns` and `additionalRequests` (as today); when the request-config change lands it switches that source to the bound Request Config, nothing else changes here.

## Goals / Non-Goals

**Goals:**
- Share metric definitions across suites; edit once, all attached suites see it.
- A suite may combine several sets (e.g. a shared "RAG quality" set plus a private extra metric).
- Existing `/test-suites/{id}/metric-definitions` clients keep working.
- Same lifecycle and guard semantics as datasets and Request Configs.

**Non-Goals:**
- Moving overall-score settings off the suite; immutable versions; per-suite metric overrides; ordering of sets.

## Decisions

### D1. Entity and link table
`metric_sets`: `id`, `name`, `description`, `visibility`, `version`, `created_by`, `created_at`, `updated_at`. `test_suite_metric_definitions` gets `metric_set_id VARCHAR(36) NOT NULL REFERENCES metric_sets(id) ON DELETE CASCADE` and loses `test_suite_id`. `test_suite_metric_sets(test_suite_id REFERENCES test_suites ON DELETE CASCADE, metric_set_id REFERENCES metric_sets ON DELETE RESTRICT, attached_at, PRIMARY KEY (test_suite_id, metric_set_id))` is the many-to-many link. Partial unique index on `LOWER(name)` for PUBLIC sets only, same reasoning as Request Configs.

*Alternative:* a single nullable `metric_set_id` on the suite. Rejected by the user: a suite must be able to combine sets.

### D2. PRIVATE set single-attachment
A trigger on `test_suite_metric_sets` (`BEFORE INSERT`) locks the set row and enforces two rules for a PRIVATE set: (1) it is not already linked to a different suite, else `P0001` `PRIVATE_METRIC_SET_ALREADY_ATTACHED`; (2) **the suite has no other attached PRIVATE set**, else `P0001` `SUITE_ALREADY_HAS_PRIVATE_METRIC_SET` (the trigger locks the `test_suites` row to serialize concurrent attaches of two different PRIVATE sets to one suite; lock order is set row, then suite row, consistent with the application paths). **Invariant: a suite has at most one PRIVATE set ("the private set").** App pre-checks mirror both rules and the global handler maps both messages to 409.

### D3. Cross-set name uniqueness
The per-suite uniqueness rule becomes "unique across the sets attached to a suite". It cannot be a simple DB constraint, so it is enforced in `MetricNameCollisionChecker` (injectable) at three points: attaching a set, writing a metric in a set (create/update/rename, PUBLIC and PRIVATE alike, one indexed query over every suite the set is attached to), and cloning. The check takes no locks of its own. Within one set the existing `uq` on `(metric_set_id, LOWER(name))` remains a real constraint. A residual race (two sets gaining the same name concurrently) is accepted: the duplicate is flagged invalid on suite-scoped reads, `createRun` refuses the suite and the run's metric read skips the name (`MetricNameCollisionChecker.findDuplicateNames`).

### D4. Compatibility alias for `/test-suites/{id}/metric-definitions`
Adding a metric the old way appends it to the suite's **inline set**: a PRIVATE Metric Set that is created silently the first time and reused afterwards. `POST /test-suites/{id}/metric-definitions` runs in one transaction:

1. Find the suite's private set (there is at most one). If none exists (first metric, or the earlier private set was published or deleted), lock the suite row (`SELECT ... FOR UPDATE`) and look again, so concurrent first adds share one set instead of the loser failing on the trigger; then create a PRIVATE `metric_sets` row (id generated first, name `METRIC_SET_<metric set id>`, e.g. `METRIC_SET_3f2a...`, `created_by` via `AuthorResolver`; the name is derived from the set's own id so private sets never collide and need no truncation) and attach it to the suite in `test_suite_metric_sets`.
2. Run the cross-set name-collision check against all metrics of all attached sets (409 `METRIC_NAME_COLLISION`; nothing is created, including the set).
3. Insert the TSMD with `metric_set_id` = the inline set. Ownership direction: the metric row points at its set (one metric, exactly one set; one set, many metrics). The set row does not reference metrics.
4. Revalidate the suite (metric context validation and score-reference warnings).

The client never sees or supplies a set; the response is the TSMD with `metricSetId` added (additive).

Reads return the union of the suite's attached sets' TSMDs (each with `metricSetId`). **Update and delete work on any metric in the union, including metrics that live in an attached PUBLIC set** (decision: allow edits for now). Such an edit is an edit of the shared set: it applies the same destructive-edit guards (`METRIC_SET_METRIC_IN_USE`, `METRIC_NAME_COLLISION`), bumps the set's `version` (unconditionally: the legacy endpoint carries no set `If-Match`), and revalidates **every** suite the set is attached to, so it changes metrics for all of them; the response is the same as for the set-scoped endpoint. Deleting the last metric of a PRIVATE set deletes the now-empty set (so the next inline add creates a fresh inline set); an empty PUBLIC set is kept, because other suites reference it. An empty PRIVATE set can still exist when created explicitly through `/metric-sets` (still at most one per suite). Aggregated endpoints (`/aggregated`) read the union.

*Alternatives considered:* (a) a new one-metric PRIVATE set per inline add — rejected: a suite would accumulate many hidden sets and the mental model is "my own metrics live together" in one private set; (b) copy-on-write when editing a PUBLIC metric through the suite endpoint — rejected for now in favour of direct edit (see above). Consequence of direct edit: a suite-level edit can affect other suites; this is mitigated by the dependents revalidation and the destructive guards, and may be revisited (e.g. an `If-Match` set version, or a confirmation flag) when the hardening change is reviewed.

Because a suite has at most one PRIVATE set, the cap below counts PUBLIC sets only.


### D5. Suite attach/detach API
`PUT /api/v1/test-suites/{id}/metric-sets` with `{ "metricSetIds": [...] }` replaces the suite's attached **PUBLIC** sets (idempotent, max `ValidationConstants.MAX_ATTACHED_PUBLIC_METRIC_SETS` = 20). PRIVATE sets of the suite are not touched by this call: they are neither detached by omission nor required in the list, and listing one that is already attached to this suite is a no-op. Rules: unknown set 404; a PRIVATE set attached to another suite 409 `PRIVATE_METRIC_SET_ALREADY_ATTACHED`; collisions 409 `METRIC_NAME_COLLISION`. A PRIVATE set is removed only by deleting its metrics through the alias (which drops it when empty) or by `DELETE /api/v1/metric-sets/{id}`. After a change the suite's metric validity and score warnings are recomputed. `TestSuiteResponseDto.metricSetIds` lists all attached sets, PUBLIC and PRIVATE.

`POST /test-suites/{id}/metric-sets/{setId}/detach` turns one attached PUBLIC set into the suite's own copy without breaking the one-private-set invariant: if the suite has no private set, a PRIVATE clone of the set (fresh set and metric ids) becomes its private set; if it already has one, the PUBLIC set's metrics are **copied into the existing private set** (fresh ids, collision check against all other attached sets and the private set's metrics). In both cases the PUBLIC set is then removed from the suite's attachments and is otherwise untouched. 409 `METRIC_NAME_COLLISION` on a collision, 409 when the set is PRIVATE or not attached. The same "create or merge into the suite's private set" rule applies to `POST /metric-sets/{id}/clone` with `bindToSuiteId`, and creating a PRIVATE set explicitly (`POST /metric-sets` with `bindToSuiteId`) fails with 409 `SUITE_ALREADY_HAS_PRIVATE_METRIC_SET` when the suite already has one. There is no `PUBLIC → PRIVATE` transition (the visibility endpoint was dropped); detach covers that need.

**Suite version.** The attached sets are part of the suite's representation (`metricSetIds`), so explicit attachment changes (replace when something changed, detach, create-and-bind, clone-and-bind creating the private set, delete of a PRIVATE set) bump the suite `version`, and `PUT /test-suites/{id}/metric-sets` accepts an optional `If-Match` with the suite version. The private set created or dropped implicitly by the legacy metric-definition endpoints does not bump it, so existing clients' suite `ETag`s stay valid.

**Suite file references (D5a).** Suite files (`@ef/suites/{suiteId}/...`) are deleted with their suite. A metric that is shared (PUBLIC set: create/update, publish, clone as PUBLIC) SHALL NOT reference any suite's files, and a metric copied into a suite (clone with `bindToSuiteId`, detach) SHALL reference only that suite's own files; otherwise 409 `SUITE_FILE_REFERENCE_IN_SHARED_METRIC_SET` (`MetricSetFileRefGuard`). *Alternative:* a set-scoped file area (`@ef/metric-sets/{id}/`) with copy-and-rewrite on publish and detach. Rejected for now as a larger change (new file scope, copies before the transaction, cleanup); the rejection keeps shared metrics correct, and users can use `public/` references.

### D6. Validation in suite context
TSMD binding validity depends on dataset schema and response-column union, so it is computed per suite. Hard validation (declaration version belongs to declaration, JSONata `condition` syntax, `::` not in names, binding shape) runs when a metric is written. Suite-context validation runs on attach and during dependent revalidation via `MetricDefinitionValidationService` with the suite's dataset schema and the suite's response-column union (request #0 plus the request chain, read from the suite today and from the bound Request Config once `add-request-config-entity` is implemented). `test_suite_metric_definitions.is_valid`/`validation_warnings` therefore hold only the set-level (suite-independent) result; the per-suite result is computed on read and reported on each metric; the suite's own `valid`/warnings are unaffected (configuration-only, as before), while the run guards and `findAllEnabledAndValidAggregatedByTestSuiteId` use the per-suite result. Persisting per-suite results is deferred to `reusable-entities-hardening` if read cost proves a problem.

### D7. Revalidation and destructive guards
Editing a PUBLIC set: refresh the score-reference warnings of every attached suite (ascending id) in the edit's transaction; a refresh failure fails the edit, because the refresh writes suite rows and a failed statement aborts the PostgreSQL transaction (per-suite isolation is not possible there). TSMD context validity is computed on read (D6). Guards (409): `METRIC_SET_METRIC_IN_USE` when a removed or renamed metric name is referenced by a dependent suite's `overallScore` or `testCaseOverallScore` (`metric::<name>::<field>`); `METRIC_NAME_COLLISION` per D3. Removing the last metric of a set is allowed. Deleting a PUBLIC set with dependents is rejected like datasets (409 `INVALID_OPERATION`) because the link FK is `RESTRICT`.

### D8. Overall score over the union
`ScoreReferenceValidator` and `OverallScoreDefinitionResolver` receive the union of attached sets' TSMD names instead of one suite's list. `SuiteScoreWarningsRefresher` is invoked from set mutations (for all dependents) and attachment changes. Unresolved references remain warnings (`UNRESOLVED_REFERENCE`) except where D7 blocks the edit.

### D9. Run execution and snapshots
`TestSuiteEvaluationJob` reads enabled-and-valid aggregated TSMDs across the attached sets (one repository query joining the link table). `run_metric_snapshots` is unchanged, so computations and past runs stay stable. Phase 2/3 query entities that join TSMDs by suite id go through the same join; the Query DSL entities that reference `test_suite_metric_definitions` are listed in the tasks and verified by their existing tests.

### D10. Clone
`TestSuiteCloneService`: PRIVATE sets are cloned (`MetricSetCloneService`: fresh set and TSMD ids, file-ref rewrite of `@ef/suites/{old}/` → `@ef/suites/{new}/` in bindings as today) and attached to the clone; PUBLIC sets are attached by reference; a `metricSetIds` override replaces only the PUBLIC sets, like `datasetId` replaces a shared dataset: the PRIVATE set is always cloned and cannot be listed (409). Existing TSMD revalidation after clone applies per attached set in the clone's context.

### D11. Layering
New services in `service.domain` (`MetricSetService`, `MetricSetQueryService`, `MetricSetCloneService`, `MetricNameCollisionChecker`, `MetricSetUsageChecker`), `data.db` repositories and RecordMappers for `metric_sets`, the link table and moved TSMD ownership, `web` controllers and DTOs. `TestSuiteService` talks to `MetricSetService`, never to its repository. A provider component breaks the `MetricSetService` ↔ `TestSuiteService` cycle like `DatasetSchemaProvider`.

## Risks / Trade-offs

- **Cross-set name collisions are application-enforced** → single `MetricNameCollisionChecker`, best-effort and lock-free; a concurrent duplicate is flagged on read and refused at run creation.
- **Per-suite validity computed on read** → bounded by the number of attached sets (max 20 PUBLIC plus the suite's private set) and the number of metrics per suite; revisit if hot.
- **Ownership change touches many readers** (Query DSL entities, run guards, CLI, `AggregatedMetricDefinition`) → inventory in tasks, each reader covered by its existing tests plus new ones.
- **Backfill breadth** → one SQL migration, row-count assertions, rehearsal on production-size data.
- **Alias semantics surprise** (the first inline add creates a hidden PRIVATE set; later adds reuse it; publishing it makes the next add create a new one) → documented, OpenAPI examples, scenarios in the spec.
- **Editing a shared metric from a suite endpoint affects other suites** → the edit runs through the set path with destructive guards, version bump and dependents revalidation; the response does not surface the affected suites (clients can read `GET /metric-sets/{id}/test-suites`); revisit with copy-on-write or an impact field if it surprises users.

## Migration Plan

1. `V1.41__Add_metric_sets.sql`: create `metric_sets` and `test_suite_metric_sets`, partial unique index, triggers.
2. Backfill: for each suite with at least one TSMD create one PRIVATE set grouping its existing metrics (name `'METRIC_SET_' || id`; grouping, not one set per metric, keeps the migration small and is equivalent from the API's point of view), link it, add `metric_set_id` to the TSMD rows (nullable first), then set `NOT NULL` and replace `uq_tsmd_suite_name` with a unique index on `(metric_set_id, LOWER(name))`.
3. Assert every TSMD row has a set and every suite with TSMDs has exactly one link; drop `test_suite_id`.
4. `./gradlew generateJooq`, commit diff, update `JooqSchemaDriftTest` and `docs/database-schema.md`.
5. Deploy application and migration together; forward-only, rollback via backup.

## Open Questions

- Should the overall score also be attachable/shareable later (a "scoring" entity)? Out of scope here.
- Is 20 attached PUBLIC sets the right cap?
- Safeguards for suite-level edits of shared metrics (confirmation, "all suites or only this one" choice, impact preview) are deliberately deferred: for now every edit applies in place immediately, as for datasets. Revisit after the first release together with `add-request-config-entity`.
- Should the alias endpoint list include a `metricSetId`/`metricSetName` per metric (assumed yes, additive)?
