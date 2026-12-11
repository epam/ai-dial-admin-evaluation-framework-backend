## ADDED Requirements

### Requirement: Run completeness expressed through the composition validator
Run creation SHALL evaluate its guards in this order: dataset bound (`SUITE_HAS_NO_DATASET`), Request Config bound (`SUITE_HAS_NO_REQUEST_CONFIG`), composition runnable per the composition validator, zero runnable test cases (`INVALID_OPERATION`), then the existing guards. A suite without Metric Sets SHALL pass the composition guard and carry the warning `NO_METRICS_ATTACHED`.
Status: **Planned**

#### Scenario: Guard order
- **WHEN** a suite has neither a dataset nor a Request Config
- **THEN** run creation SHALL fail with `SUITE_HAS_NO_DATASET`

#### Scenario: No metrics does not block
- **WHEN** a suite has a dataset, a Request Config and no Metric Sets
- **THEN** run creation SHALL succeed
