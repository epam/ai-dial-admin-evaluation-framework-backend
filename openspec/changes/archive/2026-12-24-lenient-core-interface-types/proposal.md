## Why

DIAL Core started returning a new deployment interface value, `typesafeSystemOne`. `GET /api/v1/deployments` now fails
with `ValueInstantiationException: Invalid interface type: typesafeSystemOne` (HTTP error for the **whole** list, caused
by one deployment's `interfaces` array).

Root cause: `InterfaceType.fromValue` is the `@JsonCreator` of the enum and throws on any value not in the enum. The
same method parses DIAL Core responses (an external contract we do not control) and user-supplied input (the
REST `interface` / MCP `interfaceType` filter). The `dial-core-client` spec ("InterfaceType typed list") currently mandates fail-fast. Past
fixes (#76) only appended values to the enum, so every future Core addition repeats the outage.

## What Changes

- **Goals**
  - Add `typesafeSystemOne`, `openaiDecisions` and `geminiDecisions` as known `InterfaceType` values (and to the MCP mirror `DeploymentInterface` and the accepted-values text in `McpToolDescriptions.INTERFACE_TYPE_FILTER`). The accepted `interfaceType` filter set grows from 8 to 11 values.
  - Parse `interfaces` from DIAL Core leniently: unknown values are **skipped** (WARN logged once per distinct value); the deployment is still returned with its remaining interfaces (`[]` if none are known).
  - Keep user-supplied input strict: `InterfaceType.fromValue` / `DeploymentInterface.fromWireValue` still reject unknown values (HTTP 400 / MCP validation error).
  - Guard against drift between `InterfaceType` and `DeploymentInterface` with a parity test.
- **Non-goals**
  - Surfacing skipped values to API clients (no `UNKNOWN` constant, no `List<String>` migration).
  - DB, configuration, or API contract changes (response `interfaces` may simply omit values this version does not know).
  - Making other Core enums lenient (audited in design.md; follow-up if any are found).
- **Current state**: strict creator, fail-fast (spec: Implemented). **After**: lenient on read from Core, strict on user input.
- **New classes**: `LenientInterfaceTypeListDeserializer` in `client.dialcore.dto` (no new package).
- **Risks**: clients cannot see skipped interfaces (acceptable; logged); a deployment exposing only unknown interfaces
  shows `interfaces: []` when unfiltered. DIAL Core applies the `interface_type` filter upstream (`DialCoreClient.getDeployments`), so EF returns the subset of interfaces it knows, possibly `[]`.
- **Rollout**: no migration, backwards compatible.
- **Test plan**: deserialization unit tests (known / decisions values / unknown among known / only unknown / absent / non-string elements / non-array / warn-once and 64-value cap), strict-parsing unit
  test, MCP mapper (all values) + parity test, MCP `list_deployments` functional tests (`typesafeSystemOne` filter, invalid `interfaceType`), `DialCoreClientTest` / `DeploymentFunctionalTests` list with an unknown interface.
- Status: **Implemented**

## Capabilities

### Modified Capabilities
- `dial-core-client`: "InterfaceType typed list" requirement (fail-fast → lenient for Core responses, plus `typesafeSystemOne`, `openaiDecisions`, `geminiDecisions`).
- `mcp-tools-deployments`: "List deployments tool" requirement (accepted `interfaceType` values extended to 11).
