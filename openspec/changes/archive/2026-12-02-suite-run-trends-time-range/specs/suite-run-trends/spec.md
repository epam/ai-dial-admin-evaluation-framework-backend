## ADDED Requirements

### Requirement: Run activity range
The endpoint SHALL accept the optional query parameters `from` (inclusive) and `to` (exclusive), each an epoch-millisecond timestamp. When at least one is given, a suite SHALL be listed only if it matches the `filter` (when given) AND has at least one recorded completed run, not deleted, whose creation timestamp (`createdAt`) satisfies `createdAt >= from` (when `from` is given) and `createdAt < to` (when `to` is given). The range SHALL affect suite eligibility only: a listed suite's `runs` SHALL still hold its latest completed runs (at most 10) whether or not they fall in the range, and `latestPassRate`, `previousPassRate`, `delta` and the sort order SHALL be computed from the suite's complete recorded history, exactly as without a range. Suites that do not qualify SHALL NOT be listed and SHALL NOT be counted in the total or the paging flags. Each run SHALL still be read at its latest computation, and qualification SHALL use the run's creation time, which is identical across all of its computations. Deleted runs SHALL NOT qualify a suite. When neither parameter is given the response SHALL be identical to the response without the parameters. A negative or non-integer `from` or `to`, or both given with `from` greater than or equal to `to`, SHALL be rejected with HTTP 400. The OpenAPI description of the endpoint and of both parameters SHALL state the creation-time basis and the eligibility-only semantics.
Status: **Implemented**

#### Scenario: Suite with a run in range is listed with its full trend
- **WHEN** a suite has 12 completed runs, only the newest created within `[from, to)`
- **THEN** the suite is listed with its 10 newest runs (including those outside the range), and `latestPassRate`, `previousPassRate` and `delta` are those of its newest two runs

#### Scenario: Suite without a run in range is excluded
- **WHEN** a suite matches the filter but none of its completed runs was created within `[from, to)`
- **THEN** it has no item and is not counted in `totalElements`

#### Scenario: Ranking ignores the range
- **WHEN** two suites both have a run in range and their latest runs have pass rates 0.9 and 0.2, the latter's latest run created before `from`
- **THEN** the suite with 0.2 is listed first

#### Scenario: Total and paging count only qualifying suites
- **WHEN** five suites match the filter, three have a run in range and the page size is 2
- **THEN** `totalElements` is 3 on every page, page 0 holds two suites and page 1 holds one

#### Scenario: Bounds are inclusive from and exclusive to
- **WHEN** a suite's only run was created exactly at `from`, and another suite's only run exactly at `to`
- **THEN** the first suite is listed and the second is not

#### Scenario: Open-ended range
- **WHEN** only `from` is given
- **THEN** suites with a run created at or after `from` are listed; when only `to` is given, suites with a run created before `to` are listed

#### Scenario: Deleted run does not qualify
- **WHEN** a suite's only run in range is deleted and it has older runs outside the range
- **THEN** the suite is not listed

#### Scenario: Range combined with the suite filter
- **WHEN** the request filters `suiteType eq "MCP_TOOL"` and gives a range, and a deployment suite also has a run in range
- **THEN** only MCP suites with a run in range are listed and counted

#### Scenario: No range given
- **WHEN** neither `from` nor `to` is given
- **THEN** the response is the same as before this requirement, listing every suite with a recorded completed run

#### Scenario: Range matches no suite
- **WHEN** no suite has a run in range
- **THEN** the response is HTTP 200 with an empty page and a total of 0

#### Scenario: Invalid range
- **WHEN** `from` or `to` is negative or not an integer, or `from` is greater than or equal to `to`
- **THEN** the response is HTTP 400

## MODIFIED Requirements

### Requirement: OpenAPI documentation
The endpoint SHALL be documented with minimal and full `200` response examples under `src/main/resources/openapi/examples/` named for the registered path, its `page`, `size` and `filter` parameters SHALL carry the generated query-parameter descriptions, and its `from` and `to` parameters SHALL carry descriptions stating epoch milliseconds, inclusive/exclusive bounds and the run creation-time basis. The examples SHALL appear in `/v3/api-docs`.
Status: **Implemented**

#### Scenario: Examples appear in the API docs
- **WHEN** `/v3/api-docs` is requested
- **THEN** the operation `GET /api/v1/analytics/test-suites/run-trends` carries the `200` response examples and described `page`, `size`, `filter`, `from` and `to` parameters
