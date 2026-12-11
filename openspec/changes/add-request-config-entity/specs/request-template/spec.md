## ADDED Requirements

### Requirement: Request template owned by the Request Config
The request template (`requestTemplate`), `endpointRef`, `argumentTemplate` and `inputBindings` SHALL be owned by the Request Config bound to the suite. Template structure validation (body kinds, variables, limits) SHALL run when the config is written. Binding of template variables to dataset fields SHALL be validated in the context of each suite that uses the config: at attach time (HTTP 400 `VALIDATION_ERROR` when a binding references a missing dataset field) and again during dependent revalidation, where failures are recorded as suite validation warnings. The `endpointRef` SHALL be resolved against the suite's target when the config is bound.
Status: **Planned**

#### Scenario: Binding references a missing dataset field on attach
- **WHEN** a client attaches a config whose input binding references a field absent from the suite's dataset schema
- **THEN** the system SHALL respond with HTTP 400 `VALIDATION_ERROR`

#### Scenario: Dataset change surfaces as suite warning
- **WHEN** a dataset field referenced by a shared config's binding is removed from a dataset used by one dependent suite
- **THEN** that suite SHALL carry a validation warning and the config SHALL be unchanged

#### Scenario: Template validated on config write
- **WHEN** a client writes a config with a malformed multipart body definition
- **THEN** the system SHALL respond with HTTP 400 `VALIDATION_ERROR`
