## Context

Suites now compose three shareable entities. Validation of the combination currently lives in several places: `SuiteValidationService`, TSMD context validation, score-reference validation, and the `createRun` guards. Each earlier change added its own revalidation pass. Users also have no place to see what a suite shares and with whom.

## Goals / Non-Goals

**Goals:**
- One validator for the combined state; one place to answer "can this suite run, and with what warnings?".
- A composition view that makes sharing visible.
- Keep cross-environment tooling working.

**Non-Goals:** new entities, bulk operations (clone or rebind many suites; clients loop over the existing single-suite endpoints), immutable versions, persisted validity cache.

## Decisions

### D1. `SuiteCompositionValidator`
An injectable `@Component` in `service.domain` that takes the effective composition (suite target, dataset schema via `DatasetSchemaProvider`, Request Config via `RequestConfigQueryService`, attached sets via `MetricSetQueryService`) and returns `{valid, warnings, runnable, blockingReasons}`. It composes the existing validators (request validation context, `MetricDefinitionValidationService`, `ScoreReferenceValidator`) instead of duplicating them. `SuiteValidationService.validateSuite`, the dependent-revalidation passes and `createRun` call it. *Alternative:* leave logic spread out. Rejected: three entities multiply the number of call sites.

`runnable` rules: dataset bound, Request Config bound, at least one runnable test case (existing guard), config type compatible. Zero attached Metric Sets or zero runnable metrics gives warning `NO_METRICS_ATTACHED`, not a block.

### D2. Composition view
`GET /api/v1/test-suites/{id}/composition` returns refs only (no payloads): dataset, request config, metric sets, each with `id`, `name`, `visibility`, `version`, `valid` and `dependentSuiteCount` (from the dependents queries via the three query services). Read-only, no locks.

### D3. Run completeness guard ordering
`createRun` guard order becomes: dataset bound, Request Config bound, composition runnable (validator), zero runnable test cases, then the existing ones. Error codes unchanged (`SUITE_HAS_NO_DATASET`, `SUITE_HAS_NO_REQUEST_CONFIG`, `INVALID_OPERATION`).

### D4. Cross-environment CLI
`eval-cli` clone continues to create the suite in the target environment with inline request fields and inline metric definitions, so the target creates PRIVATE entities. Shared (PUBLIC) entities of the source environment are not replicated. Fetch continues to read the flat DTO and the alias metric-definition endpoints. No CLI contract change; this change adds regression tests and a spec statement.

### D5. Guardrails
ArchUnit tests: services of one domain do not depend on another domain's repository for `RequestConfig`, `MetricSet` and `Dataset`; revalidation passes acquire locks only through the shared helper that enforces "entity rows first, suites by ascending id". `docs/patterns/shared-entities.md` documents the common mechanics (visibility, PRIVATE guard, publish, detach, destructive guards, revalidation, lock order).

## Risks / Trade-offs

- **Per-suite validity is computed on read** → the validator is the single place to add a persisted cache later without touching callers.
- **Refactoring several call sites onto the validator** → covered by the existing suite, run and TSMD tests plus new validator tests; no behavior change besides the `NO_METRICS_ATTACHED` warning and guard order.

## Migration Plan

No schema change and no new configuration. Deploy with the application; roll back by redeploying the previous version.

## Open Questions

- Should bulk clone/rebind come back as a separate change? Deferred until users ask; the dependents endpoints already supply the suite ids a client would loop over.
