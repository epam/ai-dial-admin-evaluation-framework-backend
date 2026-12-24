## Context

`DialCoreDeploymentDto.interfaces` is `List<InterfaceType>`; Jackson resolves each element through
`InterfaceType.fromValue` (`@JsonCreator`). `DeploymentController` and MCP `DeploymentTools` call the same strict
method for the `interfaceType` filter, and `DeploymentMcpMapper.toInterfaces` converts through
`DeploymentInterface.fromWireValue`, which also throws for values missing from the MCP mirror.

## Decisions

### D0: New known values
`InterfaceType` and its MCP mirror `DeploymentInterface` gain three wire values: `typesafeSystemOne` (the trigger of
this change), `openaiDecisions` and `geminiDecisions` (added alongside it so the known set matches Core). The
`interfaceType` filter therefore accepts 11 values (user input stays strict); `McpToolDescriptions.INTERFACE_TYPE_FILTER`
lists all of them. Parity is enforced by D4.

### D1: Skip unknown values instead of `UNKNOWN` or `List<String>`
- `UNKNOWN` constant: `@JsonValue` would emit `"UNKNOWN"` to API clients and lose the real value; UI would need handling.
- `List<String>`: most drift-proof but loses the typed enum across service/MCP/mapper code — large change.
- **Skip + WARN**: minimal, no leakage of unhandled values, deployment stays listed. Chosen.

### D2: Split strict (user input) and lenient (Core response) parsing
- Add `InterfaceType.findByValue(String): Optional<InterfaceType>` as the single lookup; `fromValue` delegates to it and
  throws (message unchanged, still lists valid values).
- New `LenientInterfaceTypeListDeserializer` (Jackson 3, `tools.jackson.databind`) reads the array as strings, maps via
  `findByValue`, skips misses. Applied with `@JsonDeserialize(using = ...)` on `DialCoreDeploymentDto.interfaces`
  only, so every deployment subtype inherits it. `null`/missing stays `null`; explicit JSON `null` elements are skipped.
- `@JsonCreator` is removed from `fromValue` (Core parsing no longer goes through it); `@JsonValue` stays for serialization.

### D3: Log once per distinct unknown value
Static concurrent set inside the deserializer; WARN `Ignoring unknown DIAL Core interface type '{}'` first time only
(the list endpoint would otherwise log on every request). The set is capped at approximately 64 remembered values (`MAX_REMEMBERED_UNKNOWN_VALUES`; the check-then-add on a concurrent set may overshoot slightly under concurrency): once full, further distinct unknown values are skipped without a WARN, so a misbehaving upstream cannot grow memory unbounded. Non-string array elements are skipped silently (no WARN); a non-array `interfaces` value raises an input-mismatch error (`expected array, got <node type>`). No `catch` blocks, so the exception-argument logging rule does not apply.

### D3b: Filtering semantics with unknown interfaces
The `interface` / `interfaceType` filter is applied by DIAL Core (`DialCoreClient.getDeployments` sends `interface_type` upstream); EF filters only `type` client-side. A deployment matched upstream by an interface EF does not know is returned with the subset of interfaces EF knows, possibly `[]`.

### D4: Drift guard
Test asserting the wire-value sets of `InterfaceType` and `DeploymentInterface` are equal, so a future enum bump cannot
turn into a runtime failure in `DeploymentMcpMapper`.

### D5: Audit of other Core enums
Audited every enum under `client/dialcore/dto` (and enums with throwing `@JsonCreator` elsewhere on the client path):
- `InterfaceType` — fixed by this change.
- `DialTransport` (`DialCoreToolsetDto.transport`, values `HTTP`/`SSE`) — **same strict pattern**; a new Core transport
  would fail the whole toolset parse. Not fixed here: skipping is not behaviour-neutral (a toolset with no usable
  transport changes MCP toolset evaluation in `DeploymentMapper.dialTransportToMcp`), so it needs its own decision.
  **Follow-up.**
- `DeploymentType` (`service.domain.dto.deployment`) and `McpTransport` (`evaluation-runner-core`) — our own API/config
  vocabulary, not parsed from Core responses; strict is correct.

## Layering / Transactions / API
No change: DTO-level change in `client.dialcore.dto`; no transaction or endpoint contract change. OpenAPI `interfaces`
examples unchanged; `typesafeSystemOne` is added wherever accepted values are enumerated in descriptions.

## Spec sync note
Baseline specs `dial-core-client` and `mcp-tools-deployments` were updated manually to match the deltas. Archive must
skip spec application (`--skip-specs`) rather than re-apply the deltas.
