## Context

`SuiteRunTrendService.getTrends` resolves an optional suite `filter` in meta (`TestSuiteService.findIds`), then in one read-only analytics transaction reads the ranked page (`RunPassCountService.getLatestPage` → `PostgresRunPassCountRepository.findLatestPage`) and the trends of the page's suites (`getLatestRecordedRuns` → `findLatestRanked`), then bulk-reads suites from meta. `findLatestPage` builds a `suites` source (`allSuites()` recursive skip scan, or `unnestedSuites(ids)`), laterally joins each suite's single latest non-deleted run, orders worst-first and derives the total from a window `count(*) over ()`. Only `run_pass_counts.run_created_at_ms` records time; index `idx_run_pass_counts_suite_run_created (test_suite_id, run_created_at_ms DESC)` exists. See the proposal for motivation.

## Goals / Non-Goals

**Goals:**
- Optional `from`/`to` epoch-ms range on run creation time that restricts which suites are eligible, nothing else.
- Total and paging flags count only eligible suites, with no extra queries on the common path.
- No behavior or performance change when the range is omitted.

**Non-Goals:**
- Start/completion-time basis, relative windows, restricting trend runs to the range, new columns/migrations/config.

## Decisions

1. **Apply the range as an eligibility predicate on the `suites` source inside `findLatestPage` only.**
   The source (`allSuites()` / `unnestedSuites()`) is wrapped as a derived table filtered by `EXISTS (SELECT 1 FROM run_pass_counts r WHERE r.test_suite_id = s.test_suite_id AND r.run_created_at_ms >= :from AND r.run_created_at_ms < :to AND notDeleted(r.test_suite_run_id))` (each bound added only when given). The lateral latest-run join, ordering, window total and the empty-page `totalOf` count all read the same filtered source, so total/pagination stay consistent automatically. `findLatestRanked` is not touched, so the 10-run trend, `latestPassRate`/`previousPassRate`/`delta` and ordering remain over unrestricted history.
   *Alternatives:* (a) add the range to `latestRunsLateral` — rejected, it would change which run is "latest" and thus rates/ranking; (b) filter suites in Java after the page — rejected, breaks totals and paging; (c) pre-resolve qualifying suite ids in a separate query and pass them as `suiteIds` — rejected, an extra round trip and a large id array when no meta filter narrows the set.
   The `EXISTS` is index-assisted (suite + created range). Any computation row of a run counts: all computations of one run share `run_created_at_ms`, and `RunDeletionFilter.notDeleted` is reused so tombstoned runs never qualify.

2. **Value type `RunCreatedRange(Long fromMs, Long toMs)`** (record in `data.db.analytics.model`, nullable bounds, `none()` factory, `isUnbounded()`), passed `web → service → repository` as plain `Long`s at the `web` boundary and wrapped in the service. Keeps the `findLatestPage` signature from growing two loose `Long`s and lets the repository short-circuit when unbounded. `web` passes primitives/`Long`, never data-layer types (consistent with the layering rule).

3. **Validation split.** Per-parameter bounds via `@PositiveOrZero` on `from`/`to` in `SuiteRunTrendController` (controller is `@Validated`; handled by the existing `ConstraintViolationException` / `HandlerMethodValidationException` handlers → 400). The cross-field rule (`from < to` when both given) is checked in `SuiteRunTrendService.getTrends` before any query and throws `IllegalArgumentException`, which `DefaultExceptionHandler` already maps to 400 `VALIDATION_ERROR`. No new exception type or handler.
   *Alternative:* a custom class-level validator — rejected as overkill for one endpoint.

4. **Transactions and datasources unchanged.** Meta filter resolution still precedes the single read-only analytics transaction; the range is purely an analytics-side predicate, so no meta query enters the analytics transaction.

5. **Short-circuits.** Empty meta-filter result still returns `Page.empty` before analytics. Unbounded range takes the exact current SQL path (no wrapper, no `EXISTS`).

## Risks / Trade-offs

- [Extra `EXISTS` probe per candidate suite on the all-suites path] → index-backed range probe; skip-scan list already yields one row per suite, so cost is one index probe each; covered by a functional test, no new index.
- [Runs not yet recorded by reconciliation do not qualify] → same lag as every run-pass-count read; documented in the endpoint description.
- [A suite can qualify via an old computation row of a recomputed run] → harmless, creation time is identical across a run's computations.
- [Open-ended ranges allowed] → intentional (`from` only = "since"), covered by scenarios.

## Migration Plan

No schema or config change; deploy normally. Rollback = redeploy the previous version (parameters are additive and optional; unknown params are ignored by older versions).

## Open Questions

None. Time basis (creation) and parameter shape (`from`/`to` epoch ms) were settled with the requester.
