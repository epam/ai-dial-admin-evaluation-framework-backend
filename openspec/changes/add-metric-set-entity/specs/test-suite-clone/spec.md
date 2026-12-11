## ADDED Requirements

### Requirement: Metric Set handling in suite clone
`POST /api/v1/test-suites/{id}/clone` SHALL clone each PRIVATE attached set (fresh set and metric ids, `@ef/suites/{old}/` references rewritten to the clone suite) and attach the copies to the clone, and SHALL attach PUBLIC sets by reference. `TestSuiteCloneRequestDto.metricSetIds`, when present, SHALL replace the PUBLIC sets attached to the clone (as `datasetId` replaces a shared dataset); the source's PRIVATE set SHALL still be copied, and the list SHALL NOT include a PRIVATE set (HTTP 409 `PRIVATE_METRIC_SET_ALREADY_ATTACHED`). Collisions across the resulting sets SHALL yield HTTP 409 `METRIC_NAME_COLLISION`. Metric revalidation SHALL run for the clone in its own dataset and request-config context when `datasetId`, `responseColumns`, the bound Request Config or the attached sets differ from the source.
Status: **Planned**

#### Scenario: PUBLIC set shared by the clone
- **WHEN** a suite with an attached PUBLIC set is cloned
- **THEN** the clone SHALL be attached to the same set

#### Scenario: PRIVATE set copied
- **WHEN** a suite with a PRIVATE set is cloned
- **THEN** the clone SHALL have a new PRIVATE set with identical metrics and the source's set SHALL be unchanged

#### Scenario: metricSetIds override
- **WHEN** a clone request lists a different PUBLIC set
- **THEN** the clone's PUBLIC sets SHALL be exactly the listed ones and a copy of the source's PRIVATE set SHALL still be attached
