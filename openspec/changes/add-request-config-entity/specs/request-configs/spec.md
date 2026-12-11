## ADDED Requirements

### Requirement: Request Config entity
The system SHALL provide a `RequestConfig` entity that owns the request side of a test suite: `endpointRef`, `requestTemplate`, `inputBindings`, `responseColumns`, `additionalRequests`, `requestName` and the MCP `argumentTemplate`. Identity is `id` (UUID, `VARCHAR(36)`). Every config carries `name`, `description`, `visibility` (`PUBLIC` | `PRIVATE`), `configType` (`HTTP` | `MCP_TOOL`), an optimistic-lock `version`, `valid`, `validationWarnings`, `createdBy`, `createdAt` and `updatedAt` (epoch milliseconds). The call target, `testCaseFilter` and the overall-score settings SHALL NOT be part of a Request Config.
Status: **Planned**

#### Scenario: Config carries the request-side fields only
- **WHEN** a client receives a `RequestConfigResponseDto`
- **THEN** it SHALL contain `id`, `name`, `description`, `visibility`, `configType`, `version`, the request-side fields, `valid`, `validationWarnings`, `createdBy`, `createdAt` and `updatedAt`, and SHALL NOT contain `deploymentRef`, `routesRef`, `mcpDeploymentRef`, `toolRef`, `suiteType`, `testCaseFilter` or overall-score fields

### Requirement: Request Config CRUD endpoints
The system SHALL provide CRUD endpoints under `/api/v1/request-configs`. `visibility` is required on create, ignored on `PUT`, and changed only through `PATCH /api/v1/request-configs/{id}/visibility` or `POST /api/v1/request-configs/{id}/publish`. `PUT` SHALL require `If-Match: <version>`; `GET /{id}` SHALL return an `ETag` carrying `version`.
Status: **Planned**

#### Scenario: Contract cases
- **WHEN** an input or operation matches a case below
- **THEN** its expected result SHALL hold, including the stated failure and rollback behavior

| Case | When | Expected |
|---|---|---|
| List (paginated) | `GET /api/v1/request-configs` | SHALL return a paginated list hard-filtered to `visibility = 'PUBLIC'`; default sort `createdAt,desc`; supports `filter`/`sort`/`includeTotalCount`; PRIVATE configs SHALL NOT appear |
| Visibility filter rejected | `GET /api/v1/request-configs?filter=visibility:eq:PRIVATE` | HTTP 400 `VALIDATION_ERROR` (`visibility` is not whitelisted) |
| Get by id | `GET /api/v1/request-configs/{id}` for a PUBLIC or PRIVATE config | HTTP 200 with `ETag` |
| Not found | `GET /api/v1/request-configs/{id}` for an unknown id | HTTP 404 `NOT_FOUND` |
| Create PUBLIC | `POST` with `visibility: "PUBLIC"` and no `bindToSuiteId` | HTTP 201, `version = 0`, `createdBy` via `AuthorResolver`, timestamps from the injected `Clock` |
| Create PRIVATE with atomic binding | `POST` with `visibility: "PRIVATE"` and a valid `bindToSuiteId` | in one meta transaction the config is created and the suite's `request_config_id` is set; HTTP 201 |
| PRIVATE without binding | `POST` with `visibility: "PRIVATE"` and no `bindToSuiteId` | HTTP 400 `PRIVATE_REQUEST_CONFIG_REQUIRES_SUITE_BINDING`; nothing persisted |
| PUBLIC with binding | `POST` with `visibility: "PUBLIC"` and `bindToSuiteId` | HTTP 400 `PUBLIC_REQUEST_CONFIG_FORBIDS_SUITE_BINDING`; nothing persisted |
| Update | `PUT /{id}` with a matching `If-Match` | HTTP 200, `version` bumped, persisted `visibility` unchanged, dependents revalidated |
| Version conflict | `PUT /{id}` with a stale `If-Match` | HTTP 409 `VERSION_CONFLICT` |
| Missing If-Match | `PUT /{id}` without `If-Match` | HTTP 400 `VALIDATION_ERROR` |
| Delete without dependents | `DELETE /{id}` on a config no suite references | HTTP 204 |
| Delete PUBLIC with dependents | `DELETE /{id}` on a PUBLIC config referenced by suites | HTTP 409 `INVALID_OPERATION`; message names the config and the dependent suites |
| Delete PRIVATE | `DELETE /{id}` on a PRIVATE config | in one transaction the bound suite's `request_config_id` is set to `NULL` and the config is deleted; HTTP 204 |

### Requirement: Request Config name uniqueness
`name` SHALL be unique case-insensitively among `PUBLIC` configs only (partial unique index on `LOWER(name)` where `visibility = 'PUBLIC'`). PRIVATE configs MAY share names. Uniqueness SHALL be enforced when a config is created PUBLIC and when a PRIVATE config becomes PUBLIC.
Status: **Planned**

