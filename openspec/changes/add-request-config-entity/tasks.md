## 1. Schema and data layer

- [ ] 1.1 Add `src/main/resources/db/migration/meta/POSTGRES/V1.42__Add_request_configs.sql` (V1.42 assumes `add-metric-set-entity` took V1.41; use the next free number if the order differs): create `request_configs` (header columns, `config_type`, moved JSONB/text columns, `is_valid`, `validation_warnings`, check constraints for `visibility`/`config_type`, partial unique index on `LOWER(name)` where `visibility = 'PUBLIC'`), add nullable `test_suites.request_config_id` with FK `ON DELETE RESTRICT`. Done when the migration applies on an empty database.
- [ ] 1.2 In the same migration add the `tg_test_suites_private_request_config_guard` function and trigger (lock config row, raise `P0001` `PRIVATE_REQUEST_CONFIG_ALREADY_BOUND`, early-return on `NULL`).
- [ ] 1.3 In the same migration backfill one PRIVATE config per suite (derive `config_type` from `suite_type`, name `"<suite name> request config"` truncated to the name limit, copy columns and validity, `version = 0`), set `request_config_id`, assert `COUNT(request_configs) = COUNT(test_suites)`, then drop the moved columns from `test_suites`.
- [ ] 1.4 Run `./gradlew generateJooq`, commit `src/main/java-generated/` changes, register `request_configs` in `JooqSchemaDriftTest`, and update `docs/database-schema.md` (new table, trigger, dropped columns).
- [ ] 1.5 Add `RequestConfig` pure-carrier model, `RequestConfigRecordMapper`, `RequestConfigRepository` interface and `PostgresRequestConfigRepository` (CRUD, `findByIdForUpdate`, list with `FilterWhitelists`/`SortWhitelists`, dependents query, count of bound suites); adapt `TestSuite`, `TestSuiteRecordMapper` and `PostgresTestSuiteRepository` to drop the moved fields and add `requestConfigId`.

## 2. Core services

- [ ] 2.1 Extract `RequestConfigContentValidator` (injectable `@Component`) from `TestSuiteRequestValidator`: template structure, bindings shape, response columns, chain limits, column-name uniqueness; unit tests cover each rule with the previous messages preserved.
- [ ] 2.2 Implement `RequestConfigService` (`@Transactional("metaTransactionManager")`): create (PUBLIC, or PRIVATE with atomic `bindToSuiteId`), get, update with `If-Match`, delete (PUBLIC restrict, PRIVATE unbind-and-delete), `AuthorResolver` and `Clock` usage, name-uniqueness handling.
- [ ] 2.3 Implement visibility transition and publish in `RequestConfigService` with `SELECT … FOR UPDATE`, binding-count rule, idempotent no-op, and legacy-suite-file promotion on becoming PUBLIC (copy before the tx, rewrite refs in the tx, best-effort cleanup on failure).
- [ ] 2.4 Implement `RequestConfigQueryService` (read facade used by suite service, snapshot builder, try-it-out) and `ResolvedSuiteRequestFactory` producing the effective request view from suite target plus config.
- [ ] 2.5 Implement `RequestConfigUsageChecker` and the destructive-edit guard (`REQUEST_CONFIG_COLUMN_IN_USE`, `configType` change guard), reaching metric definitions only through `TestSuiteMetricDefinitionService`; break the bean cycle with a provider component like `DatasetSchemaProvider`.

## 3. Suite integration

