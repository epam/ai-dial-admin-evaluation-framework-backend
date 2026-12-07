## Why

The suite run-trends API lists every suite that has a recorded completed run, filtered only by current suite attributes. Users (System Health dashboard) cannot narrow the list to suites with recent run activity, e.g. "suites that ran in the last hour", without losing the trend context of those suites.

## What Changes

- `GET /api/v1/analytics/test-suites/run-trends` accepts two optional query parameters, `from` (inclusive) and `to` (exclusive), as epoch milliseconds (API timestamp convention). Either may be given alone (open-ended range).
- A suite qualifies only if it matches `filter` AND has at least one non-deleted recorded completed run whose **creation time** (`run_pass_counts.run_created_at_ms`) is within `[from, to)`. Each run is considered at its latest computation (a run's computations share one creation time, so a run qualifies once).
- The range affects suite **eligibility only**. A qualifying suite still shows its latest 10 recorded runs regardless of the range; `latestPassRate`, `previousPassRate`, `delta` and the worst-first ordering stay based on the unrestricted history.
- Suites without a qualifying run are excluded from items, `totalElements` and paging flags.
- Negative or non-integer `from`/`to`, or both present with `from >= to`, are rejected with HTTP 400.
- Omitting both parameters keeps current behavior exactly (unchanged).
- Not breaking: purely additive, optional parameters.

### Goals / Non-goals
- Goal: eligibility range on run creation time; no change to trend, rate or ranking semantics.
- Non-goal: filtering by run start/completion time (not stored in `run_pass_counts`; would need a column, migration and backfill), relative-window params (`lastMinutes`), or restricting the 10 trend runs to the range.

### Risks
- Extra `EXISTS` probe per candidate suite: served by the existing index `idx_run_pass_counts_suite_run_created (test_suite_id, run_created_at_ms DESC)`; for the all-suites path it is applied on top of the skip-scan suite list.
- Runs not yet recorded (reconciliation lag, ~1 min after completion) do not qualify, consistent with the other run-pass-count reads.

### Rollout / DB / config
- No Flyway migration, no new configuration property (`docs/configuration.md` unchanged), no new packages or major classes (a small range value type may be added in `data.db.analytics.model`).

## Capabilities

### New Capabilities
<!-- None -->

### Modified Capabilities
- `suite-run-trends`: ADDED requirement "Run activity range" for the optional `from`/`to` range (eligibility only, creation-time basis, 400 on invalid range); its scenarios also cover the interaction of the range with trends, ordering, paging totals and the suite filter, so the existing "Run-trends endpoint", "Sorting and paging" and "Suite filter" requirements are not modified. MODIFIED requirement "OpenAPI documentation" now also requires `from`/`to` descriptions.

## Impact

- Code: `SuiteRunTrendController` (params, validation, docs), `SuiteRunTrendService`, `RunPassCountService.getLatestPage`, `RunPassCountRepository` / `PostgresRunPassCountRepository.findLatestPage` (EXISTS condition on the suites source; `findLatestRanked` untouched).
- API: additive query params on one endpoint; OpenAPI parameter descriptions/examples updated.
- Docs/specs: `openspec/specs/suite-run-trends/spec.md`, `docs/patterns/run-pass-counts.md` note.
- Tests: `RunCreatedRangeTest`, `SuiteRunTrendServiceTest`, `SuiteRunTrendControllerTest`, `RunPassCountFunctionalTests` and `RunDeletionFunctionalTests` (repository signature and range cases), `SuiteRunTrendFunctionalTests` (range, boundaries, deleted run, filter combination, 400s, `/v3/api-docs`).

## Test plan

- Unit: range value type; service passes the range to the repository, leaves the trends read unrestricted and rejects `from >= to` before any query; controller binding and 400s.
- Repository/functional: skip-scan and explicit-ids paths, inclusive/exclusive bounds, open-ended ranges, tombstoned run, totals and paging, filter combination, empty result, `/v3/api-docs` descriptions.