#### Scenario: Duplicate PUBLIC name rejected
- **WHEN** a client creates or publishes a PUBLIC config whose `name` equals (ignoring case) another PUBLIC config's name
- **THEN** the system SHALL respond with HTTP 409 and error code `UNIQUE_CONSTRAINT_VIOLATION`

#### Scenario: PRIVATE names may collide
- **WHEN** two PRIVATE configs have the same `name`
- **THEN** both SHALL be accepted

### Requirement: Request Config type compatibility with suite type
A config SHALL be bound only to a suite whose `suiteType` is compatible: `DEPLOYMENT` and `ROUTE` suites require `configType = HTTP`; `MCP_TOOL` suites require `configType = MCP_TOOL`. The `configType` of a config with dependents SHALL NOT change.
Status: **Planned**

#### Scenario: Mismatched type rejected on suite write
- **WHEN** a client creates or updates a `DEPLOYMENT` suite with a `requestConfigId` of an `MCP_TOOL` config
- **THEN** the system SHALL respond with HTTP 400 and error code `REQUEST_CONFIG_TYPE_MISMATCH`

#### Scenario: Type change with dependents rejected
- **WHEN** a client changes `configType` of a config that has dependent suites
- **THEN** the system SHALL respond with HTTP 409 and error code `INVALID_OPERATION`

### Requirement: Concurrent PRIVATE Request Config binding prevention
A PostgreSQL `BEFORE INSERT OR UPDATE OF request_config_id` trigger on `test_suites` SHALL lock the referenced `request_configs` row and, when the config is PRIVATE and already bound to another suite, raise `ERRCODE='P0001'` with message `PRIVATE_REQUEST_CONFIG_ALREADY_BOUND`; it SHALL early-return when `NEW.request_config_id IS NULL`. Suite create and update SHALL apply an application pre-check with the same predicate. The global exception handler SHALL map this message to HTTP 409 with error code `PRIVATE_REQUEST_CONFIG_ALREADY_BOUND` and a fixed message that does not expose database internals.
Status: **Planned**

#### Scenario: Second binding to a PRIVATE config rejected
- **WHEN** a client binds a suite to a PRIVATE config already bound to another suite
- **THEN** the system SHALL respond with HTTP 409 and error code `PRIVATE_REQUEST_CONFIG_ALREADY_BOUND`

#### Scenario: Concurrent bindings
- **WHEN** two transactions concurrently bind the same PRIVATE config to two suites
- **THEN** exactly one SHALL commit and the other SHALL yield HTTP 409 `PRIVATE_REQUEST_CONFIG_ALREADY_BOUND`

#### Scenario: Unbind not blocked
- **WHEN** a suite's `request_config_id` is set to `NULL`
- **THEN** the trigger SHALL NOT raise

### Requirement: Request Config visibility transition
`PATCH /api/v1/request-configs/{id}/visibility` SHALL take `{ "visibility": "PUBLIC" | "PRIVATE" }` and run under a `SELECT ... FOR UPDATE` lock on the config row. `PRIVATE → PUBLIC` SHALL always succeed (subject to name uniqueness and file promotion). `PUBLIC → PRIVATE` SHALL succeed only with exactly one bound suite, otherwise HTTP 409 `PRIVATE_TRANSITION_INVALID_BINDING_COUNT`. The same visibility SHALL be a no-op returning HTTP 200 without bumping `version`.
Status: **Planned**

#### Scenario: PRIVATE to PUBLIC
- **WHEN** a client PATCHes `{"visibility":"PUBLIC"}` on a PRIVATE config
- **THEN** the system SHALL set `PUBLIC`, bump `version` and return HTTP 200

#### Scenario: PUBLIC to PRIVATE with one binding
- **WHEN** a client PATCHes `{"visibility":"PRIVATE"}` on a PUBLIC config bound to exactly one suite
- **THEN** the system SHALL set `PRIVATE`, bump `version` and return HTTP 200

#### Scenario: PUBLIC to PRIVATE with zero or several bindings
- **WHEN** a client PATCHes `{"visibility":"PRIVATE"}` on a PUBLIC config bound to zero or to two or more suites
- **THEN** the system SHALL respond with HTTP 409 `PRIVATE_TRANSITION_INVALID_BINDING_COUNT` and visibility SHALL NOT change

#### Scenario: No-op transition
- **WHEN** the requested visibility equals the current one
- **THEN** the system SHALL return HTTP 200 and `version` SHALL NOT change

### Requirement: Request Config publish endpoint
`POST /api/v1/request-configs/{id}/publish` SHALL promote a config to `PUBLIC` with optional `name` and `description` in one atomic operation under the same row lock, returning HTTP 200. When nothing changes it SHALL be a no-op without a write or a `version` bump.
Status: **Planned**

