## 1. Composition validator and guards

- [ ] 1.1 Implement `SuiteCompositionValidator` (`service.domain`, injectable) composing request-context, metric-context and score-reference validation; returns `valid`, `warnings`, `runnable`, `blockingReasons`; unit tests per rule including `NO_METRICS_ATTACHED`.
- [ ] 1.2 Route `SuiteValidationService.validateSuite`, suite create/update/attach, and the dependent-revalidation passes from the two earlier changes through the validator; remove duplicated checks.
- [ ] 1.3 Reorder `createRun` guards (dataset, Request Config, composition, zero runnable cases, existing guards) and add tests for the order and the no-metrics case.

## 2. Composition view

- [ ] 2.1 Add `SuiteCompositionDto` and `SuiteCompositionService` using `DatasetQueryService`, `RequestConfigQueryService`, `MetricSetQueryService` (dependent counts via their dependents queries).
- [ ] 2.2 Add `GET /api/v1/test-suites/{id}/composition` with OpenAPI annotations, `@Schema` examples and example files.

## 3. Tooling, guardrails and tests

- [ ] 3.1 Verify `eval-cli` clone/fetch against shared entities; add regression tests for the inline-creation behavior; run `./gradlew :eval-cli:test`.
- [ ] 3.2 Add ArchUnit rules: no cross-domain repository injection for `RequestConfig`, `MetricSet`, `Dataset`; lock-acquisition helper used by revalidation passes.
- [ ] 3.3 Functional tests `SuiteCompositionFunctionalTests` nested in `PostgresFunctionalTests` (composition view with all three components, unbound components, shared dependent counts, run guard order, no-metrics warning).
- [ ] 3.4 Run `./gradlew spotlessApply checkstyleMain checkstyleTest`, new unit tests and targeted functional suites; a task is complete only after execution.

## 4. Documentation and specs

- [ ] 4.1 Add `docs/patterns/shared-entities.md` (common mechanics and lock order) and a row in the AGENTS.md Unique Patterns table; update `docs/key-packages.md`.
- [ ] 4.2 Sync delta specs into `openspec/specs/` (new `suite-composition` folder, additions to `test-suites` and `eval-cli`) and update `openspec/specs/README.md` per the Spec Index Maintenance Policy.
- [ ] 4.3 Update AGENTS.md per AGENTS.md Maintenance guidelines (done: shared-entity pattern reflected).
