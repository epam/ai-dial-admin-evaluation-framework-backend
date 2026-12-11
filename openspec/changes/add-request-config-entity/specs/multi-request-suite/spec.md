## ADDED Requirements

### Requirement: Request chain owned by the Request Config
The request chain (`additionalRequests`, `requestName` for request #0) SHALL be owned by the Request Config bound to the suite, together with the request #0 fields. The limits (at most 10 requests, at most 50 response columns in total) and the flat column-name uniqueness across the chain SHALL be enforced when the config is written. The call target SHALL remain suite-level: all requests in a chain execute against the suite's single target. Execution semantics (sequential, fail-fast, `request_index`, `request` namespace in a metric `condition`) SHALL be unchanged.
Status: **Planned**

#### Scenario: Chain limit enforced on the config
- **WHEN** a client writes a config with 11 requests in total
- **THEN** the system SHALL respond with HTTP 400 `VALIDATION_ERROR`

#### Scenario: Chain runs against the suite target
- **WHEN** two suites with different deployments share one config with a three-request chain
- **THEN** each suite SHALL execute the same chain against its own deployment

#### Scenario: Request name available to conditions
- **WHEN** a metric `condition` reads `request.name`
- **THEN** the value SHALL come from the bound config's request name