#### Scenario: Publish PRIVATE config
- **WHEN** a client publishes a PRIVATE config with `{ "name": "RAG v2 request" }`
- **THEN** visibility SHALL become `PUBLIC`, the name SHALL be persisted, `version` SHALL be bumped and HTTP 200 SHALL be returned

#### Scenario: Publish duplicate name
- **WHEN** the supplied `name` equals another PUBLIC config's name (ignoring case)
- **THEN** the system SHALL respond with HTTP 409 `UNIQUE_CONSTRAINT_VIOLATION`

#### Scenario: Publish unknown config
- **WHEN** the id is unknown
- **THEN** the system SHALL respond with HTTP 404 `NOT_FOUND`

### Requirement: Dependent suites listing
`GET /api/v1/request-configs/{id}/test-suites` SHALL return a plain, non-paginated JSON array of items with exactly `id`, `name` and `description` (nullable) for every suite whose `request_config_id` equals the path id, for PUBLIC and PRIVATE configs alike.
Status: **Planned**

#### Scenario: Dependents returned
- **WHEN** a config has two bound suites
- **THEN** the response SHALL be HTTP 200 with two items carrying only `id`, `name`, `description`

#### Scenario: No dependents
- **WHEN** a config has no bound suites
- **THEN** the response SHALL be HTTP 200 with `[]`

#### Scenario: Unknown config
- **WHEN** the id is unknown
- **THEN** the system SHALL respond with HTTP 404 `NOT_FOUND`

### Requirement: Request Config clone endpoint
`POST /api/v1/request-configs/{id}/clone` SHALL create a copy with a fresh id, `version = 0`, config-scoped files copied, and `@ef/request-configs/{sourceId}/` references rewritten to the new id. The body SHALL accept optional `name`, `description` and `bindToSuiteId`. Without `bindToSuiteId` the copy SHALL be `PUBLIC`; with it the copy SHALL be `PRIVATE` and bound to that suite atomically, replacing a PUBLIC config or no config on that suite. When the target suite is already bound to a PRIVATE config the system SHALL respond with HTTP 409 `PRIVATE_REQUEST_CONFIG_REBIND_FORBIDDEN` and change nothing. The source SHALL be unchanged.
Status: **Planned**

#### Scenario: Clone as PUBLIC
- **WHEN** a client clones a config without `bindToSuiteId`
- **THEN** a new PUBLIC config SHALL be returned with a derived or supplied name and the same content

#### Scenario: Clone and bind
- **WHEN** a client clones with a `bindToSuiteId` of a suite whose `suiteType` is compatible
- **THEN** a new PRIVATE config SHALL be created and bound to that suite in one transaction

#### Scenario: Clone and bind onto a suite with a PUBLIC config
- **WHEN** the target suite is bound to a PUBLIC config and a client clones with its `bindToSuiteId`
- **THEN** the suite SHALL be bound to the new PRIVATE copy and the PUBLIC config SHALL be unchanged

#### Scenario: Clone and bind onto a suite with a PRIVATE config
- **WHEN** the target suite is bound to a PRIVATE config
- **THEN** the system SHALL respond with HTTP 409 `PRIVATE_REQUEST_CONFIG_REBIND_FORBIDDEN` and nothing SHALL change

#### Scenario: Clone copies files and rewrites references
- **WHEN** the source references `@ef/request-configs/{sourceId}/a.json`
- **THEN** the copy SHALL reference `@ef/request-configs/{newId}/a.json` and the file SHALL exist in the new folder

### Requirement: Detach suite from a PUBLIC Request Config
`POST /api/v1/test-suites/{id}/detach-request-config` SHALL fork the suite's bound PUBLIC config into a new PRIVATE clone and rebind the suite in one atomic operation, returning HTTP 200 with the updated `TestSuiteResponseDto`. The body MAY carry `name`. The original SHALL remain unmodified. A suite bound to a PRIVATE config or to no config SHALL yield HTTP 409.
Status: **Planned**

#### Scenario: Detach succeeds
- **WHEN** a client detaches a suite bound to a PUBLIC config
- **THEN** the suite's `requestConfigId` SHALL point to a new PRIVATE config with identical content and the original SHALL be unchanged

#### Scenario: Detach from PRIVATE or unbound
- **WHEN** the suite is bound to a PRIVATE config or has no config
- **THEN** the system SHALL respond with HTTP 409 (`PRIVATE_REQUEST_CONFIG_REBIND_FORBIDDEN` or `SUITE_HAS_NO_REQUEST_CONFIG`)

#### Scenario: Detach cleans up on failure
- **WHEN** the transaction fails after files were copied
- **THEN** the system SHALL best-effort delete the copied files and leave the suite and original config unchanged

