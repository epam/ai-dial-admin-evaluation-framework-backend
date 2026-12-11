## Context

`test_suites` holds the whole request side of a suite as columns: `endpoint_ref`, `request_template`, `input_bindings`, `response_columns`, `additional_requests`, `request_name` and, for MCP suites, `argument_template`. Metric definitions bind to the dataset schema and to the flat response-column union (`ResponseColumnUnionResolver`), so request config and metrics are coupled through the response columns.

The dataset already solves "shared, referenced, edited in place" (see `docs/patterns/dataset-entity.md`): PUBLIC/PRIVATE visibility, a trigger that keeps a PRIVATE entity single-bound, `SELECT ... FOR UPDATE` on visibility transitions, a dependents endpoint, destructive-change guards, `detach-dataset`, and clone integration. This change reuses those mechanics for a second entity. No immutable version history is introduced: `version` is an optimistic-lock counter, and run snapshots (which already inline the request fields) keep past runs auditable.

Constraints: JDBC/jOOQ only, strict layering (`web → service → data.db`), a domain service injects only its own repository, `@LogExecution` on components, `@Transactional("metaTransactionManager")`, UUIDs as `VARCHAR(36)`, epoch-millis timestamps, defaults in `application.yml`.

## Goals / Non-Goals

**Goals:**
- One Request Config can be referenced by many suites; a single edit propagates to all of them.
- Existing clients of `/api/v1/test-suites` keep working unchanged (flat DTO).
- Same lifecycle and guard semantics as datasets so the model is learnable once.
- Past runs are unaffected by later config edits.

**Non-Goals:**
- Immutable versions or per-suite overrides of a shared config.
- Moving the call target, `testCaseFilter` or the overall-score settings off the suite.
- Sharing metrics (`add-metric-set-entity`) or combined composition validation (`reusable-entities-hardening`).

## Decisions

### D1. Entity shape and what stays on the suite
`request_configs` columns: `id`, `name`, `description`, `visibility` (`PUBLIC`/`PRIVATE`), `config_type` (`HTTP`/`MCP_TOOL`), `version`, `created_by`, `created_at`, `updated_at`, plus the moved JSONB/text columns `endpoint_ref`, `request_template`, `input_bindings`, `response_columns`, `additional_requests`, `request_name`, `argument_template`, `is_valid`, `validation_warnings`.

The call target (`suite_type`, `deployment_ref`, `routes_ref`, `mcp_deployment_ref`, `tool_ref`) stays on the suite because it is what differs between applications; the suite keeps `test_case_filter` and the overall-score columns. *Alternative considered:* include the target in the config so one entity fully describes how to call an app. Rejected: the main use case is "same request shape, different deployment".

`config_type` exists because HTTP suites and MCP suites carry different request fields. Binding validates `config_type` against `suite_type` (`DEPLOYMENT`/`ROUTE` ⇒ `HTTP`, `MCP_TOOL` ⇒ `MCP_TOOL`), error `REQUEST_CONFIG_TYPE_MISMATCH` (409 on bind, 400 on create/update).

### D2. Reference model: nullable FK, PRIVATE single-binding trigger
`test_suites.request_config_id VARCHAR(36) NULL REFERENCES request_configs(id) ON DELETE RESTRICT`. A `BEFORE INSERT OR UPDATE OF request_config_id` trigger (`tg_test_suites_private_request_config_guard`) copies the dataset trigger: lock the config row, and if `visibility = 'PRIVATE'` and another suite is already bound, raise `P0001` / `PRIVATE_REQUEST_CONFIG_ALREADY_BOUND`; early-return on `NULL`. The global exception handler already maps `P0001` by message; add the new message mapping. Application pre-checks produce the same 409 before the trigger fires.

Name uniqueness: a **partial** unique index on `LOWER(name)` where `visibility = 'PUBLIC'`. Datasets use a global unique name; here PRIVATE configs are mostly auto-created from inline suite writes and carry derived names, so a global constraint would produce spurious conflicts. Uniqueness is enforced when a config becomes PUBLIC (publish/transition), error `UNIQUE_CONSTRAINT_VIOLATION`.

