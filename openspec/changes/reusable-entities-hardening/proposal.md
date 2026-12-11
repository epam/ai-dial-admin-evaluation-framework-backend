## Why

After `add-request-config-entity` and `add-metric-set-entity`, a suite is a composition of a dataset, a Request Config and attached Metric Sets, each shareable. The individual entities work, but two things are still missing: there is no single view of what a suite is composed of and who shares what, and validation of the combination is scattered across several services. Cross-environment tooling must also keep working with entities that exist only in one environment.

This is the third of three changes. It adds no new shareable entity and no bulk operations; it hardens and completes the composition.

## What Changes

- **Composition view:** `GET /api/v1/test-suites/{id}/composition` returns the suite's dataset, Request Config and attached Metric Sets as compact refs (`id`, `name`, `visibility`, `version`, `valid`, dependent-suite count), so a user sees what is shared and with how many suites.
- **Composition validation:** one injectable `SuiteCompositionValidator` computes the combined validity of (dataset, Request Config, attached Metric Sets) and is the single source for suite `valid`/`validationWarnings`, the `createRun` completeness guard and the dependent-revalidation passes introduced by the two earlier changes.
- **Safe run completeness:** a run requires dataset and Request Config; zero Metric Sets is allowed (no metrics computed) and is surfaced as a warning, not a block.
- **Cross-environment tooling:** `eval-cli` keeps creating suites inline in the target environment (shared entities are not copied across environments); fetch and clone continue to work against the unchanged flat DTO.
- **Cross-cutting rules:** ArchUnit rules that a domain service never injects another domain's repository for the new entities and that lock-ordering helpers are used; a shared pattern document for "shared entity" mechanics; OpenAPI examples for the new endpoint.
- No schema change and no new configuration property. Bulk clone and bulk rebind were considered and deliberately left out: every single-suite operation already exists, so a client can loop over suites; they can return as a separate change if users need them.

Implemented vs Planned: everything is **Planned**. Non-goals: new entities, bulk operations, immutable versions, a persisted per-suite validity cache.

## Capabilities

### New Capabilities
- `suite-composition`: composition view, composition validation and run completeness rules.

### Modified Capabilities
- `test-suites`: run completeness guard (`SUITE_HAS_NO_REQUEST_CONFIG` ordering and the no-metrics warning) expressed through the composition validator.
- `eval-cli`: cross-environment clone keeps using inline creation; shared entities are not assumed to exist in the target environment.

## Impact

- **Code:** new `SuiteCompositionValidator`, `SuiteCompositionService`, controller method on `TestSuiteController`, `SuiteCompositionDto` and mapper; changes to `SuiteValidationService`, `TestSuiteService.createRun` guards and the revalidation passes of the earlier changes; `eval-cli` `CloneService` verification.
- **APIs:** one new read-only endpoint on `/api/v1/test-suites`; no change to existing ones.
- **Config:** none.
- **Dependencies:** requires both earlier changes implemented.
- **Risks:** moving validation behind one component touches several call sites; per-suite validity stays computed on read, so the validator must stay cheap.
- **Test plan:** unit tests for the validator and composition service, `SuiteCompositionFunctionalTests` nested in `PostgresFunctionalTests`, ArchUnit rules, OpenAPI examples test, CLI regression tests.
