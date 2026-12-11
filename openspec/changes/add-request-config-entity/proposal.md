## Why

A test suite embeds its request template, input bindings, response columns and request chain as JSONB columns on `test_suites`. Only the dataset is a shared entity today. To evaluate an alternative application (a different RAG implementation, a different deployment) against the same datasets and metrics, users must clone every suite and repeat the same request/columns edit in each copy. To evaluate the same application on a different dataset, they re-enter the template and columns by hand. There is no single place to change a request configuration once and have every suite that uses it pick it up.

This is one of three changes that make suite components reusable entities, modelled on the existing `Dataset` entity (the others are `add-metric-set-entity` and `reusable-entities-hardening`). It is independent of `add-metric-set-entity` and may be implemented before or after it; `reusable-entities-hardening` needs both. If `add-metric-set-entity` is implemented first, dependent revalidation in this change revalidates each suite's metrics through the attached Metric Sets instead of the suite-owned metric definitions. It extracts the **Request Config**: the request template and columns configuration.

## What Changes

- Introduce a new **Request Config** entity with `PUBLIC`/`PRIVATE` visibility, an optimistic-lock `version` (no immutable version history, same as datasets), CRUD endpoints under `/api/v1/request-configs`, and a dependents listing.
- A Request Config owns the request-side configuration moved off the suite: `endpointRef`, `requestTemplate`, `inputBindings`, `responseColumns`, `additionalRequests` (the request chain), `requestName` and the MCP `argumentTemplate`. It carries a `configType` (`HTTP` or `MCP_TOOL`) so it can only be bound to a suite of a compatible `suiteType`.
- A suite references at most one Request Config through a new nullable `test_suites.request_config_id` (`ON DELETE RESTRICT`). The call target (`deploymentRef`, `routesRef`, `mcpDeploymentRef`, `toolRef`, `suiteType`), `testCaseFilter` and the overall-score settings **stay on the suite**.
- A PRIVATE Request Config is bound to at most one suite (database trigger plus an application pre-check, same mechanism as `PRIVATE_DATASET_ALREADY_BOUND`). A PUBLIC one can be bound to many suites.
- The suite API stays **flat and backwards compatible**: `TestSuiteResponseDto` still returns the resolved request fields and additionally returns `requestConfigId`. `TestSuiteRequestDto` accepts either inline request fields (written to the suite's own PRIVATE config, created lazily) or a `requestConfigId` (attach a shared one), but not both.
- **Shared configs can be edited from both tabs.** The Request Configs tab (`PUT /api/v1/request-configs/{id}`, `If-Match`) and the suite tab (inline request fields on `PUT /api/v1/test-suites/{id}`) edit the same shared config in place: no silent copy, no 409. Either way the config's `version` is bumped, dependents are revalidated and the destructive column guard applies; the suite response additionally returns `requestConfigDependentCount` so a client can warn that other suites are affected. To stop sharing explicitly, the user makes the config PRIVATE again (`PATCH /visibility` when exactly one suite uses it) or forks it with the new `POST /api/v1/test-suites/{id}/detach-request-config` (PRIVATE clone, rebind, mirroring `detach-dataset`).
- **Same required fields as today.** Suite create keeps requiring only `name` and the type-specific target fields. A suite created with no request fields has no Request Config (`requestConfigId = null`) and cannot run until one is attached or created; a suite created with any inline request field gets a PRIVATE config, and one created with `requestConfigId` references that (PUBLIC or PRIVATE) config. Nothing new becomes mandatory.
- Visibility lifecycle mirrors datasets: `PATCH /api/v1/request-configs/{id}/visibility` and `POST /api/v1/request-configs/{id}/publish`, plus `POST /api/v1/request-configs/{id}/clone`.
- Editing a PUBLIC config revalidates every dependent suite synchronously (per-suite resilient, including that suite's metric definitions). Destructive edits that would orphan metric bindings of a dependent suite (removing or renaming a response column that a dependent suite's metric definition binds) are rejected with 409.
- Suite clone, run snapshot, resolved-request/try-it-out and validation read the request configuration through the bound Request Config. The run snapshot shape is unchanged (`snapshotVersion` stays `"2"`) and gains an additive optional `requestConfigRef {id, version, name}`.
- Request-config-scoped DIAL files use `@ef/request-configs/{configId}/{filename}` with `/api/v1/request-configs/{id}/files`. Promoting a config to PUBLIC copies any legacy suite-scoped files it references into the config folder and rewrites the references, so deleting the original suite cannot break a shared config.
- A Flyway migration creates `request_configs`, backfills one PRIVATE config per existing suite from its current columns, sets `request_config_id`, and drops the moved columns from `test_suites`. **BREAKING (internal only):** `data.db` `TestSuite` no longer carries these fields; the public REST contract of `/api/v1/test-suites` is unchanged apart from additive fields.

Implemented vs Planned: everything above is **Planned**. The Metric Set entity, cross-entity validation are out of scope and belong to the two follow-up changes; bulk operations are not planned.

Goals: reuse of request template and columns across suites; single-edit propagation; no behavioural change for existing clients. Non-goals: immutable version history, per-suite overrides of a shared config, moving the target or the overall score off the suite, reusing metrics (next change).

## Capabilities

### New Capabilities
- `request-configs`: the Request Config entity, its CRUD, visibility, publish, clone, dependents listing, PRIVATE-binding guard, dependent revalidation, destructive-edit guards and file scope.

### Modified Capabilities
- `test-suites`: suites reference a Request Config via `requestConfigId`; flat DTO resolution; inline edits update the bound config in place (shared or private) with dependent count; run guard for a suite without a config; suite delete removes its PRIVATE config.
- `test-suite-clone`: clone shares a PUBLIC config, auto-clones a PRIVATE one, accepts a `requestConfigId` override, and derives a PRIVATE config when inline overrides are applied to a PUBLIC source.
- `request-template`: the template and input bindings are owned by the Request Config and validated in the bound suite's context.
- `response-columns`: response columns (and the chain's column union) are owned by the Request Config; removal/rename is guarded for PUBLIC configs with dependents.
- `multi-request-suite`: the request chain (`additionalRequests`, `requestName`) is owned by the Request Config.
- `suite-run-snapshot`: snapshot built from the resolved config; additive optional `requestConfigRef`.
- `tsmd-validation`: binding validation reads the response-column union from the bound Request Config.

OpenAPI examples and the `OpenApiQueryParamCustomizer` registry entry are covered as requirements inside `request-configs` (no separate delta for `openapi-examples` or `openapi-query-param-docs`). The Flyway backfill is operational and lives in `design.md`/`tasks.md`, not in specs. `detach-request-config` is specified in `request-configs`, not in `detach-dataset`. Modified capabilities use ADDED delta requirements that state the new ownership and rules; they do not rewrite existing requirement blocks.

## Impact

- **Database:** Flyway `V1.42__Add_request_configs.sql` (new table, trigger `tg_test_suites_private_request_config_guard`, backfill, drop of moved columns, partial unique index on `LOWER(name)` for PUBLIC configs). Update `docs/database-schema.md`; run `./gradlew generateJooq` and commit; register in `JooqSchemaDriftTest`.
- **New code:** `RequestConfig` model, `RequestConfigRepository` + Postgres impl + `RequestConfigRecordMapper`, `RequestConfigService`, `RequestConfigQueryService` (read facade), `RequestConfigCloneService`, `RequestConfigController`, `RequestConfigFileController`, DTOs and `RequestConfigMapper`, `RequestConfigVisibilityRuleException`.
- **Changed code:** `TestSuite`, `TestSuiteMapper`, `TestSuiteService`, `TestSuiteRequestValidator`, `SuiteValidationService`, `TestSuiteCloneService`, `SuiteSnapshotBuilder`, `TestSuiteMetricDefinitionService` (column-usage lookup), resolved-request and try-it-out services, `OpenApiQueryParamCustomizer`, and the CLI clone path if it relies on removed fields (REST contract unchanged).
- **APIs:** new `/api/v1/request-configs/**` and `POST /api/v1/test-suites/{id}/detach-request-config`; additive `requestConfigId` on suite DTOs.
- **Config:** no new configuration properties expected; if pagination defaults for the new list endpoint are added, `docs/configuration.md` must be updated.
- **Risks:** the backfill touches every suite row (needs rehearsal on production-sized data); suite-scoped file references in backfilled configs; consistent per-suite validity when many suites share one config; lock ordering between config rows and suite rows (config row first, as with datasets).
- **Rollout:** single deploy; migration is forward-only. **Test plan:** unit tests for services/validators/mappers, `RequestConfigFunctionalTests` registered in `PostgresFunctionalTests`, a migration/backfill test, `LayeredArchitectureTest`, OpenAPI examples test, and run-snapshot regression tests.
