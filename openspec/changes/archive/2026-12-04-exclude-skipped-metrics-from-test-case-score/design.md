## Context

Issue #342 (see proposal). `TestCaseMetricScoreAggregator` writes one `metric_scores` JSONB map per test case:
a skipped metric has **no key**; a failed metric has a key whose `avg` is `0` (explicit-null leaf counted as 0).
`OverallScoreDefinitionResolver` used to build the `Mean`/`WeightedMean` query as `divide(add(coalesce(avg(k),0)...), n)`
with a constant `n`, so an absent key added `0` and still counted. The resolver is shared by Phase 3 run-level
`overall` (and run comparison) and by `TestCaseScoreComputer` (which grafts `test_case_id IN (...)`/`GROUP BY test_case_id`).

Within one metric, multi-turn already excludes skipped rows: `avg` only sees rows where the metric fired. The gap was
*across* metrics: the denominator was the declared metric count, and the metric list comes from the run's snapshot
schemas, not from data.

The Query DSL has `count`, `coalesce`, `add`, `multiply`, `divide`, but no `CASE`/`nullif`/`least`. `count(field)`
counts non-NULL values, so within a `GROUP BY test_case_id` (or ungrouped, run-wide) it is `0` for an absent metric and
`>=1` otherwise.

## Goals / Non-Goals

**Goals:**
- `Mean`/`WeightedMean` ignore absent metrics (numerator and denominator) at **both** scopes — per-test-case score and
  run-level `overall`; failed (null) still counts as 0.
- No division-by-zero when every metric is absent (result `NULL`).

**Non-Goals:**
- `CustomFunction`, schema/API/config changes, recomputing historical scores.

## Decisions

1. **One behaviour, no policy switch.** An earlier iteration scoped the fix to the per-test-case score via an
   `AbsentMetricPolicy { COUNT_AS_ZERO, EXCLUDE }` parameter, keeping run-level at coalesce-to-0 on the grounds that a
   metric with no data anywhere signals a misconfiguration (e.g. an unresolved `WeightedMean` name). That rationale does
   not hold: unresolved names produce `UNRESOLVED_REFERENCE` warnings → `isValid=false`, and `createRun` rejects invalid
   suites. Run-level now follows the per-test-case rule and the enum, overload and constant-denominator branches are removed.
2. **Presence-based denominator using existing primitives plus one new function.**
   `present(k) = coalesce(divide(count(F_k), nullif(count(F_k), 0)), 0)` (1 if the metric has data, else 0).
   Mean: `divide(add(coalesce(avg_k,0)...), nullif(add(present_k...), 0))`.
   WeightedMean: `divide(add(multiply(w_k, coalesce(avg_k,0))...), nullif(add(multiply(w_k, present_k)...), 0))`.
   `nullif` yields `NULL` when nothing is present, so the score is `NULL` rather than a Postgres division error.
   Alternative considered: a dedicated DSL function `mean_present(...)` — rejected (resolver composition is
   deliberately not exposed as a DSL function, see class javadoc). Alternative: compute in Java after fetching
   per-metric averages — rejected (one SQL query per chunk is a spec requirement).
3. **New DSL function `nullif(a, b)`** in `BuiltInQueryFunctions`, same shape as `coalesceFunction` (exactly two args,
   cast to `BigDecimal`, `DSL.nullif`), registered as a `QueryFunction` bean and documented in the function catalog.
4. **NULL handling**: `TestCaseScoreComputer` already maps a `NULL` aggregate to a `null` score. At run level
   `MetricScoreComputationExecutor.computeOverall` already omits the `overall` result when the value is `null`.
5. **No new beans/layers**: changes stay in `query.service.metricscore` and `query.service.translate.function`;
   no transaction-boundary, DB, or API changes.

## Risks / Trade-offs

- [Run-level `overall` is a mean of per-metric run averages, so a metric present for only some test cases weighs as much
  as one present everywhere] → pre-existing; unchanged by this change.
- [Query gets longer (extra `count` terms)] → still one query per chunk/run; terms are cheap aggregates over the same
  `test_case_metric_scores` rows.
- [Existing stored scores unchanged] → only new computations are affected; no migration.
- [Run comparison picks up the new run-level rule] → intended; it resolves `overall` through the same resolver.
- [`nullif` is now user-reachable via the DSL] → generic, side-effect-free, covered by unit test.

## Migration Plan

None (no schema/config). Rollback = revert the commit.
