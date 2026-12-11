## ADDED Requirements

### Requirement: Response columns owned by the Request Config
`responseColumns` (request #0) and the response columns of chained requests SHALL be owned by the Request Config bound to the suite. The flat suite-wide column union used by metric bindings SHALL be computed from the bound config by `ResponseColumnUnionResolver`. On a PUBLIC config with dependent suites, removing or renaming a response column that a dependent suite's metric definition binds with source `Response` SHALL be rejected with HTTP 409 `REQUEST_CONFIG_COLUMN_IN_USE`; adding columns or removing unbound ones SHALL succeed.
Status: **Planned**

#### Scenario: Union resolved from config
- **WHEN** a suite bound to a config with request #0 columns `answer` and a chained request column `sources`
- **THEN** the suite's response-column union SHALL be `answer` and `sources`

#### Scenario: Removing a bound column from a shared config
- **WHEN** a shared config drops `answer` and a dependent suite's metric binds `answer` from the response
- **THEN** the update SHALL be rejected with HTTP 409 `REQUEST_CONFIG_COLUMN_IN_USE`

#### Scenario: PRIVATE config edit
- **WHEN** a PRIVATE config drops a bound column
- **THEN** the update SHALL be accepted and the bound suite's metric definitions SHALL be revalidated
