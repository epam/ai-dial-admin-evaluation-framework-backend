## ADDED Requirements

### Requirement: Suite composition view
`GET /api/v1/test-suites/{id}/composition` SHALL return the suite's dataset, Request Config and attached Metric Sets as references, each with `id`, `name`, `visibility`, `version`, `valid` and `dependentSuiteCount`. A component the suite does not have SHALL be `null` (dataset, Request Config) or an empty list (Metric Sets). The endpoint SHALL be read-only and SHALL NOT return component payloads.
Status: **Planned**

#### Scenario: Fully composed suite
- **WHEN** a client requests the composition of a suite with a dataset, a Request Config and two Metric Sets
- **THEN** the response SHALL contain the three kinds of references with their `dependentSuiteCount`

#### Scenario: Unbound components
- **WHEN** the suite has no Request Config and no Metric Sets
- **THEN** `requestConfig` SHALL be `null` and `metricSets` SHALL be `[]`

#### Scenario: Unknown suite
- **WHEN** the suite id is unknown
- **THEN** the system SHALL respond with HTTP 404 `NOT_FOUND`

### Requirement: Combined composition validation
The system SHALL compute suite validity and warnings through a single composition validator that evaluates the suite's target, dataset schema, bound Request Config and attached Metric Sets together. Suite create, update, attach, dependent revalidation and run creation SHALL use it. A suite SHALL be runnable only with a bound dataset, a bound Request Config of a compatible type and at least one runnable test case. A suite with no attached Metric Sets or no runnable metrics SHALL remain runnable and SHALL carry the warning `NO_METRICS_ATTACHED`.
Status: **Planned**

#### Scenario: Incompatible combination
- **WHEN** a metric binds a response column that the bound Request Config does not declare
- **THEN** the suite SHALL carry an unresolved-binding warning and the metric SHALL not run

#### Scenario: No metrics
- **WHEN** a suite has a dataset and a Request Config but no Metric Sets
- **THEN** a run SHALL be accepted and the suite SHALL carry `NO_METRICS_ATTACHED`

#### Scenario: Missing Request Config
- **WHEN** a run is requested for a suite without a Request Config
- **THEN** the system SHALL respond with HTTP 409 `SUITE_HAS_NO_REQUEST_CONFIG`