### Requirement: Dependent suite revalidation on Request Config change
When a PUBLIC or PRIVATE config's content changes, the system SHALL revalidate every dependent suite synchronously: re-run suite validation and the revalidation of the suite's metric definitions. The pass SHALL be per-suite resilient: a failure for one suite SHALL be logged with its exception and SHALL NOT fail the edit or other suites. Locks SHALL be taken config row first, then suite rows in ascending id order.
Status: **Planned**

#### Scenario: Shared edit revalidates all dependents
- **WHEN** a PUBLIC config bound to suites A and B is updated
- **THEN** the validity flags and warnings of A and B SHALL be recomputed against the new content

#### Scenario: One dependent fails
- **WHEN** revalidation of suite A throws
- **THEN** the PUT SHALL still succeed and suite B SHALL still be revalidated

### Requirement: Destructive edits restricted on shared Request Configs
A `PUT` to a PUBLIC config that has dependent suites SHALL be rejected with HTTP 409 and error code `REQUEST_CONFIG_COLUMN_IN_USE` when it removes (or renames) a response-column name, from request #0 or any chained request, that a dependent suite's metric definition binds with source `Response`. The message SHALL name the column and the dependent suites. Removing a column that no dependent binds SHALL succeed. PRIVATE configs SHALL NOT be guarded.
Status: **Planned**

#### Scenario: Removing a bound column
- **WHEN** a PUBLIC config's `responseColumns` drops `answer` and a dependent suite's metric binds `answer` from the response
- **THEN** the system SHALL respond with HTTP 409 `REQUEST_CONFIG_COLUMN_IN_USE` and persist nothing

#### Scenario: Removing an unused column
- **WHEN** the dropped column is bound by no dependent suite
- **THEN** the update SHALL succeed

#### Scenario: Adding a column
- **WHEN** the update only adds response columns
- **THEN** the update SHALL succeed

### Requirement: Request Config validation
Suite-independent validation SHALL run on every create and update of a config: request template structure and body kind, input binding shape, response-column definitions and JSONata expressions, request chain limits (at most 10 requests and 50 response columns in total), and flat column-name uniqueness across the chain. Hard failures SHALL return HTTP 400 `VALIDATION_ERROR`; soft findings SHALL populate `validationWarnings` and `valid = false`. Binding of metric definitions to the dataset schema and response columns SHALL be evaluated per suite, not stored on the config.
Status: **Planned**

#### Scenario: Chain limit exceeded
- **WHEN** a client submits a config with more than 10 requests in total
- **THEN** the system SHALL respond with HTTP 400 `VALIDATION_ERROR`

#### Scenario: Duplicate column name across the chain
- **WHEN** two requests declare the same response column name
- **THEN** the system SHALL respond with HTTP 400 `VALIDATION_ERROR`

### Requirement: Request Config file scope
Config-scoped files SHALL use references of the form `@ef/request-configs/{configId}/{filename}` and be managed through `POST|GET|DELETE /api/v1/request-configs/{id}/files` with the behaviour of the suite files endpoint. When a config becomes PUBLIC and its content references legacy `@ef/suites/{suiteId}/` files, the system SHALL copy those files into the config folder before the transaction, rewrite the references inside the transaction, and best-effort delete the copies if the transaction fails. Deleting a config SHALL delete its config-scoped files.
Status: **Planned**

#### Scenario: Upload and reference
- **WHEN** a client uploads `schema.json` to `/api/v1/request-configs/{id}/files`
- **THEN** the file SHALL be addressable as `@ef/request-configs/{id}/schema.json`

#### Scenario: Publish promotes legacy suite files
- **WHEN** a PRIVATE config referencing `@ef/suites/{suiteId}/a.json` is published
- **THEN** its content SHALL reference `@ef/request-configs/{id}/a.json` and the file SHALL exist there

#### Scenario: Original suite deleted after publish
- **WHEN** the suite whose files were promoted is deleted
- **THEN** the PUBLIC config's file references SHALL still resolve

### Requirement: OpenAPI documentation for Request Config endpoints
All `/api/v1/request-configs/**` endpoints and `detach-request-config` SHALL carry OpenAPI annotations, `@Schema` examples on DTO fields, and minimal plus full example files under `src/main/resources/openapi/examples/` whose names match the registered path. `OpenApiQueryParamCustomizer` SHALL contain a registry entry for the list endpoint's `filter`, `sort`, `page` and `size` parameters. A test SHALL assert the examples appear in `/v3/api-docs`.
Status: **Planned**

#### Scenario: Examples appear in the generated spec
- **WHEN** `/v3/api-docs` is fetched
- **THEN** the request-config list, create and get operations SHALL include their example payloads and the list `filter`/`sort` descriptions SHALL enumerate the whitelisted fields
