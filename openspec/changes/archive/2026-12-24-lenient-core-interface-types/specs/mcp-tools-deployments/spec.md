## MODIFIED Requirements

### Requirement: List deployments tool
The MCP server SHALL expose a tool named `list_deployments` that returns the deployments visible to the caller in DIAL Core. The tool SHALL accept two optional string inputs: `type`, accepting exactly `dial-model`, `dial-application`, `dial-toolset`, and `interfaceType`, accepting exactly `chat`, `embedding`, `mcp`, `custom_ui`, `openaiChatCompletions`, `openaiResponses`, `openaiEmbeddings`, `anthropicMessages`, `typesafeSystemOne`, `openaiDecisions`, `geminiDecisions`. Both filters SHALL be applied together when both are set. The result SHALL be a JSON object with `deployments` (array of deployment summaries as defined by the "MCP deployment summary" requirement) and `total` (number of returned deployments). The descriptions of both filter parameters SHALL list their accepted values. The tool description SHALL tell the agent to call `get_deployment` on a candidate to see its full detail, and SHALL recommend deployments exposing a chat or completions interface for `DEPLOYMENT` suites.
Status: **Implemented** — `mcp.tools.deployment.DeploymentTools.listDeployments`, mapped via `mcp.mapper.DeploymentMcpMapper.toList`; verified by `McpServerFoundationFunctionalTests` (unfiltered, `type`/`interfaceType` filters, invalid filter value, `tools/list` schema/description contract).

#### Scenario: Unfiltered listing
- **WHEN** an agent calls `list_deployments` with no inputs
- **THEN** the result SHALL contain every model, application and toolset deployment that DIAL Core returns for the caller, each with `deploymentId`, `type` and `interfaces`, and `total` equal to the array length

#### Scenario: Filter by type
- **WHEN** an agent calls `list_deployments` with `type = dial-toolset`
- **THEN** every returned deployment SHALL have `type = dial-toolset` and deployments of other types SHALL be absent

#### Scenario: Filter by interface
- **WHEN** an agent calls `list_deployments` with `interfaceType = mcp`
- **THEN** the result SHALL contain only deployments whose `interfaces` include `mcp`

#### Scenario: Invalid filter value
- **WHEN** an agent calls `list_deployments` with `type = model`
- **THEN** the result SHALL be a tool error in the structured error format with `code = VALIDATION_ERROR` whose message lists the accepted values, and no upstream call SHALL be made

#### Scenario: Invalid interfaceType value
- **WHEN** an agent calls `list_deployments` with `interfaceType = brand-new`
- **THEN** the result SHALL be a tool error with `code = VALIDATION_ERROR` whose message lists the accepted values, and no upstream call SHALL be made

#### Scenario: Read-only annotations advertised
- **WHEN** an agent calls `tools/list`
- **THEN** `list_deployments` SHALL carry `annotations` with a non-blank `title`, `readOnlyHint=true`, `destructiveHint=false`, `idempotentHint=true`, `openWorldHint=false`

#### Scenario: Filter schema and description advertise accepted values
- **WHEN** an agent reads the `list_deployments` tool from `tools/list`
- **THEN** the input schema SHALL declare `type` and `interfaceType` as optional string properties with non-empty descriptions, and each description SHALL contain every accepted value of that filter

#### Scenario: Filter by typesafeSystemOne interface
- **WHEN** an agent calls `list_deployments` with `interfaceType = typesafeSystemOne`
- **THEN** the result SHALL contain only deployments whose `interfaces` include `typesafeSystemOne`
