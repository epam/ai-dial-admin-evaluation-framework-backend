## ADDED Requirements

### Requirement: Suite references a Request Config
A suite SHALL reference at most one Request Config through the nullable `requestConfigId` (`test_suites.request_config_id`, `ON DELETE RESTRICT`). The suite SHALL keep the call target (`suiteType`, `deploymentRef`, `routesRef`, `mcpDeploymentRef`, `toolRef`), `testCaseFilter` and the overall-score settings. `TestSuiteResponseDto` SHALL continue to return the request-side fields (`endpointRef`, `requestTemplate`, `inputBindings`, `responseColumns`, `additionalRequests`, `requestName`, `argumentTemplate`) resolved from the bound config and SHALL additionally return `requestConfigId`. These request-side fields are owned by the Request Config; any earlier statement that they are columns of the suite is superseded by this requirement.
Status: **Planned**

#### Scenario: Response is flat and resolved
- **WHEN** a client reads a suite bound to a Request Config
- **THEN** the response SHALL contain the config's request-side field values at the top level and the config's id as `requestConfigId`

#### Scenario: Unbound suite
- **WHEN** a suite has no Request Config
- **THEN** `requestConfigId` SHALL be `null` and the request-side fields SHALL be absent

### Requirement: Suite write rules for Request Config
`TestSuiteRequestDto` SHALL accept `requestConfigId` or inline request-side fields. The system SHALL apply these rules:

| Request | Result |
|---|---|
| `requestConfigId` only | attach that config after type, PRIVATE-binding and context validation |
| `requestConfigId` plus any inline request field | HTTP 400 `REQUEST_CONFIG_INLINE_CONFLICT` |
| inline fields, suite has no config | create a PRIVATE config from them and bind it in the same transaction |
| inline fields, suite bound to a PRIVATE config | update that config and bump its `version` |
| inline fields, suite bound to a PUBLIC config | update that shared config in place and revalidate every suite bound to it; HTTP 409 `REQUEST_CONFIG_COLUMN_IN_USE` when the edit removes a response column that a dependent suite's metric binds |
| `requestConfigId` replaces a bound PRIVATE config | HTTP 409 `PRIVATE_REQUEST_CONFIG_REBIND_FORBIDDEN` |
| `requestConfigId` of an unknown config | HTTP 404 `NOT_FOUND` |

Inline validation SHALL be identical to the validation applied to suites before this change, evaluated on the effective request configuration.
Status: **Planned**

#### Scenario: Create suite with inline fields
- **WHEN** a client creates a suite with inline request fields and no `requestConfigId`
- **THEN** the system SHALL create the suite and a bound PRIVATE config containing those fields in one transaction

#### Scenario: Attach shared config
- **WHEN** a client creates a suite with a PUBLIC `requestConfigId` and no inline request fields
- **THEN** the suite SHALL reference that config and the config SHALL be unchanged

#### Scenario: Inline edit of a shared config changes it for all suites
- **WHEN** a client updates `requestTemplate` inline on a suite bound to a PUBLIC config used by three suites
- **THEN** the shared config SHALL be updated in place, its `version` SHALL be bumped, no copy SHALL be created, all three suites SHALL use the new content after revalidation, and the response SHALL carry `requestConfigDependentCount = 2`

#### Scenario: Shared config edited through its own endpoint
- **WHEN** a client updates a PUBLIC config through `PUT /api/v1/request-configs/{id}`
- **THEN** every suite bound to it SHALL use the new content after revalidation

#### Scenario: Inline edit blocked by the column guard
- **WHEN** an inline edit on a suite bound to a PUBLIC config removes a response column that another bound suite's metric binds
- **THEN** the system SHALL respond with HTTP 409 `REQUEST_CONFIG_COLUMN_IN_USE` and change nothing

#### Scenario: Edit after making the config PRIVATE
- **WHEN** a PUBLIC config used by exactly one suite is switched to PRIVATE and the client then updates `requestTemplate` inline on that suite
- **THEN** the update SHALL succeed and affect only that suite

#### Scenario: Edit after detach
- **WHEN** a client detaches a suite from a PUBLIC config and then updates `requestTemplate` inline
- **THEN** only the suite's new PRIVATE config SHALL change and the PUBLIC config and its other suites SHALL be unchanged

#### Scenario: Create with only name and target
- **WHEN** a client creates a suite with `name` and the type-specific target fields and no request fields and no `requestConfigId`
- **THEN** the suite SHALL be created with `requestConfigId = null` and no Request Config SHALL be created

#### Scenario: Both id and inline fields
- **WHEN** a request carries `requestConfigId` and `requestTemplate`
- **THEN** the system SHALL respond with HTTP 400 `REQUEST_CONFIG_INLINE_CONFLICT`

### Requirement: Suite lifecycle with a Request Config
Deleting a suite SHALL delete a bound PRIVATE Request Config in the same transaction and SHALL leave a bound PUBLIC config untouched. A run on a suite without a Request Config SHALL be rejected with HTTP 409 `SUITE_HAS_NO_REQUEST_CONFIG`; this guard SHALL be evaluated among the ordered `createRun` guards after the dataset-binding guard.
Status: **Planned**

#### Scenario: Delete suite with PRIVATE config
- **WHEN** a suite bound to a PRIVATE config is deleted
- **THEN** both the suite and the config SHALL be gone after the transaction

#### Scenario: Delete suite with PUBLIC config
- **WHEN** a suite bound to a PUBLIC config is deleted
- **THEN** the config SHALL remain and its dependents list SHALL no longer include the suite

#### Scenario: Run without config
- **WHEN** a client creates a run for a suite with `requestConfigId = null`
- **THEN** the system SHALL respond with HTTP 409 `SUITE_HAS_NO_REQUEST_CONFIG`