### D3. Flat suite API via a resolved view
`TestSuiteResponseDto` keeps its request fields, filled from the bound config, and gains `requestConfigId`. `TestSuiteRequestDto` gains `requestConfigId`. Rules (enforced in `TestSuiteService`, validation in `TestSuiteRequestValidator`):

| Request | Result |
|---|---|
| `requestConfigId` set and no inline request fields | attach that config (after type, PRIVATE-binding and context validation) |
| `requestConfigId` and any inline request field set | 400 `REQUEST_CONFIG_INLINE_CONFLICT` |
| inline fields only, suite has no config | create a PRIVATE config from them and bind it, in the same transaction |
| inline fields only, suite bound to PRIVATE config | update that config (bump its `version`) |
| inline fields only, suite bound to PUBLIC config | update that shared config in place (same as editing it on its own tab): config `version` bumped, destructive-column guard `REQUEST_CONFIG_COLUMN_IN_USE`, every suite bound to it revalidated; no copy is made |
| `requestConfigId` changes away from a PRIVATE config | 409 `PRIVATE_REQUEST_CONFIG_REBIND_FORBIDDEN` |
| no `requestConfigId` and no inline request field, suite has no config | nothing is created; `requestConfigId` stays `null` (same required fields as today: only `name` and the type-specific target fields) |

**Editing rule.** A shared (PUBLIC) config can be edited from two places and both change the same shared config in place: the Request Configs tab (`PUT /api/v1/request-configs/{id}`, with `If-Match`) and the suite tab (inline fields on `PUT /api/v1/test-suites/{id}`). There is **no silent copy-on-write** and no 409 for editing a shared config from the suite tab: the user is editing the shared thing and every suite using it follows, exactly as for metrics and for dataset content (which is likewise changed in place, only through its own endpoints). The suite-tab edit goes through the same service path as the entity endpoint (row lock, validation, destructive guard, dependents revalidation), and the suite response reports the number of other suites affected (`requestConfigDependentCount`, additive) so the UI can show a hint. Detach (D7) and `PATCH /visibility` to PRIVATE stay available as explicit, user-initiated ways to stop sharing.

Inline validation is byte-for-byte the existing validation, moved to run on the effective request configuration. An "effective view" component (`SuiteRequestView`/`ResolvedSuiteRequest`, an injectable `@Component` in `service.domain`) merges suite target + config and is the single input for validation, snapshot building and resolved-request/try-it-out, so no caller reads config columns twice. *Alternative considered:* keep columns on `test_suites` and let a config override them. Rejected: two sources of truth.

### D4. Suite delete, unbound suites, run guard
Suite delete removes a bound PRIVATE config in the same transaction (after the suite row, same lock order as dataset PRIVATE handling); a PUBLIC config is untouched. A suite may have `request_config_id = NULL` (created without request fields); it can be edited but a run attempt returns 409 `SUITE_HAS_NO_REQUEST_CONFIG`, added as an ordered guard alongside the existing `createRun` guards. This keeps today's required fields unchanged: suite create requires only `name` plus the type-specific target fields (`SuiteTargetResolver.fromRequest`), and none of the request fields is mandatory. Backfill guarantees every existing suite has a config, so an unbound suite only arises for suites created without request fields afterwards.

