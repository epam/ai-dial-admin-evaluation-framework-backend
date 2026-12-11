## ADDED Requirements

### Requirement: Snapshot built from the resolved Request Config
The run snapshot SHALL be built from the suite's effective request configuration (suite target plus bound Request Config). The snapshot SHALL keep inlining `requestTemplate`, `inputBindings`, `responseColumns`, `additionalRequests`, `requestName`, `endpointRef` and the MCP `argumentTemplate`, so a run never reads the Request Config after dispatch. `snapshotVersion` SHALL remain `"2"`. The snapshot SHALL additionally carry an optional `requestConfigRef {id, version, name}` identifying the config as it was at snapshot time; readers that do not know the field SHALL ignore it. A legacy run with a `NULL` snapshot SHALL still get a transient snapshot synthesized from the live effective configuration.
Status: **Planned**

#### Scenario: Later edit does not affect an existing run
- **WHEN** a shared config is edited after a run's snapshot was written
- **THEN** that run's snapshot and execution SHALL be unchanged and a new run SHALL snapshot the edited config

#### Scenario: Snapshot records the config reference
- **WHEN** a run starts on a suite bound to a config named `RAG request` at version 3
- **THEN** the snapshot's `requestConfigRef` SHALL contain that id, `3` and `RAG request`

#### Scenario: Older snapshot readers
- **WHEN** a snapshot with `requestConfigRef` is read by code that predates the field
- **THEN** it SHALL deserialize without error
