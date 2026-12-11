## ADDED Requirements

### Requirement: CLI clone creates inline entities in the target environment
The CLI clone command SHALL create the target suite using inline request fields and inline metric definitions, so the target environment creates PRIVATE Request Config and Metric Set entities. The CLI SHALL NOT assume that PUBLIC Request Configs or Metric Sets of the source environment exist in the target environment, and SHALL continue to read suites through the flat `TestSuiteResponseDto` and the suite-scoped metric-definition endpoints.
Status: **Planned**

#### Scenario: Source suite bound to a PUBLIC Request Config
- **WHEN** the CLI clones a suite whose Request Config is PUBLIC in the source environment
- **THEN** the target suite SHALL be bound to a new PRIVATE Request Config with the same content

#### Scenario: Source suite with attached Metric Sets
- **WHEN** the CLI clones a suite with two attached Metric Sets
- **THEN** the target suite SHALL have the union of their metrics in its own PRIVATE Metric Set

#### Scenario: Fetch still works
- **WHEN** the CLI fetches a suite bound to shared entities
- **THEN** it SHALL obtain the execution configuration from the flat DTO without calling the new entity endpoints
