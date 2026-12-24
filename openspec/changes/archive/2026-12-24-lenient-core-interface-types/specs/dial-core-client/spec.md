## MODIFIED Requirements

### Requirement: InterfaceType typed list
`DialCoreDeploymentDto.interfaces` SHALL be `List<InterfaceType>`. Values received from DIAL Core SHALL be parsed leniently: a value that is not a known `InterfaceType` wire value SHALL be skipped and a WARN SHALL be logged once per distinct unknown value, for a bounded number (approximately 64) of distinct values, so a misbehaving upstream cannot grow memory unbounded; the deployment SHALL still deserialize. Non-string array elements SHALL be skipped silently, and an `interfaces` value that is not an array SHALL fail deserialization with an input-mismatch error. `typesafeSystemOne`, `openaiDecisions` and `geminiDecisions` SHALL be known values. `InterfaceType.fromValue` used for user-supplied input (the REST `interface` / MCP `interfaceType` filter) SHALL remain strict and reject unknown values.
Status: **Implemented**

#### Scenario: Known interface values deserialized
- **WHEN** DIAL response contains `"interfaces": ["chat", "mcp", "typesafeSystemOne"]`
- **THEN** the field deserializes to `[InterfaceType.CHAT, InterfaceType.MCP, InterfaceType.TYPESAFE_SYSTEM_ONE]`

#### Scenario: Decisions interface values deserialized
- **WHEN** DIAL response contains `"interfaces": ["openaiDecisions", "geminiDecisions"]`
- **THEN** the field deserializes to `[InterfaceType.OPEN_AI_DECISIONS, InterfaceType.GEMINI_DECISIONS]`

#### Scenario: Unknown interface value is skipped
- **WHEN** DIAL response contains `"interfaces": ["chat", "brand-new"]`
- **THEN** the field deserializes to `[InterfaceType.CHAT]` and the deployment list request succeeds

#### Scenario: Only unknown interface values
- **WHEN** DIAL response contains `"interfaces": ["brand-new"]`
- **THEN** the field deserializes to an empty list and the deployment is still returned

#### Scenario: Absent interfaces
- **WHEN** DIAL response has no `interfaces` property
- **THEN** the field is `null`

#### Scenario: Unknown value in user filter is rejected
- **WHEN** a caller requests `GET /api/v1/deployments?interface=brand-new`
- **THEN** the request is rejected with HTTP 400 listing the valid values

#### Scenario: Unknown value logged once
- **WHEN** the same unknown interface value appears in several responses
- **THEN** the WARN is logged only the first time

#### Scenario: Bounded number of distinct warned values
- **WHEN** more than 64 distinct unknown interface values are seen
- **THEN** WARNs are logged for only a bounded number (approximately 64) of distinct values

#### Scenario: Non-string elements skipped silently
- **WHEN** DIAL response contains `"interfaces": [1, {"a": 1}, "chat"]`
- **THEN** the field deserializes to `[InterfaceType.CHAT]` and no WARN is logged

#### Scenario: Non-array interfaces fails
- **WHEN** DIAL response contains `"interfaces": "chat"`
- **THEN** deserialization fails with an input-mismatch error ("expected array")

Implementation notes: `InterfaceType` (`findByValue`, strict `fromValue`), `LenientInterfaceTypeListDeserializer`, `DialCoreDeploymentDto.interfaces`, `DeploymentInterface` (MCP mirror), `DeploymentController`.
