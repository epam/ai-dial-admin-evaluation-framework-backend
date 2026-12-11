## ADDED Requirements

### Requirement: Metric binding validation reads the bound Request Config
Validation of metric-definition bindings with source `Response` SHALL resolve column names from the response-column union of the suite's bound Request Config. When the config changes, revalidation of the metric definitions of every dependent suite SHALL run as part of the dependent revalidation pass. A suite without a Request Config SHALL have an empty response-column union, so `Response`-sourced bindings SHALL be reported as unresolved warnings.
Status: **Planned**

#### Scenario: Response binding resolves against the config
- **WHEN** a metric binds `answer` from the response and the bound config declares a column `answer`
- **THEN** the binding SHALL be valid

#### Scenario: Config change invalidates a binding
- **WHEN** a PRIVATE config drops column `answer` that a metric binds
- **THEN** the metric definition SHALL be revalidated and flagged invalid with a warning naming `answer`

#### Scenario: Suite without config
- **WHEN** a suite has no Request Config and a metric binds a response column
- **THEN** the binding SHALL be reported as unresolved
