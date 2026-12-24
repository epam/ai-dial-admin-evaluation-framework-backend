## 1. Known value and MCP mirror

- [x] 1.1 Add `TYPESAFE_SYSTEM_ONE("typesafeSystemOne")`, `OPEN_AI_DECISIONS("openaiDecisions")`, `GEMINI_DECISIONS("geminiDecisions")` and `findByValue(String): Optional<InterfaceType>` to `client/dialcore/dto/InterfaceType.java`; make `fromValue` delegate to it and drop `@JsonCreator` (done: strict `fromValue` message unchanged)
- [x] 1.2 Add `TYPESAFE_SYSTEM_ONE`, `OPEN_AI_DECISIONS`, `GEMINI_DECISIONS` to `mcp/model/DeploymentInterface.java` and the accepted-values text in `mcp/constants/McpToolDescriptions.java` (done: MCP `list_deployments` accepts and returns it)
- [x] 1.3 Add parity test `InterfaceType` vs `DeploymentInterface` wire values (done: test passes)

## 2. Lenient Core-side parsing

- [x] 2.1 Create `LenientInterfaceTypeListDeserializer` in `client.dialcore.dto` (skip unknown + null elements, WARN once per distinct value) (done: unit test covers skip/only-unknown/null)
- [x] 2.2 Annotate `DialCoreDeploymentDto.interfaces` with `@JsonDeserialize(using = ...)` (done: all subtypes inherit)
- [x] 2.3 Verify `DeploymentController` / `DeploymentTools` filter still rejects unknown values (done: existing/added tests green)

## 3. Tests

- [x] 3.1 Extend `DialCoreDeploymentDtoDeserializationTest`: known incl. `typesafeSystemOne`, unknown among known, only unknown, absent (done: tests pass)
- [x] 3.2 `InterfaceTypeTest`: `fromValue("brand-new")` throws, `findByValue` empty (done: tests pass)
- [x] 3.3 `DeploymentMcpMapperTest`: `TYPESAFE_SYSTEM_ONE` maps (done: test passes)
- [x] 3.4 `DialCoreClientTest`: list with an unknown interface succeeds with remaining interfaces (functional tests mock `DialCoreClient`, so the lenient-parse scenario lives at the client level); `DeploymentFunctionalTests`: `interface=brand-new` returns 400 (run `PostgresFunctionalTests$DeploymentTests`) (done: tests pass)
- [x] 3.5 `LenientInterfaceTypeListDeserializerTest`: `openaiDecisions`/`geminiDecisions`, non-string elements skipped silently, non-array fails, WARN once per distinct value, 64-value cap (done: tests pass)
- [x] 3.6 `DeploymentMcpMapperTest`: every `InterfaceType` value maps to the `DeploymentInterface` with the same wire value (done: test passes)
- [x] 3.7 `McpServerFoundationFunctionalTests`: `list_deployments` filter `interfaceType=typesafeSystemOne` and invalid `interfaceType` rejected without an upstream call (run `PostgresFunctionalTests$McpServerFoundationTests`) (done: tests pass)

## 4. Audit, docs and specs

- [x] 4.1 Audit enums in `client/dialcore/dto` for throwing `@JsonCreator`; record findings in design.md, fix only if trivial (done: findings recorded)
- [x] 4.2 Baseline `openspec/specs/dial-core-client/spec.md` was synced manually (done: requirement reflects lenient parsing, new values, Status Implemented); archive MUST NOT re-apply the delta destructively - use `--skip-specs` (or equivalent)
- [x] 4.3 Review `openspec/specs/README.md` per Spec Index Maintenance Policy (done: index reflects current specs)
- [x] 4.4 Add delta `specs/mcp-tools-deployments/spec.md` (MODIFIED "List deployments tool", 11 accepted values) and sync baseline `openspec/specs/mcp-tools-deployments/spec.md` and the `interfaces` wire-string list in `dial-core-client` baseline manually (done)
- [x] 4.5 No `docs/` or OpenAPI example change needed (no endpoint/DTO contract change; `interfaces` examples unchanged)
- [x] 4.6 Run `./gradlew spotlessApply checkstyleMain checkstyleTest` and `openspec validate lenient-core-interface-types` (done: all pass)