- [ ] 3.1 Update `TestSuiteRequestDto`/`TestSuiteResponseDto` (`requestConfigId`, OpenAPI `@Schema` examples) and `TestSuiteMapper` so responses stay flat and resolved.
- [ ] 3.2 Implement the suite write rules in `TestSuiteService` and `TestSuiteRequestValidator` (inline edits update the bound config in place, PRIVATE or PUBLIC, through the same service path as the entity endpoint; a suite created with no request fields and no id gets no config, keeping today's required fields; expose additive `requestConfigDependentCount` on the suite response): attach by id, inline-to-PRIVATE create/update, `REQUEST_CONFIG_INLINE_CONFLICT`, `PRIVATE_REQUEST_CONFIG_REBIND_FORBIDDEN`, `REQUEST_CONFIG_TYPE_MISMATCH`, app-level `PRIVATE_REQUEST_CONFIG_ALREADY_BOUND` pre-check.
- [ ] 3.3 Map `P0001` `PRIVATE_REQUEST_CONFIG_ALREADY_BOUND` and the new rule exceptions (`RequestConfigVisibilityRuleException`) in the global exception handler with fixed messages; add the new codes to `ErrorCode` handling and docs.
- [ ] 3.4 Suite delete removes a bound PRIVATE config in the same transaction; add the `SUITE_HAS_NO_REQUEST_CONFIG` run guard in order after the dataset guard in `createRun`.
- [ ] 3.5 Implement dependent revalidation (`SuiteValidationService.validateSuite` plus `TestSuiteMetricDefinitionService.revalidateAllForSuite`) per suite, resilient, config row then suites in id order; invoke it from config update, publish and from suite attach.

## 4. Controllers, clone, detach, files

- [ ] 4.1 Add `RequestConfigController` (`/api/v1/request-configs`: list, get with `ETag`, create, `PUT`, delete, `PATCH /{id}/visibility`, `POST /{id}/publish`, `GET /{id}/test-suites`, `POST /{id}/clone`) with `@Validated`, `PaginationParamResolver`, `@FilterParam`, DTOs and `RequestConfigMapper`; add the list entry to `OpenApiQueryParamCustomizer`.
- [ ] 4.2 Add `RequestConfigCloneService` (row copy, name derivation, config-scoped file copy and `@ef/request-configs/{old}/` rewrite, cleanup on failure) and wire `POST /{id}/clone` including `bindToSuiteId` (replace a PUBLIC or missing config; 409 `PRIVATE_REQUEST_CONFIG_REBIND_FORBIDDEN` when the suite has a PRIVATE one).
- [ ] 4.3 Add `POST /api/v1/test-suites/{id}/detach-request-config` in `TestSuiteController` and `TestSuiteService` (pre-tx file copy, tx with clone and rebind, best-effort cleanup).
- [ ] 4.4 Add `RequestConfigFileController` (`/api/v1/request-configs/{id}/files` upload/list/download/delete) reusing `FileService` with the `@ef/request-configs/{id}/` scope; delete files when a config is deleted.
- [ ] 4.5 Update `TestSuiteCloneService` per the spec: share PUBLIC, clone PRIVATE, `requestConfigId` override, derived PRIVATE config for inline overrides, `REQUEST_CONFIG_INLINE_CONFLICT`, revalidation trigger condition; keep the existing file-rewrite behavior for TSMD bindings.

## 5. Snapshot, execution and other readers

- [ ] 5.1 Change `SuiteSnapshotBuilder` to build from the effective request view and emit optional `requestConfigRef`; keep `snapshotVersion` `"2"`; update `SuiteSnapshotDto` (additive field) and legacy null-snapshot synthesis.
- [ ] 5.2 Switch resolved-request, try-it-out, `TestSuiteEvaluationJob`, template-variable and any other reader of the removed suite columns to the effective view (grep every moved column name across `src/main`, `evaluation-runner-core`, `eval-cli`, query DSL entities).
- [ ] 5.3 Verify the `eval-cli` clone/fetch/run paths still work against the unchanged REST contract; adjust only if they depend on removed internal types; run `./gradlew :eval-cli:test :evaluation-runner-core:test`.

## 6. Tests

- [ ] 6.1 Unit tests: `RequestConfigService`, `RequestConfigContentValidator`, `RequestConfigUsageChecker`, `ResolvedSuiteRequestFactory`, `RequestConfigMapper`, `RequestConfigRecordMapper`, suite write rules, clone rules, snapshot builder (`requestConfigRef`).
- [ ] 6.2 Functional tests `AbstractRequestConfigFunctionalTest` / `RequestConfigFunctionalTests` registered as `@Nested` in `PostgresFunctionalTests` using `MetaTestDataHelper` (add helper methods): CRUD, visibility, publish, dependents, PRIVATE binding race (409), destructive-edit 409, dependent revalidation, detach, clone and clone-bind rules, file promotion on publish, inline edit of a PUBLIC config changes it for all suites (version bump, dependents revalidated, column-guard 409, no copy, correct `requestConfigDependentCount`), and edits after making PRIVATE or detaching affect only that suite, suite created with only name and target stays unbound and cannot run.
- [ ] 6.3 Update existing suite, clone, run-snapshot, resolved-request and TSMD functional tests for the flat-DTO compatibility; add a backfill/migration test (suite rows seeded before the migration end up with one PRIVATE config each and unchanged API output).
- [ ] 6.4 Add the OpenAPI examples files under `src/main/resources/openapi/examples/` (minimal + full) and a test asserting they appear in `/v3/api-docs`; run `LayeredArchitectureTest`, `LoggingConventionTest`, `SecretHandlingLoggingTest`.
- [ ] 6.5 Run `./gradlew spotlessApply checkstyleMain checkstyleTest`, the new unit tests, and the targeted functional suites (`PostgresFunctionalTests$RequestConfigTests` plus the touched suite/clone/run nested classes); a task is complete only after execution.

## 7. Documentation and specs

- [ ] 7.1 Add `docs/patterns/request-config-entity.md` (lock order, flat-DTO rules, dependent revalidation, file scope) and a row in the AGENTS.md Unique Patterns table; update `docs/key-packages.md`.
- [ ] 7.2 Update `docs/design/entity-relationship-model.md` and `docs/database-schema.md` for the new entity relationships.
- [ ] 7.3 Update OpenAPI `@Schema` examples for the changed suite DTOs.
- [ ] 7.4 Update `openspec/specs/` by syncing the delta specs (new `request-configs` folder, additions to the seven modified specs) and update `openspec/specs/README.md` per the Spec Index Maintenance Policy (new spec folder `request-configs`).
- [ ] 7.5 Update AGENTS.md per AGENTS.md Maintenance guidelines (done: Unique Patterns table and Dataset-style entity note reflect the Request Config).
