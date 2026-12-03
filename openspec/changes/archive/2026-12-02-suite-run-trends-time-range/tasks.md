## 1. Data layer

- [x] 1.1 Add record `RunCreatedRange(Long fromMs, Long toMs)` with `none()` and `isUnbounded()` in `data.db.analytics.model`; done: compiles, unit test covers bounded/unbounded
- [x] 1.2 Add the range argument to `RunPassCountRepository.findLatestPage`; in `PostgresRunPassCountRepository.findLatestPage` wrap the `suites` source (`allSuites()` / `unnestedSuites()`) with an `EXISTS` on `run_pass_counts` (`test_suite_id` match, `run_created_at_ms >= from` / `< to` per given bound, `RunDeletionFilter.notDeleted`); unbounded range keeps the current SQL; done: `latestRunsLateral`, ordering, window total and `totalOf` read the filtered source; `findLatestRanked` unchanged
- [x] 1.3 Extend the repository tests (skip-scan path with `suiteIds == null` and explicit ids path): suite with run in range listed, without excluded, inclusive `from` / exclusive `to`, tombstoned run does not qualify, total counts only qualifying suites; done: tests pass

## 2. Service

- [x] 2.1 Thread the range through `RunPassCountService.getLatestPage` and `SuiteRunTrendService.getTrends` / `getTrendsPage` / `readAnalytics` (nullable `Long from, Long to`, wrapped into `RunCreatedRange`); trends read (`getLatestRecordedRuns`) stays unrestricted; done: callers compile
- [x] 2.2 In `SuiteRunTrendService.getTrends`, reject `from >= to` (both given) with `IllegalArgumentException` before any query (mapped to 400 by `DefaultExceptionHandler`); done: no meta/analytics call on invalid range
- [x] 2.3 Update `SuiteRunTrendServiceTest` for the new `getLatestPage` signature and add cases: range passed to the repository, trends read unrestricted, `from >= to` throws; update `RunPassCountFunctionalTests` and `RunDeletionFunctionalTests` for the new repository/service signature; done: tests pass

## 3. Web layer and OpenAPI

- [x] 3.1 Add optional `Long from` / `Long to` `@RequestParam`s with `@PositiveOrZero` and `@Parameter` descriptions (epoch ms, `from` inclusive, `to` exclusive, run creation time) to `SuiteRunTrendController.getRunTrends`; done: negative value yields 400
- [x] 3.2 Update the `@Operation` description (eligibility-only semantics, creation-time basis, 400 on invalid range) and the `@ApiResponse` 400 text; check whether `OpenApiQueryParamCustomizer` needs an entry (it covers `filter`/`sort`/`page`/`size`/`cursor` only); done: `/v3/api-docs` shows `from`/`to` with descriptions, existing examples still attached
- [x] 3.3 Add a controller test for parameter binding, open-ended bounds, 400 on a non-numeric bound and on `from >= to` (service rejection); negative values are enforced by `@PositiveOrZero` method validation, which standalone MockMvc does not apply, so they are asserted in the functional test (4.2); done: tests pass

## 4. Functional tests

- [x] 4.1 In `SuiteRunTrendFunctionalTests` add range scenarios from the spec: full 10-run trend of a suite with one run in range, suite without run in range excluded, ranking ignores the range, totals/paging count only qualifying suites; use `AnalyticsTestDataHelper` / `MetaTestDataHelper`, no raw SQL; done: tests pass
- [x] 4.2 Add functional scenarios: `from` inclusive / `to` exclusive boundaries, open-ended `from` only and `to` only, deleted in-range run does not qualify, range combined with `filter`, no range unchanged, empty result, invalid range 400; done: run `./gradlew test --tests "com.epam.aidial.evaluation.functional.PostgresFunctionalTests\$SuiteRunTrendTests"` and it passes

## 5. Docs, specs and quality

- [x] 5.1 Update `openspec/specs/suite-run-trends/spec.md` with the new "Run activity range" requirement (sync the delta; status Implemented, add implementation notes); done: spec matches the code
- [x] 5.2 Add a short note on the creation-time range (eligibility only, `EXISTS` on the suites source) to `docs/patterns/run-pass-counts.md`; done: note present
- [x] 5.3 Run `./gradlew spotlessApply checkstyleMain checkstyleTest` and the new/changed unit tests; done: no formatting or checkstyle findings, tests pass