### D5. Validation in suite context and dependent revalidation
A config alone cannot know whether TSMD bindings resolve (they need the suite's dataset and the response-column union), so validity is evaluated per suite. `request_configs.is_valid`/`validation_warnings` hold only suite-independent findings (template syntax, column definitions, chain limits: ≤10 requests, ≤50 columns total). Suite-level warnings are produced by `SuiteValidationService` against the effective view.

On `PUT /request-configs/{id}` (and publish/visibility changes that alter content), the service runs a synchronous, per-suite resilient pass over dependents: for each dependent suite re-run `SuiteValidationService.validateSuite` and `TestSuiteMetricDefinitionService.revalidateAllForSuite`; a failure for one suite is logged with the exception and does not fail the edit or other suites. The config row lock is taken first, then suites in id order, to avoid deadlock with concurrent suite writes. *Alternative considered:* asynchronous task. Rejected for now, consistent with the dataset path being synchronous.

### D6. Destructive-edit guard
Response columns have no stable ids, so a rename is a removal plus an addition. A PUT to a PUBLIC config with dependents is rejected with 409 `REQUEST_CONFIG_COLUMN_IN_USE` (listing dependent suite names, mirroring the dataset message style) when it removes a response-column name (from request #0 or any chained request) that a dependent suite's TSMD binds with source `Response`. Changing `config_type` of a config with dependents is rejected 409. The lookup goes through `TestSuiteMetricDefinitionService` (owning service), reached from `RequestConfigService` via a small provider component (like `DatasetSchemaProvider`) to avoid the would-be bean cycle. Conditions that reference `request.name` are JSONata and cannot be statically checked; they surface as suite warnings only. PRIVATE configs are not guarded (the single bound suite is revalidated after the edit, as today).

### D7. Visibility, publish, clone, detach
Mirror datasets exactly: `PATCH /visibility` (PRIVATE→PUBLIC always; PUBLIC→PRIVATE only with exactly one bound suite, else `PRIVATE_TRANSITION_INVALID_BINDING_COUNT`; row lock, idempotent no-op), `POST /publish` (optional name/description, no-op when unchanged), `POST /clone` (`RequestConfigCloneService`, name via a `deriveCloneName` equivalent; see the unbound-PRIVATE note below), and `POST /test-suites/{id}/detach-request-config` (fork PUBLIC config into a PRIVATE clone, rebind, original untouched; 409 if unbound or already PRIVATE).

*Unbound PRIVATE configs:* datasets allow create-and-bind for PRIVATE via `bindToSuiteId`. Same here: `POST /request-configs` with `visibility: PRIVATE` requires `bindToSuiteId`; PUBLIC forbids it. `POST /request-configs/{id}/clone` always produces a PUBLIC copy unless `bindToSuiteId` is given, avoiding orphan PRIVATE rows. With `bindToSuiteId` the PRIVATE copy replaces a PUBLIC config or no config on that suite; if the suite is already bound to a PRIVATE config the call fails with 409 `PRIVATE_REQUEST_CONFIG_REBIND_FORBIDDEN` (a suite never has two configs, and a PRIVATE config is never silently overwritten). A PRIVATE config can be turned PUBLIC (publish) and back (`PATCH /visibility`, exactly one bound suite), which is the supported route to "share it, then take it back to edit privately".

### D8. Suite clone
`TestSuiteCloneService` handles the config like it handles the dataset: PUBLIC config is shared by reference; PRIVATE config is auto-cloned (`RequestConfigCloneService.cloneRow`) and bound to the clone; an explicit `requestConfigId` in the clone request rebinds (forbidden for a PRIVATE source, `PRIVATE_REQUEST_CONFIG_REBIND_FORBIDDEN`). Existing inline overrides in the clone request (`endpointRef`, `requestTemplate`, `inputBindings`, `responseColumns`, MCP fields) keep working: when present on a PUBLIC source, a PRIVATE derived config with the overrides applied is created instead of sharing; combining `requestConfigId` with such overrides is 400. TSMD revalidation after clone triggers when `datasetId`, `responseColumns` or the config changes, as today.

### D9. Files
Config-scoped files live at `@ef/request-configs/{configId}/{filename}` with `/api/v1/request-configs/{id}/files` (upload/list/download/delete, same behaviour as `FileController`). The suite files endpoint stays (TSMD bindings and legacy refs still use it). Backfilled configs keep legacy `@ef/suites/{suiteId}/…` references verbatim. When a config becomes PUBLIC (publish or transition) and its content still references `@ef/suites/{x}/`, the service copies those files into the config folder before the transaction, rewrites the references inside the transaction, and best-effort deletes the copies if the transaction fails (same pattern as `DatasetCloneService.copyDatasetFiles`). This keeps a shared config alive after the original suite is deleted. Clone of a PRIVATE config copies its config-scoped files and rewrites `@ef/request-configs/{old}/` → `{new}`; legacy suite refs are rewritten as `@ef/suites/{old}/` → `@ef/suites/{newSuite}/` only on suite clone, as now.

### D10. Snapshot and execution
`SuiteSnapshotBuilder.build(suite, dataset)` becomes `build(suite, requestView, dataset)`. The snapshot keeps the same inlined fields and `snapshotVersion` `"2"`; it adds an optional `requestConfigRef {id, version, name}` (additive, ignored by older readers; legacy null-snapshot synthesis uses the effective view). The runner module is unaffected: it consumes `SuiteSnapshotDto`/`SuiteDefinition`, never the config entity. The CLI uses the REST DTOs, which are unchanged apart from the additive field.

### D11. Layering and components
New in `service.domain`: `RequestConfigService` (CRUD, visibility, publish, revalidation orchestration), `RequestConfigQueryService` (read facade used by `TestSuiteService`, snapshot and try-it-out so they never touch `RequestConfigRepository`), `RequestConfigCloneService`, `RequestConfigContentValidator` (extracted from `TestSuiteRequestValidator`, injectable), `RequestConfigUsageChecker` (column-in-use lookup), `ResolvedSuiteRequestFactory`. In `data.db`: `RequestConfig` pure carrier, `RequestConfigRepository`/`PostgresRequestConfigRepository`, `RequestConfigRecordMapper`, filter/sort whitelists. In `web`: `RequestConfigController`, `RequestConfigFileController`, DTOs and MapStruct `RequestConfigMapper`. `TestSuiteService` calls `RequestConfigService` (never the repository). A `RequestConfigVisibilityRuleException` carries the 409 codes, handled like `DatasetVisibilityRuleException`.

## Risks / Trade-offs

- **Backfill breadth** (every suite row) → single SQL migration with a `INSERT … SELECT`, deterministic id mapping through a temp mapping table, row-count assertion at the end, rehearsal on a production-size snapshot.
- **Dropping columns is forward-only** → column drop is in the same migration only after the count assertion; keep the migration reviewed against all readers (grep for each column in `src/main`, `eval-cli`, query DSL entities, `docs/database-schema.md`).
- **Per-suite validity with many dependents** → synchronous pass is O(#dependents); acceptable at current scale; revisit with an async task if dependents per config grow large. Failures are isolated per suite.
- **Stale legacy file refs** → publish-time copy-and-rewrite (D9); a still-private config keeps working because it dies with its suite.
- **Lock ordering** → always config row, then suite rows; documented in the pattern doc so later entities (metric sets) follow it.
- **Name uniqueness only for PUBLIC** → duplicates among PRIVATE configs are expected and invisible (PRIVATE configs are not listed).
- **Flat DTO ambiguity** (inline vs id) → explicit 400/409 codes above and OpenAPI examples for each path.

## Migration Plan

1. `V1.42__Add_request_configs.sql`: create `request_configs` (+ partial unique index, check constraints for visibility/config_type), add `test_suites.request_config_id` (nullable, FK RESTRICT), create the trigger function and trigger.
2. Backfill: for each suite insert one PRIVATE config (`config_type` from `suite_type`, name `"<suite name> request config"` truncated to the name limit, `version = 0`, copied columns, copied validity), set `request_config_id`; assert `COUNT(request_configs) = COUNT(test_suites)`.
3. Drop the moved columns from `test_suites`.
4. Run `./gradlew generateJooq`, commit the diff; update `JooqSchemaDriftTest` registrations and `docs/database-schema.md`.
5. Deploy application and migration together (no dual-read period). Rollback is a restore from backup; the migration is forward-only.

## Open Questions

- Exact error status for `REQUEST_CONFIG_TYPE_MISMATCH`: 400 on suite create/update, 409 when bound through detach/clone (assumed).
- Safeguards for suite-level edits of shared configs (confirmation, "all suites or only this one" choice, impact preview) are deliberately deferred: for now every edit applies in place immediately, as for datasets and metrics; the API only exposes `requestConfigDependentCount` so a UI can warn. Revisit after the first release together with `add-metric-set-entity`.
- Whether `endpointRef` belongs to the config for ROUTE suites or must be re-resolved against the route; assumed it stays in the config and is validated against the suite's target at bind time via `EndpointSchemaRefResolver`.
