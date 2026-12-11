## ADDED Requirements

### Requirement: Request Config handling in suite clone
`POST /api/v1/test-suites/{id}/clone` SHALL treat the Request Config like the dataset. A PUBLIC config SHALL be shared by reference. A PRIVATE config SHALL be cloned (fresh id, config-scoped files copied and references rewritten) and bound to the clone. An explicit `requestConfigId` in `TestSuiteCloneRequestDto` SHALL rebind the clone to that config; for a PRIVATE source this SHALL be rejected with HTTP 409 `PRIVATE_REQUEST_CONFIG_REBIND_FORBIDDEN`. Existing inline overrides (`endpointRef`, `requestTemplate`, `inputBindings`, `responseColumns`, MCP fields) SHALL keep working: applied to a PUBLIC source they SHALL create a PRIVATE derived config with the overrides instead of sharing; combining `requestConfigId` with inline overrides SHALL be HTTP 400 `REQUEST_CONFIG_INLINE_CONFLICT`. Metric-definition revalidation SHALL run when `datasetId`, `responseColumns` or the bound config differs from the source.
Status: **Planned**

#### Scenario: Clone shares a PUBLIC config
- **WHEN** a suite bound to a PUBLIC config is cloned without request overrides
- **THEN** the clone's `requestConfigId` SHALL equal the source's

#### Scenario: Clone copies a PRIVATE config
- **WHEN** a suite bound to a PRIVATE config is cloned
- **THEN** the clone SHALL be bound to a new PRIVATE config with identical content and the source's config SHALL be unchanged

#### Scenario: Rebind with requestConfigId
- **WHEN** a PUBLIC-source clone request carries a PUBLIC `requestConfigId`
- **THEN** the clone SHALL be bound to that config

#### Scenario: Rebind forbidden for PRIVATE source
- **WHEN** a PRIVATE-source clone request carries `requestConfigId`
- **THEN** the system SHALL respond with HTTP 409 `PRIVATE_REQUEST_CONFIG_REBIND_FORBIDDEN`

#### Scenario: Inline override on PUBLIC source
- **WHEN** a clone request overrides `responseColumns` for a PUBLIC-config source
- **THEN** the clone SHALL be bound to a new PRIVATE config with the overridden columns and the PUBLIC config SHALL be unchanged
